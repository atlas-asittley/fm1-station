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

    private static int v14(int[] a, int at) { return (a[at] | (a[at + 1] << 7)) - 8192; }
}
