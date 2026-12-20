package com.atlas.fm1station.addons.sloop;

import android.content.Context;

import com.atlas.fm1station.addons.Addon;

import org.json.JSONObject;

import java.io.IOException;
import java.util.ArrayList;
import java.util.List;

/** SLOOP (isod89/sloop-fm1): songs over its editor protocol, and its clock settings. */
public final class SloopAddon implements Addon {
    private final String version;

    private SloopAddon(String version) { this.version = version; }

    /** A SloopAddon when the FM-1 answers SLOOP's INFO, else null. */
    public static SloopAddon detect(Context ctx) {
        SloopLink l = null;
        try {
            l = SloopLink.open(ctx);
            SloopBackup.Info info = SloopBackup.info(l);
            return info.version.toUpperCase().contains("SLOOP") ? new SloopAddon(info.version) : null;
        } catch (Exception e) {
            return null;
        } finally {
            if (l != null) l.close();
        }
    }

    @Override public String name() { return version; }

    @Override public boolean canSaveSongs() { return true; }

    @Override public JSONObject saveSong(Context ctx, Progress p) throws Exception {
        SloopLink l = SloopLink.open(ctx);
        try { return SloopBackup.capture(l, p::at); } finally { l.close(); }
    }

    @Override public void putSong(Context ctx, JSONObject song, Progress p) throws Exception {
        SloopBackup.objects(song);                       // check before touching the FM-1
        SloopLink l = SloopLink.open(ctx);
        try { SloopBackup.restore(l, song, p::at); } finally { l.close(); }
    }

    // ---- settings: the clock goes out on USB (GLO > MIDI 3 > CLOCK = OUT), which needs SYNC = INT ----------

    private static final class Want {
        final String label, value, problem, byHand;
        Want(String label, String value, String problem, String byHand) {
            this.label = label; this.value = value; this.problem = problem; this.byHand = byHand;
        }
    }

    private static final Want[] WANTS = {
        new Want("SYNC", "INT", "The FM-1 is following an outside tempo (SYNC isn't INT), so it won't send its beat signal.",
                "Tap GLO until the SYSTEM page and set SYNC to INT."),
        new Want("CLOCK", "OUT", "The FM-1's beat signal (clock out) is off, so recordings can't be cut to the bar.",
                "Tap GLO until the MIDI 3 page and turn knob 4 (CLOCK) to OUT."),
    };

    @Override public List<Setting> checkSettings(Context ctx) throws IOException {
        List<Setting> out = new ArrayList<>();
        SloopLink l = SloopLink.open(ctx);
        try {
            SloopBackup.Info info = SloopBackup.info(l);
            for (int id = 0; id < info.gcount; id++) {
                int[] d = l.request(SloopLink.DESC, new int[]{1, id}, 500, 1);
                // scope, id, fmt, min v14, max v14, def v14, label, unit, then enum names
                int p = 9;
                StringBuilder label = new StringBuilder();
                while (p < d.length && d[p] != 0) label.append((char) d[p++]);
                p++;
                while (p < d.length && d[p] != 0) p++;     // unit
                p++;
                for (Want w : WANTS) {
                    if (!w.label.equals(label.toString())) continue;
                    int min = v14(d, 3);
                    List<String> names = new ArrayList<>();
                    while (p < d.length) {
                        StringBuilder n = new StringBuilder();
                        while (p < d.length && d[p] != 0) n.append((char) d[p++]);
                        p++;
                        names.add(n.toString());
                    }
                    int wanted = min + names.indexOf(w.value);
                    if (wanted < min) continue;            // not the setting we think it is
                    int[] g = l.request(SloopLink.GET, new int[]{1, id}, 500, 1);
                    if (v14(g, 2) != wanted) out.add(new Setting(w.problem, w.byHand, true, id, wanted));
                }
            }
        } finally {
            l.close();
        }
        return out;
    }

    @Override public void fixSettings(Context ctx, List<Setting> s) throws IOException {
        SloopLink l = SloopLink.open(ctx);
        try {
            for (Setting x : s) {
                int v = x.wanted + 8192;
                l.request(SloopLink.SET, new int[]{1, (Integer) x.key, v & 0x7F, (v >> 7) & 0x7F}, 500, 1);
            }
        } finally {
            l.close();
        }
    }

    /** Global BPM (found by its DESC label), read with GET. */
    @Override public double tempo(Context ctx) {
        SloopLink l = null;
        try {
            l = SloopLink.open(ctx);
            SloopBackup.Info info = SloopBackup.info(l);
            for (int id = 0; id < info.gcount; id++) {
                int[] d = l.request(SloopLink.DESC, new int[]{1, id}, 500, 1);
                StringBuilder label = new StringBuilder();
                for (int p = 9; p < d.length && d[p] != 0; p++) label.append((char) d[p]);
                if (!"BPM".equals(label.toString())) continue;
                int[] g = l.request(SloopLink.GET, new int[]{1, id}, 500, 1);
                return v14(g, 2);
            }
        } catch (Exception ignored) {
        } finally {
            if (l != null) l.close();
        }
        return 0;
    }

    /** SLOOP's BPM is a whole number (40-240). */
    @Override public boolean setTempo(Context ctx, double bpm) {
        SloopLink l = null;
        try {
            l = SloopLink.open(ctx);
            SloopBackup.Info info = SloopBackup.info(l);
            for (int id = 0; id < info.gcount; id++) {
                int[] d = l.request(SloopLink.DESC, new int[]{1, id}, 500, 1);
                StringBuilder label = new StringBuilder();
                for (int p = 9; p < d.length && d[p] != 0; p++) label.append((char) d[p]);
                if (!"BPM".equals(label.toString())) continue;
                int v = (int) Math.round(bpm) + 8192;
                int[] r = l.request(SloopLink.SET, new int[]{1, id, v & 0x7F, (v >> 7) & 0x7F}, 500, 1);
                return v14(r, 2) == Math.round(bpm);
            }
        } catch (Exception ignored) {
        } finally {
            if (l != null) l.close();
        }
        return false;
    }

    @Override public boolean canLoadTestBeat() { return true; }

    @Override public void loadTestBeat(Context ctx) throws IOException {
        SloopLink l = SloopLink.open(ctx);
        try {
            SloopBackup.Info info = SloopBackup.info(l);
            int len = -1, div = -1, mute = -1, div16 = -1;
            for (int id = 0; id < info.pcount; id++) {        // track parameters by their DESC labels
                int[] d = l.request(SloopLink.DESC, new int[]{0, id}, 500, 1);
                int p = 9;
                StringBuilder label = new StringBuilder();
                while (p < d.length && d[p] != 0) label.append((char) d[p++]);
                p++;
                while (p < d.length && d[p] != 0) p++;
                p++;
                String lb = label.toString();
                if (lb.equals("LEN") && len < 0) len = id;
                else if (lb.equals("MUTE") && mute < 0) mute = id;
                else if (lb.equals("DIV") && div < 0) {
                    int min = v14(d, 3), k = 0;
                    while (p < d.length) {
                        StringBuilder n = new StringBuilder();
                        while (p < d.length && d[p] != 0) n.append((char) d[p++]);
                        p++;
                        if (n.toString().equals("1/16")) { div16 = min + k; break; }
                        k++;
                    }
                    div = id;
                }
            }
            if (len < 0 || mute < 0 || div < 0 || div16 < 0) throw new IOException("This SLOOP version doesn't have the settings the test beat needs");
            final int drums = 3;
            setTrack(l, drums, len, 16);
            setTrack(l, drums, div, div16);
            setTrack(l, drums, mute, 0);
            for (int t = 0; t < 3; t++) setTrack(l, t, mute, 1);
            // lanes: 0 KICK, 2 SNARE, 4 HAT; level NORM (0), ratchet x1 (0)
            for (int step = 0; step < 16; step++) {
                int on = 0;
                if (step % 4 == 0) on |= 1;
                if (step == 4 || step == 12) on |= 1 << 2;
                if (step % 2 == 0) on |= 1 << 4;
                int[] q = new int[14];
                q[0] = step;
                q[1] = on & 0x7F; q[2] = (on >> 7) & 0x7F; q[3] = (on >> 14) & 0x03;
                l.request(SloopLink.DRUM_STEP, q, 500, 1);
            }
        } finally {
            l.close();
        }
    }

    // ---- separate tracks ------------------------------------------------------------------------------

    private int muteId = -1;

    /** Beats in one step for each DIV name (core.h div_units). */
    private static double stepBeats(String div) {
        switch (div) {
            case "1/4": return 1;
            case "1/8": return 0.5;
            case "1/16": return 0.25;
            case "1/32": return 0.125;
            case "8T": return 1.0 / 3;
            case "16T": return 1.0 / 6;
            case "1/2": return 2;
            case "1BAR": return 4;
            case "2BAR": return 8;
            default: return 0.25;
        }
    }

    @Override public Track[] tracks(Context ctx) {
        SloopLink l = null;
        try {
            l = SloopLink.open(ctx);
            SloopBackup.Info info = SloopBackup.info(l);
            int len = -1, div = -1, mute = -1;
            java.util.List<String> divNames = new ArrayList<>();
            int divMin = 0;
            for (int id = 0; id < info.pcount; id++) {
                int[] d = l.request(SloopLink.DESC, new int[]{0, id}, 500, 1);
                int p = 9;
                StringBuilder label = new StringBuilder();
                while (p < d.length && d[p] != 0) label.append((char) d[p++]);
                p++;
                while (p < d.length && d[p] != 0) p++;
                p++;
                String lb = label.toString();
                if (lb.equals("LEN") && len < 0) len = id;
                else if (lb.equals("MUTE") && mute < 0) mute = id;
                else if (lb.equals("DIV") && div < 0) {
                    div = id;
                    divMin = v14(d, 3);
                    while (p < d.length) {
                        StringBuilder n = new StringBuilder();
                        while (p < d.length && d[p] != 0) n.append((char) d[p++]);
                        p++;
                        divNames.add(n.toString());
                    }
                }
            }
            if (len < 0 || div < 0 || mute < 0) return null;
            muteId = mute;
            String[] names = {"Track 1", "Track 2", "Track 3", "Drums"};
            try {                                              // each synth track's sound name, e.g. "Track 1 · E.PIANO"
                int[] tr = l.request(27, new int[0], 500, 1);   // TRACK: sel, NTRK, per track engine, preset, level v14, mute, armed
                java.util.Map<Integer, List<String>> presetNames = new java.util.HashMap<>();
                for (int t = 0; t < 3 && 2 + t * 6 + 1 < tr.length; t++) {
                    int eng = tr[2 + t * 6], pre = tr[3 + t * 6];
                    if (!presetNames.containsKey(eng)) {
                        int[] nm = l.request(10, new int[]{eng}, 800, 1);   // NAMES: engine, count, names…
                        List<String> list = new ArrayList<>();
                        int p = 2;
                        for (int k = 0; k < nm[1] && p < nm.length; k++) {
                            StringBuilder b = new StringBuilder();
                            while (p < nm.length && nm[p] != 0) b.append((char) nm[p++]);
                            p++;
                            list.add(b.toString().trim().replace('/', '-'));
                        }
                        presetNames.put(eng, list);
                    }
                    List<String> list = presetNames.get(eng);
                    if (pre < list.size() && !list.get(pre).isEmpty()) names[t] = names[t] + " · " + list.get(pre);
                }
            } catch (Exception ignored) {
                // names are a nicety
            }
            Track[] out = new Track[4];
            for (int t = 0; t < 4; t++) {
                int steps = v14(l.request(SloopLink.TRACK_PARAM, new int[]{t, len}, 500, 1), 2);
                int dv = v14(l.request(SloopLink.TRACK_PARAM, new int[]{t, div}, 500, 1), 2) - divMin;
                int m = v14(l.request(SloopLink.TRACK_PARAM, new int[]{t, mute}, 500, 1), 2);
                String dn = dv >= 0 && dv < divNames.size() ? divNames.get(dv) : "1/16";
                out[t] = new Track(t, names[t], steps * stepBeats(dn), m != 0);
            }
            return out;
        } catch (Exception e) {
            return null;
        } finally {
            if (l != null) l.close();
        }
    }

    @Override public byte[] muteFrame(int track, boolean mute) {
        if (muteId < 0) return null;
        int v = (mute ? 1 : 0) + 8192;
        return new byte[]{(byte) 0xF0, 0x7D, 0x46, 0x4C, (byte) SloopLink.TRACK_PARAM, (byte) track, (byte) muteId,
                (byte) (v & 0x7F), (byte) ((v >> 7) & 0x7F), (byte) 0xF7};
    }

    /** LIVE (cmd 77, SLOOP 2.7) op 1: PLAY 1 play / 0 stop. */
    @Override public byte[] playFrame(boolean play) {
        return new byte[]{(byte) 0xF0, 0x7D, 0x46, 0x4C, 77, 1, (byte) (play ? 1 : 0), (byte) 0xF7};
    }

    private static void setTrack(SloopLink l, int track, int id, int value) throws IOException {
        int v = value + 8192;
        l.request(SloopLink.TRACK_PARAM, new int[]{track, id, v & 0x7F, (v >> 7) & 0x7F}, 500, 1);
    }

    private static int v14(int[] a, int at) { return (a[at] | (a[at + 1] << 7)) - 8192; }
}
