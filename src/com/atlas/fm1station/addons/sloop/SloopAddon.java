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
    /** Why the last detect found no SLOOP, in plain words. */
    public static volatile String lastProblem = "";

    public static SloopAddon detect(Context ctx) {
        for (int attempt = 0; attempt < 3; attempt++) {      // the MIDI port can be slow to come back after a recording
            SloopLink l = null;
            try {
                l = SloopLink.open(ctx);
                SloopBackup.Info info = SloopBackup.info(l);
                if (info.version.toUpperCase().contains("SLOOP")) { lastProblem = ""; return new SloopAddon(info.version); }
                lastProblem = "the FM-1 answered as " + info.version + ", not SLOOP";
                return null;
            } catch (Exception e) {
                lastProblem = e.getMessage() == null ? e.toString() : e.getMessage();
            } finally {
                if (l != null) l.close();
            }
            try { Thread.sleep(800); } catch (InterruptedException ie) { return null; }
        }
        return null;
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
            int[] c = clickId(l);                                // a click that's always on would be in every import
            if (c != null && v14(l.request(SloopLink.GET, new int[]{1, c[0]}, 500, 1), 2) == c[3])
                out.add(new Setting("The FM-1's click (metronome) is always on, so it would be recorded into your imports.",
                        "Tap GLO until the GLOBAL page and set CLICK to REC.", true, c[0], c[2]));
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
            try {                                              // the drum kit's name, e.g. "Drums · 909"
                int[] in = l.request(SloopLink.INFO, new int[0], 1000, 2);
                int i = 0;
                while (i < in.length && in[i] != 0) i++;
                int nEng = in[i + 1], pE0 = in[i + 5];
                int[] tr = l.request(27, new int[0], 500, 1);
                int sel = tr[0];
                for (int t = 0; t < 4 && 2 + t * 6 < tr.length; t++) {
                    if (tr[2 + t * 6] < nEng) continue;        // the drum track has engine byte NENGINES
                    if (sel != t) l.request(27, new int[]{t}, 500, 1);   // DESC of P_E0 lists kits only with the drums selected
                    Desc kit = desc(l, 0, pE0);
                    int k = v14(l.request(SloopLink.TRACK_PARAM, new int[]{t, pE0}, 500, 1), 2) - kit.min;
                    if (sel != t) l.request(27, new int[]{sel}, 500, 1);
                    if (k >= 0 && k < kit.names.size() && !kit.names.get(k).isEmpty())
                        names[t] = "Drums · " + kit.names.get(k).replace('/', '-');
                }
            } catch (Exception ignored) {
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

    // ---- jamming helpers -------------------------------------------------------------------------------

    @Override public boolean canJam() { return true; }

    /** A DESC reply: label, min, and the enum names (if any). */
    private static final class Desc {
        String label; int min; List<String> names = new ArrayList<>();
    }

    private static Desc desc(SloopLink l, int scope, int id) throws IOException {
        int[] d = l.request(SloopLink.DESC, new int[]{scope, id}, 500, 1);
        Desc o = new Desc();
        int p = 9;
        StringBuilder label = new StringBuilder();
        while (p < d.length && d[p] != 0) label.append((char) d[p++]);
        p++;
        while (p < d.length && d[p] != 0) p++;     // unit
        p++;
        o.label = label.toString();
        o.min = d.length > 4 ? v14(d, 3) : 0;
        while (p < d.length) {
            StringBuilder n = new StringBuilder();
            while (p < d.length && d[p] != 0) n.append((char) d[p++]);
            p++;
            o.names.add(n.toString().trim());
        }
        return o;
    }

    private static List<String> strings(int[] a, int[] at, int count) {
        List<String> out = new ArrayList<>();
        for (int k = 0; k < count && at[0] < a.length; k++) {
            StringBuilder b = new StringBuilder();
            while (at[0] < a.length && a[at[0]] != 0) b.append((char) a[at[0]++]);
            at[0]++;
            out.add(b.toString().trim());
        }
        return out;
    }

    @Override public String randomSounds(Context ctx) throws IOException {
        java.util.Random rnd = new java.util.Random();
        SloopLink l = SloopLink.open(ctx);
        try {
            // INFO: version, NENGINES, P_COUNT, G_COUNT, NSTEP, P_E0, engine names
            int[] in = l.request(SloopLink.INFO, new int[0], 1000, 2);
            int i = 0;
            while (i < in.length && in[i] != 0) i++;
            i++;
            int nEng = in[i], pE0 = in[i + 4];
            int[] at = {i + 5};
            List<String> engines = strings(in, at, nEng);
            // every factory sound of the engines that don't need your own samples
            List<int[]> pool = new ArrayList<>();
            java.util.Map<Integer, List<String>> names = new java.util.HashMap<>();
            for (int e = 0; e < nEng; e++) {
                String en = e < engines.size() ? engines.get(e) : "";
                if (en.startsWith("SAMPL") || en.startsWith("SLICE") || en.startsWith("GRAIN")) continue;
                int[] nm = l.request(10, new int[]{e}, 800, 1);   // NAMES: engine, count, names
                int[] p = {2};
                List<String> list = strings(nm, p, nm.length > 1 ? nm[1] : 0);
                names.put(e, list);
                for (int k = 0; k < list.size(); k++) pool.add(new int[]{e, k});
            }
            if (pool.isEmpty()) throw new IOException("The FM-1 didn't list any sounds");
            int[] tr = l.request(27, new int[0], 500, 1);     // TRACK: sel, NTRK, per track engine, preset, level v14, mute, armed
            int sel = tr[0], ntrk = tr[1];
            StringBuilder out = new StringBuilder();
            int drum = -1;
            for (int t = 0; t < ntrk && 2 + t * 6 < tr.length; t++) {
                if (tr[2 + t * 6] >= nEng) { drum = t; continue; }
                int[] pick = pool.get(rnd.nextInt(pool.size()));
                l.request(27, new int[]{t}, 500, 1);           // select the track
                l.request(8, new int[]{pick[0], pick[1]}, 1500, 1);   // PRESET: engine, preset
                out.append("Track ").append(t + 1).append(": ").append(names.get(pick[0]).get(pick[1]))
                        .append(" (").append(engines.get(pick[0])).append(")\n");
            }
            if (drum >= 0) {
                l.request(27, new int[]{drum}, 500, 1);
                Desc kit = desc(l, 0, pE0);                     // with the drum track selected: the KIT list
                List<Integer> ok = new ArrayList<>();
                for (int k = 0; k < kit.names.size(); k++) {
                    String n = kit.names.get(k);
                    if (!n.startsWith("USR") && !n.startsWith("SYN")) ok.add(k);   // not your own (maybe empty) kits
                }
                if (!ok.isEmpty()) {
                    int k = ok.get(rnd.nextInt(ok.size()));
                    setTrack(l, drum, pE0, kit.min + k);
                    out.append("Drums: ").append(kit.names.get(k)).append(" kit\n");
                }
            }
            if (sel < ntrk) l.request(27, new int[]{sel}, 500, 1);   // back to the track you had
            return out.toString().trim();
        } finally {
            l.close();
        }
    }

    @Override public void hiHat(Context ctx, int every) throws IOException {
        SloopLink l = SloopLink.open(ctx);
        try {
            SloopBackup.Info info = SloopBackup.info(l);
            int len = -1, div = -1, mute = -1;
            List<String> divNames = null;
            int divMin = 0;
            for (int id = 0; id < info.pcount; id++) {
                Desc d = desc(l, 0, id);
                if (d.label.equals("LEN") && len < 0) len = id;
                else if (d.label.equals("MUTE") && mute < 0) mute = id;
                else if (d.label.equals("DIV") && div < 0) { div = id; divNames = d.names; divMin = d.min; }
            }
            if (len < 0 || div < 0) throw new IOException("This SLOOP version doesn't have the settings needed");
            int[] tr = l.request(27, new int[0], 500, 1);
            int drum = 3;
            int nEng = nEngines(l);
            for (int t = 0; t < tr[1] && 2 + t * 6 < tr.length; t++) if (tr[2 + t * 6] >= nEng) drum = t;   // the drum track: engine byte NENGINES
            int steps = v14(l.request(SloopLink.TRACK_PARAM, new int[]{drum, len}, 500, 1), 2);
            int dv = v14(l.request(SloopLink.TRACK_PARAM, new int[]{drum, div}, 500, 1), 2) - divMin;
            double stepB = stepBeats(dv >= 0 && dv < divNames.size() ? divNames.get(dv) : "1/16");
            double gap = every == 1 ? 1.0 : 0.5;                  // beats between hats
            final int HAT = 4;
            for (int step = 0; step < steps; step++) {
                int[] r = l.request(SloopLink.DRUM_STEP, new int[]{step}, 500, 1);
                if (r.length < 14) continue;
                long on = r[1] | (r[2] << 7) | ((long) r[3] << 14);
                long lvl = 0, rat = 0;
                for (int k = 0; k < 5; k++) { lvl |= (long) r[4 + k] << (7 * k); rat |= (long) r[9 + k] << (7 * k); }
                double beat = step * stepB;
                boolean want = every > 0 && Math.abs(beat / gap - Math.rint(beat / gap)) < 1e-6;
                boolean has = (on & (1L << HAT)) != 0;
                if (every > 0 && (!want || has)) continue;        // adding: only where a hat belongs and isn't
                if (every == 0 && !has) continue;                 // taking off: only where there is one
                if (every > 0) on |= 1L << HAT; else on &= ~(1L << HAT);
                lvl &= ~(3L << (2 * HAT));                        // NORM
                rat &= ~(3L << (2 * HAT));                        // x1
                int[] q = new int[14];
                q[0] = step;
                q[1] = (int) (on & 0x7F); q[2] = (int) ((on >> 7) & 0x7F); q[3] = (int) ((on >> 14) & 0x03);
                for (int k = 0; k < 5; k++) { q[4 + k] = (int) ((lvl >> (7 * k)) & 0x7F); q[9 + k] = (int) ((rat >> (7 * k)) & 0x7F); }
                l.request(SloopLink.DRUM_STEP, q, 500, 1);
            }
            if (every > 0 && mute >= 0) setTrack(l, drum, mute, 0);   // so you hear it
        } finally {
            l.close();
        }
    }

    private static int nEngines(SloopLink l) throws IOException {
        int[] in = l.request(SloopLink.INFO, new int[0], 1000, 2);
        int i = 0;
        while (i < in.length && in[i] != 0) i++;
        return in[i + 1];
    }

    /** The global labelled CLICK (OFF, REC, ON): its id and the value of OFF, or null. */
    private static int[] clickId(SloopLink l) throws IOException {
        SloopBackup.Info info = SloopBackup.info(l);
        for (int id = 0; id < info.gcount; id++) {
            Desc d = desc(l, 1, id);
            if (d.label.equals("CLICK") && d.names.contains("REC")) return new int[]{id, d.min + d.names.indexOf("OFF"), d.min + d.names.indexOf("REC"), d.min + d.names.indexOf("ON")};
        }
        return null;
    }

    @Override public void click(Context ctx, int mode) throws IOException {
        SloopLink l = SloopLink.open(ctx);
        try {
            int[] c = clickId(l);
            if (c == null) throw new IOException("This SLOOP version has no click setting");
            int v = c[1 + mode] + 8192;
            l.request(SloopLink.SET, new int[]{1, c[0], v & 0x7F, (v >> 7) & 0x7F}, 500, 1);
        } finally {
            l.close();
        }
    }

    @Override public int click(Context ctx) {
        SloopLink l = null;
        try {
            l = SloopLink.open(ctx);
            int[] c = clickId(l);
            if (c == null) return -1;
            int now = v14(l.request(SloopLink.GET, new int[]{1, c[0]}, 500, 1), 2);
            for (int m = 0; m < 3; m++) if (c[1 + m] == now) return m;
            return -1;
        } catch (Exception e) {
            return -1;
        } finally {
            if (l != null) l.close();
        }
    }

    private static void setTrack(SloopLink l, int track, int id, int value) throws IOException {
        int v = value + 8192;
        l.request(SloopLink.TRACK_PARAM, new int[]{track, id, v & 0x7F, (v >> 7) & 0x7F}, 500, 1);
    }

    private static int v14(int[] a, int at) { return (a[at] | (a[at + 1] << 7)) - 8192; }
}
