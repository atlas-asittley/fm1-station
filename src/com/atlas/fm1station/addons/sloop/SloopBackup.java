package com.atlas.fm1station.addons.sloop;

import android.util.Base64;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.text.SimpleDateFormat;
import java.util.Date;
import java.util.LinkedHashMap;
import java.util.Locale;
import java.util.Map;
import java.util.TimeZone;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * SLOOP's complete backup (protocol v6) and restore, ported from the SLOOP web editor (isod89/sloop-fm1,
 * web/editor.html: backupCapture / backupObjects / backupRestore; GPL-3.0). The file is the editor's own
 * format ({format: "sloop-backup", version: 1, firmware, date, objects: [{id, len, crc, data}]}), so a backup
 * made here restores in the Sloop editor and the other way round.
 */
public final class SloopBackup {
    public interface Progress { void at(long done, long total); }

    public static final class Info {
        public String version;
        public int pcount;
        public int gcount;
    }

    private static final int[] RESTORE = {6, 7, 8, 9, 10, 11, 2, 3, 4, 5, 0, 1};
    private static final int[] SAMPLES = {32, 33, 34, 35};
    private static final int SMP_DATA_OFF = 512, SMP_HDR_LEN = 32 + 16 * 28;

    private SloopBackup() {}

    public static Info info(SloopLink l) throws IOException {
        int[] a = l.request(SloopLink.INFO, new int[0], 1000, 2);
        Info o = new Info();
        StringBuilder s = new StringBuilder();
        int i = 0;
        while (i < a.length && a[i] != 0) s.append((char) a[i++]);
        i++;                                        // the 0
        o.version = s.toString();
        if (i + 2 >= a.length) throw new IOException("Short INFO reply: is this firmware SLOOP?");
        o.pcount = a[i + 1];                         // nengines, pcount, gcount, ...
        o.gcount = a[i + 2];
        return o;
    }

    // ---- capture -------------------------------------------------------------------------

    public static JSONObject capture(SloopLink l, Progress p) throws IOException, JSONException {
        Info info = info(l);
        int[] a = l.request(SloopLink.BK_LIST, new int[0], 5000, 0);
        int[] r = {0};
        int rc = a[r[0]++];
        if (rc != 0) throw new IOException("The FM-1 refused the backup (code " + rc + ")");
        int n = a[r[0]++];
        int[] ids = new int[n];
        long[] lens = new long[n], crcs = new long[n];
        long total = 0;
        for (int k = 0; k < n; k++) {
            ids[k] = a[r[0]++];
            lens[k] = u35dec(a, r);
            crcs[k] = u35dec(a, r);
            total += lens[k];
        }
        JSONArray objects = new JSONArray();
        long done = 0;
        for (int k = 0; k < n; k++) {
            int len = (int) lens[k];
            byte[] data = new byte[len];
            for (int off = 0; off < len; off += 256) {
                int cnt = Math.min(256, len - off);
                int[] q = new int[8];
                q[0] = ids[k];
                u35enc(off, q, 1);
                q[6] = cnt & 0x7F;
                q[7] = (cnt >> 7) & 0x7F;
                int[] g = l.request(SloopLink.BK_GET, q, 1500, 2);
                int grc = g[1];
                if (grc != 0) throw new IOException(grc == 5 ? "The FM-1 changed during the backup: try again" : "Read error (code " + grc + ")");
                byte[] d = unpack7(g, 9);
                if (d.length != cnt) throw new IOException("Read error: " + d.length + " bytes, wanted " + cnt);
                System.arraycopy(d, 0, data, off, cnt);
                done += cnt;
                p.at(done, total);
            }
            if (crc32(data) != crcs[k]) throw new IOException("The FM-1 changed during the backup: try again");
            JSONObject o = new JSONObject();
            o.put("id", ids[k]);
            o.put("len", len);
            o.put("crc", crcs[k]);
            o.put("data", Base64.encodeToString(data, Base64.NO_WRAP));
            objects.put(o);
        }
        JSONObject file = new JSONObject();
        file.put("format", "sloop-backup");
        file.put("version", 1);
        file.put("firmware", info.version);
        SimpleDateFormat iso = new SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ss.SSS'Z'", Locale.US);
        iso.setTimeZone(TimeZone.getTimeZone("UTC"));
        file.put("date", iso.format(new Date()));
        file.put("objects", objects);
        return file;
    }

    // ---- restore -------------------------------------------------------------------------

    /** Checks a backup file: every object's length and CRC. Throws if it is not a usable SLOOP backup. */
    public static Map<Integer, byte[]> objects(JSONObject file) throws IOException {
        try {
            if (!"sloop-backup".equals(file.optString("format")) || file.optInt("version") < 1)
                throw new IOException("That file isn't a Sloop backup");
            JSONArray arr = file.getJSONArray("objects");
            Map<Integer, byte[]> m = new LinkedHashMap<>();
            for (int i = 0; i < arr.length(); i++) {
                JSONObject o = arr.getJSONObject(i);
                int id = o.getInt("id");
                byte[] d = Base64.decode(o.optString("data", ""), Base64.DEFAULT);
                if (!known(id) || d.length != o.getInt("len") || crc32(d) != (o.getLong("crc") & 0xFFFFFFFFL))
                    throw new IOException("The backup is damaged (part " + id + ")");
                m.put(id, d);
            }
            if (!m.containsKey(0) || !m.containsKey(1)) throw new IOException("The backup is incomplete");
            return m;
        } catch (JSONException e) {
            throw new IOException("That file isn't a Sloop backup");
        }
    }

    public static void restore(SloopLink l, JSONObject file, Progress p) throws IOException {
        Map<Integer, byte[]> m = objects(file);
        Info info = info(l);
        int newest = 0;
        for (int id : new int[]{0, 2, 3, 4, 5}) if (m.containsKey(id)) newest = Math.max(newest, projFormat(m.get(id)));
        int dev = info.pcount >= 71 ? 6 : info.pcount >= 61 ? 5 : 4;
        if (newest > dev)
            throw new IOException("This backup is from a newer Sloop (" + file.optString("firmware", "?") + ") than the FM-1 has (" + info.version + ")");
        if (!m.containsKey(10) && fwAtLeast(file.optString("firmware"), 2, 5, 1)) {
            byte[] d = new byte[40];
            d[32] = 1; d[33] = 2; d[34] = 3; d[35] = 10; d[36] = 2;
            m.put(10, d);
        }
        long total = 0, done = 0;
        for (byte[] d : m.values()) total += d.length;
        if (total == 0) total = 1;
        for (int id : RESTORE) {
            byte[] d = m.get(id);
            if (d == null) continue;
            int[] q = new int[12];
            q[0] = 0; q[1] = id;
            u35enc(d.length, q, 2);
            u35enc(crc32(d), q, 7);
            int rc = l.request(SloopLink.BK_PUT, q, 1500, 1)[2];
            if ((rc == 1 || rc == 5) && id >= 8 && id <= 11) continue;   // an older Sloop without that part
            if (rc != 0) throw new IOException("Restore failed starting part " + id + " (code " + rc + ")");
            for (int off = 0; off < d.length; off += 256) {
                int cnt = Math.min(256, d.length - off);
                int[] pk = pack7(d, off, cnt);
                int[] dq = new int[7 + pk.length];
                dq[0] = 1; dq[1] = id;
                u35enc(off, dq, 2);
                System.arraycopy(pk, 0, dq, 7, pk.length);
                rc = l.request(SloopLink.BK_PUT, dq, 1500, 1)[2];
                if (rc != 0) throw new IOException("Restore failed writing part " + id + " (code " + rc + ")");
                done += cnt;
                p.at(done, total);
            }
            rc = l.request(SloopLink.BK_PUT, new int[]{2, id}, 5000, 0)[2];
            if (rc == 3) throw new IOException("Stop the song on the FM-1 first, then try again");
            if (rc != 0) throw new IOException("Restore failed saving part " + id + " (code " + rc + ")");
        }
        for (int id : SAMPLES) {
            byte[] d = m.get(id);
            if (d == null) continue;
            int k = id - 32;
            if (d.length == 0) {
                int rc = l.request(SloopLink.SMP_ERASE, new int[]{k}, 2500, 0)[1];
                if (rc != 0) throw new IOException("Erasing sample slot USR" + (k + 1) + " failed (code " + rc + ")");
                continue;
            }
            int rc = l.request(SloopLink.SMP_BEGIN, new int[]{k}, 1000, 0)[1];
            if (rc != 0) throw new IOException("Sample slot USR" + (k + 1) + " failed (code " + rc + ")");
            int dataLen = d.length - SMP_DATA_OFF;
            for (int off = 0; off < dataLen; off += 256) {
                int cnt = Math.min(256, dataLen - off);
                int at = SMP_DATA_OFF + off;
                int[] pk = pack7(d, SMP_DATA_OFF + off, cnt);
                int[] q = new int[4 + pk.length];
                q[0] = k; q[1] = at & 0x7F; q[2] = (at >> 7) & 0x7F; q[3] = (at >> 14) & 0x7F;
                System.arraycopy(pk, 0, q, 4, pk.length);
                rc = l.request(SloopLink.SMP_WRITE, q, 1000, 1)[4];   // slot, offset (3), rc
                if (rc != 0) throw new IOException("Writing sample slot USR" + (k + 1) + " failed (code " + rc + ")");
                done += cnt;
                p.at(done, total);
            }
            int[] hp = pack7(d, 0, SMP_HDR_LEN);
            int[] q = new int[1 + hp.length];
            q[0] = k;
            System.arraycopy(hp, 0, q, 1, hp.length);
            rc = l.request(SloopLink.SMP_END, q, 2000, 0)[1];
            if (rc != 0) throw new IOException("Finishing sample slot USR" + (k + 1) + " failed (code " + rc + ")");
        }
    }

    private static boolean known(int id) {
        for (int r : RESTORE) if (r == id) return true;
        for (int s : SAMPLES) if (s == id) return true;
        return false;
    }

    /** "FUN6".. as stored, low byte first: the project format, 0 when it is not a project. */
    private static int projFormat(byte[] d) {
        return d != null && d.length >= 4 && d[1] == 0x4E && d[2] == 0x55 && d[3] == 0x46 ? d[0] - 0x30 : 0;
    }

    private static boolean fwAtLeast(String v, int... want) {
        Matcher mt = Pattern.compile("(\\d+)\\.(\\d+)(?:\\.(\\d+))?").matcher(v == null ? "" : v);
        if (!mt.find()) return false;
        int[] a = {Integer.parseInt(mt.group(1)), Integer.parseInt(mt.group(2)), mt.group(3) == null ? 0 : Integer.parseInt(mt.group(3))};
        for (int i = 0; i < 3; i++) if (a[i] != want[i]) return a[i] > want[i];
        return true;
    }

    // ---- encodings -----------------------------------------------------------------------

    static void u35enc(long v, int[] out, int at) {
        for (int k = 0; k < 5; k++) out[at + k] = (int) ((v >>> (7 * k)) & 0x7F);
    }

    static long u35dec(int[] a, int[] pos) {
        long v = 0;
        for (int k = 0; k < 5; k++) v |= ((long) a[pos[0]++]) << (7 * k);
        return v & 0xFFFFFFFFL;
    }

    /** Groups of up to 7 bytes, each preceded by one byte holding their top bits. */
    static int[] pack7(byte[] b, int off, int len) {
        int[] out = new int[len + (len + 6) / 7];
        int o = 0;
        for (int i = 0; i < len; i += 7) {
            int g = Math.min(7, len - i), top = 0;
            for (int j = 0; j < g; j++) top |= ((b[off + i + j] >> 7) & 1) << j;
            out[o++] = top;
            for (int j = 0; j < g; j++) out[o++] = b[off + i + j] & 0x7F;
        }
        return out;
    }

    static byte[] unpack7(int[] a, int from) {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        for (int i = from; i < a.length; i += 8) {
            int top = a[i];
            for (int j = 0; j < 7 && i + 1 + j < a.length; j++) out.write(a[i + 1 + j] | (((top >> j) & 1) << 7));
        }
        return out.toByteArray();
    }

    private static final long[] CRC_TABLE = new long[256];
    static {
        for (int n = 0; n < 256; n++) {
            long c = n;
            for (int k = 0; k < 8; k++) c = (c & 1) != 0 ? 0xEDB88320L ^ (c >>> 1) : c >>> 1;
            CRC_TABLE[n] = c;
        }
    }

    static long crc32(byte[] b) {
        long c = 0xFFFFFFFFL;
        for (byte x : b) c = CRC_TABLE[(int) ((c ^ x) & 0xFF)] ^ (c >>> 8);
        return (c ^ 0xFFFFFFFFL) & 0xFFFFFFFFL;
    }
}
