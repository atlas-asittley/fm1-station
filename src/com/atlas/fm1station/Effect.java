package com.atlas.fm1station;

import java.util.Locale;

/**
 * One effect in a track's chain. Each has named parameters (number ranges or a list of choices), can be switched
 * off without losing its settings, and processes stereo interleaved blocks in place, keeping its state between
 * blocks. The DSP is written here from the standard textbook designs (no outside code).
 */
abstract class Effect {
    static final String[] TYPES = {"Auto-tune", "Compressor", "Reverb", "Delay", "Distortion", "Phaser", "Flanger"};
    static final String[] BLURBS = {
            "Snaps your voice to the nearest note: gently, or hard for the robotic sound.",
            "Evens out loud and quiet; heavier settings squash it flat and upfront.",
            "Puts it in a space: a room, a hall, a plate.",
            "Echoes in time with the song.",
            "Grit, crunch or fuzz.",
            "A sweeping, swirling sound.",
            "A jet-plane whoosh: a short, moving echo.",
    };

    /** A setting: a number between min and max, or (with choices) an index into a list. */
    static final class Param {
        final String key, label, unit;
        final double min, max, def;
        final String[] choices;
        volatile double v;

        Param(String key, String label, double min, double max, double def, String unit) {
            this.key = key; this.label = label; this.min = min; this.max = max; this.def = def; this.unit = unit;
            this.choices = null; this.v = def;
        }

        Param(String key, String label, String[] choices, int def) {
            this.key = key; this.label = label; this.choices = choices; this.min = 0; this.max = choices.length - 1;
            this.def = def; this.unit = ""; this.v = def;
        }

        String text() {
            if (choices != null) return choices[(int) Math.round(v)];
            double a = Math.abs(v);
            String num = a >= 100 || unit.equals("%") ? String.format(Locale.US, "%.0f", v)
                    : a >= 10 ? String.format(Locale.US, "%.1f", v) : String.format(Locale.US, "%.2f", v);
            return num + (unit.isEmpty() ? "" : unit.equals("%") ? "%" : " " + unit);
        }
    }

    /** A named set of values for some of an effect's settings. */
    static final class Preset {
        final String name;
        final Object[] kv;   // key, value, key, value…
        Preset(String name, Object... kv) { this.name = name; this.kv = kv; }
    }

    /** Ready-made settings per effect, for when you don't want to set every value yourself. */
    static Preset[] presets(String type) {
        switch (type) {
            case "Compressor": return new Preset[]{
                    new Preset("Gentle vocal", "threshold", -18.0, "ratio", 3.0, "attack", 10.0, "release", 150.0, "makeup", 4.0, "mix", 100.0),
                    new Preset("Upfront vocal", "threshold", -26.0, "ratio", 4.0, "attack", 5.0, "release", 100.0, "makeup", 9.0, "mix", 100.0),
                    new Preset("Heavy squash", "threshold", -40.0, "ratio", 12.0, "attack", 1.0, "release", 80.0, "makeup", 18.0, "mix", 100.0),
                    new Preset("Parallel punch", "threshold", -40.0, "ratio", 8.0, "attack", 1.0, "release", 60.0, "makeup", 18.0, "mix", 40.0),
                    new Preset("Drums glue", "threshold", -20.0, "ratio", 4.0, "attack", 25.0, "release", 120.0, "makeup", 5.0, "mix", 100.0),
            };
            case "Reverb": return new Preset[]{
                    new Preset("Subtle room", "kind", 0.0, "mix", 12.0, "size", 50.0, "tone", 45.0, "predelay", 8.0, "width", 80.0),
                    new Preset("Vocal hall", "kind", 1.0, "mix", 25.0, "size", 85.0, "tone", 55.0, "predelay", 30.0, "width", 100.0),
                    new Preset("Bright plate", "kind", 2.0, "mix", 22.0, "size", 75.0, "tone", 85.0, "predelay", 10.0, "width", 100.0),
                    new Preset("Huge cathedral", "kind", 3.0, "mix", 40.0, "size", 97.0, "tone", 40.0, "predelay", 45.0, "width", 100.0),
                    new Preset("Tight booth", "kind", 4.0, "mix", 15.0, "size", 25.0, "tone", 50.0, "predelay", 2.0, "width", 60.0),
            };
            case "Delay": return new Preset[]{
                    new Preset("Slapback", "time", 0.0, "mix", 25.0, "feedback", 0.0, "tone", 60.0, "pingpong", 0.0),
                    new Preset("Eighth echo", "time", 1.0, "mix", 22.0, "feedback", 30.0, "tone", 60.0, "pingpong", 0.0),
                    new Preset("Dotted eighth", "time", 2.0, "mix", 25.0, "feedback", 40.0, "tone", 65.0, "pingpong", 0.0),
                    new Preset("Wide ping-pong", "time", 1.0, "mix", 30.0, "feedback", 45.0, "tone", 60.0, "pingpong", 1.0),
                    new Preset("Long dark echo", "time", 5.0, "mix", 30.0, "feedback", 70.0, "tone", 25.0, "pingpong", 0.0),
            };
            case "Distortion": return new Preset[]{
                    new Preset("Warm saturation", "kind", 0.0, "drive", 8.0, "tone", 60.0, "mix", 100.0, "output", -3.0),
                    new Preset("Crunch", "kind", 1.0, "drive", 18.0, "tone", 55.0, "mix", 100.0, "output", -8.0),
                    new Preset("Fuzz", "kind", 2.0, "drive", 32.0, "tone", 50.0, "mix", 100.0, "output", -12.0),
                    new Preset("Telephone", "kind", 1.0, "drive", 14.0, "tone", 8.0, "mix", 100.0, "output", -4.0),
                    new Preset("Grit underneath", "kind", 1.0, "drive", 24.0, "tone", 60.0, "mix", 30.0, "output", -2.0),
            };
            case "Phaser": return new Preset[]{
                    new Preset("Slow sweep", "rate", 0.2, "depth", 70.0, "feedback", 30.0, "mix", 50.0),
                    new Preset("Fast swirl", "rate", 2.5, "depth", 60.0, "feedback", 40.0, "mix", 50.0),
                    new Preset("Deep and sharp", "rate", 0.5, "depth", 100.0, "feedback", 80.0, "mix", 60.0),
            };
            case "Auto-tune": return new Preset[]{
                    new Preset("Natural", "speed", 60.0, "amount", 80.0),
                    new Preset("Tight pop", "speed", 15.0, "amount", 100.0),
                    new Preset("Robot (hard snap)", "speed", 0.0, "amount", 100.0),
            };
            case "Flanger": return new Preset[]{
                    new Preset("Gentle", "rate", 0.15, "depth", 1.5, "delay", 1.5, "feedback", 30.0, "mix", 40.0),
                    new Preset("Jet", "rate", 0.1, "depth", 4.0, "delay", 0.8, "feedback", 70.0, "mix", 50.0),
                    new Preset("Metallic", "rate", 0.4, "depth", 2.0, "delay", 2.0, "feedback", -85.0, "mix", 55.0),
            };
            default: return new Preset[0];
        }
    }

    void apply(Preset pr) {
        for (int i = 0; i + 1 < pr.kv.length; i += 2) {
            Param x = p((String) pr.kv[i]);
            x.v = Math.max(x.min, Math.min(x.max, (Double) pr.kv[i + 1]));
        }
    }

    final String type;
    final int rate;
    volatile boolean on = true;
    Param[] params;

    Effect(String type, int rate) { this.type = type; this.rate = rate; }

    Param p(String key) { for (Param x : params) if (x.key.equals(key)) return x; throw new IllegalArgumentException(key); }

    double v(String key) { return p(key).v; }

    abstract void process(float[] b, int n, double bpm);

    void reset() { }

    boolean ringing() { return false; }

    /** Called when a "kind" choice changes: presets for the other settings. */
    void onChoice(Param changed) { }

    /** A few words on its main settings, for the chain list. */
    abstract String summary();

    static Effect create(String type, int rate) {
        switch (type) {
            case "Compressor": return new Compressor(rate);
            case "Reverb": return new Reverb(rate);
            case "Delay": return new Delay(rate);
            case "Distortion": return new Distortion(rate);
            case "Phaser": return new Phaser(rate);
            case "Flanger": return new Flanger(rate);
            case "Auto-tune": return new AutoTune(rate);
            default: return null;
        }
    }

    // ---- Compressor ----------------------------------------------------------------------------------

    static final class Compressor extends Effect {
        private double env;
        volatile double reductionDb;   // for the meter

        Compressor(int rate) {
            super("Compressor", rate);
            params = new Param[]{
                    new Param("threshold", "Threshold", -60, 0, -18, "dB"),
                    new Param("ratio", "Ratio", 1, 20, 4, ":1"),
                    new Param("attack", "Attack", 0.1, 100, 5, "ms"),
                    new Param("release", "Release", 10, 1000, 120, "ms"),
                    new Param("makeup", "Make-up gain", 0, 30, 6, "dB"),
                    new Param("mix", "Mix (parallel)", 0, 100, 100, "%"),
            };
        }

        @Override void reset() { env = 0; reductionDb = 0; }

        @Override void process(float[] b, int n, double bpm) {
            double thr = v("threshold"), ratio = v("ratio"), makeup = v("makeup"), mix = v("mix") / 100;
            double att = Math.exp(-1.0 / (v("attack") * 0.001 * rate)), rel = Math.exp(-1.0 / (v("release") * 0.001 * rate));
            double worst = 0;
            for (int i = 0; i < n; i++) {
                double x = Math.max(Math.abs(b[2 * i]), Math.abs(b[2 * i + 1]));
                env = x > env ? att * env + (1 - att) * x : rel * env + (1 - rel) * x;
                double over = 20 * Math.log10(env + 1e-9) - thr;
                double red = over > 0 ? over * (1 - 1 / ratio) : 0;
                worst = Math.max(worst, red);
                float g = (float) Math.pow(10, (makeup - red) / 20);
                float wet = (float) mix, dry = (float) (1 - mix);
                b[2 * i] = b[2 * i] * (dry + wet * g);
                b[2 * i + 1] = b[2 * i + 1] * (dry + wet * g);
            }
            reductionDb = worst;
        }

        @Override String summary() {
            return String.format(Locale.US, "%.0f dB, %.1f:1", v("threshold"), v("ratio"));
        }
    }

    // ---- Reverb: Schroeder/Moorer comb + allpass network, as in the public-domain Freeverb --------------

    static final class Reverb extends Effect {
        static final String[] KINDS = {"Room", "Hall", "Plate", "Cathedral", "Small booth"};
        //                                   size  tone  pre-delay(ms)
        private static final double[][] PRESET = {{55, 45, 8}, {85, 55, 25}, {75, 85, 0}, {97, 40, 45}, {25, 50, 2}};
        private static final int[] COMBS = {1116, 1188, 1277, 1356, 1422, 1491, 1557, 1617};
        private static final int[] AP = {556, 441, 341, 225};
        private final float[][] cbL = new float[8][], cbR = new float[8][];
        private final int[] ciL = new int[8], ciR = new int[8];
        private final float[] stL = new float[8], stR = new float[8];
        private final float[][] abL = new float[4][], abR = new float[4][];
        private final int[] aiL = new int[4], aiR = new int[4];
        private final float[] pre;
        private int preW;
        private double tail;

        Reverb(int rate) {
            super("Reverb", rate);
            params = new Param[]{
                    new Param("kind", "Kind", KINDS, 1),
                    new Param("mix", "Mix (how much reverb)", 0, 100, 25, "%"),
                    new Param("size", "Size / length", 0, 100, 85, "%"),
                    new Param("tone", "Tone (dark to bright)", 0, 100, 55, "%"),
                    new Param("predelay", "Pre-delay", 0, 200, 25, "ms"),
                    new Param("width", "Stereo width", 0, 100, 100, "%"),
            };
            double k = rate / 44100.0;
            for (int i = 0; i < 8; i++) { cbL[i] = new float[(int) (COMBS[i] * k)]; cbR[i] = new float[(int) ((COMBS[i] + 23) * k)]; }
            for (int i = 0; i < 4; i++) { abL[i] = new float[(int) (AP[i] * k)]; abR[i] = new float[(int) ((AP[i] + 23) * k)]; }
            pre = new float[(int) (0.21 * rate)];
        }

        @Override void onChoice(Param c) {
            double[] pr = PRESET[(int) Math.round(c.v)];
            p("size").v = pr[0]; p("tone").v = pr[1]; p("predelay").v = pr[2];
        }

        @Override void reset() {
            for (float[] a : cbL) java.util.Arrays.fill(a, 0);
            for (float[] a : cbR) java.util.Arrays.fill(a, 0);
            for (float[] a : abL) java.util.Arrays.fill(a, 0);
            for (float[] a : abR) java.util.Arrays.fill(a, 0);
            java.util.Arrays.fill(stL, 0); java.util.Arrays.fill(stR, 0); java.util.Arrays.fill(pre, 0);
            tail = 0;
        }

        @Override boolean ringing() { return tail > 1e-5; }

        @Override void process(float[] b, int n, double bpm) {
            float mix = (float) (v("mix") / 100);
            float room = (float) (0.7 + 0.28 * v("size") / 100);
            float damp = (float) (0.05 + 0.6 * (1 - v("tone") / 100));
            int pd = (int) Math.min(pre.length - 1, v("predelay") * 0.001 * rate);
            float width = (float) (v("width") / 100);
            float w1 = mix * 3 * (width / 2 + 0.5f), w2 = mix * 3 * ((1 - width) / 2);
            double t = 0;
            for (int i = 0; i < n; i++) {
                pre[preW] = (b[2 * i] + b[2 * i + 1]) * 0.015f;
                int r = preW - pd; if (r < 0) r += pre.length;
                float in = pre[r];
                if (++preW >= pre.length) preW = 0;
                float l = 0, rr = 0;
                for (int k = 0; k < 8; k++) {
                    float o = cbL[k][ciL[k]]; stL[k] = o * (1 - damp) + stL[k] * damp; cbL[k][ciL[k]] = in + stL[k] * room;
                    if (++ciL[k] >= cbL[k].length) ciL[k] = 0; l += o;
                    o = cbR[k][ciR[k]]; stR[k] = o * (1 - damp) + stR[k] * damp; cbR[k][ciR[k]] = in + stR[k] * room;
                    if (++ciR[k] >= cbR[k].length) ciR[k] = 0; rr += o;
                }
                for (int k = 0; k < 4; k++) {
                    float bo = abL[k][aiL[k]]; float o = -l + bo; abL[k][aiL[k]] = l + bo * 0.5f; l = o;
                    if (++aiL[k] >= abL[k].length) aiL[k] = 0;
                    bo = abR[k][aiR[k]]; o = -rr + bo; abR[k][aiR[k]] = rr + bo * 0.5f; rr = o;
                    if (++aiR[k] >= abR[k].length) aiR[k] = 0;
                }
                b[2 * i] += l * w1 + rr * w2;
                b[2 * i + 1] += rr * w1 + l * w2;
                t = Math.max(t, Math.abs(l) + Math.abs(rr) + Math.abs(in));
            }
            tail = t;
        }

        @Override String summary() { return p("kind").text() + ", " + p("mix").text(); }
    }

    // ---- Delay: in time with the song ----------------------------------------------------------------

    static final class Delay extends Effect {
        static final String[] TIMES = {"1/16", "1/8", "1/8 dotted", "1/8 triplet", "1/4", "1/4 dotted", "1/2", "1 bar"};
        private static final double[] BEATS = {0.25, 0.5, 0.75, 1.0 / 3, 1, 1.5, 2, 4};
        private final float[] dl, dr;
        private int w;
        private float lpL, lpR;
        private double tail;

        Delay(int rate) {
            super("Delay", rate);
            params = new Param[]{
                    new Param("time", "Time", TIMES, 2),
                    new Param("mix", "Mix", 0, 100, 25, "%"),
                    new Param("feedback", "Repeats (feedback)", 0, 95, 35, "%"),
                    new Param("tone", "Tone (dark to bright)", 0, 100, 60, "%"),
                    new Param("pingpong", "Ping-pong (left/right)", new String[]{"Off", "On"}, 0),
            };
            dl = new float[rate * 7];
            dr = new float[rate * 7];
        }

        @Override void reset() { java.util.Arrays.fill(dl, 0); java.util.Arrays.fill(dr, 0); lpL = lpR = 0; tail = 0; }

        @Override boolean ringing() { return tail > 1e-5; }

        @Override void process(float[] b, int n, double bpm) {
            int d = (int) Math.min(dl.length - 1, BEATS[(int) Math.round(v("time"))] * 60.0 / bpm * rate);
            float mix = (float) (v("mix") / 100), fb = (float) (v("feedback") / 100);
            float a = (float) Math.exp(-2 * Math.PI * (800 + 15000 * v("tone") / 100) / rate);
            boolean pp = v("pingpong") >= 0.5;
            double t = 0;
            for (int i = 0; i < n; i++) {
                int r = w - d; if (r < 0) r += dl.length;
                float yl = dl[r], yr = dr[r];
                lpL = (1 - a) * yl + a * lpL; lpR = (1 - a) * yr + a * lpR;
                float xl = b[2 * i], xr = b[2 * i + 1];
                if (pp) { dl[w] = (xl + xr) * 0.5f + lpR * fb; dr[w] = lpL * fb; }
                else { dl[w] = xl + lpL * fb; dr[w] = xr + lpR * fb; }
                if (++w >= dl.length) w = 0;
                b[2 * i] = xl + yl * mix;
                b[2 * i + 1] = xr + yr * mix;
                t = Math.max(t, Math.abs(yl) + Math.abs(yr));
            }
            tail = t;
        }

        @Override String summary() { return p("time").text() + ", " + p("mix").text(); }
    }

    // ---- Distortion ----------------------------------------------------------------------------------

    static final class Distortion extends Effect {
        static final String[] KINDS = {"Warm (soft)", "Crunch (hard)", "Fuzz"};
        private float lpL, lpR;

        Distortion(int rate) {
            super("Distortion", rate);
            params = new Param[]{
                    new Param("kind", "Kind", KINDS, 0),
                    new Param("drive", "Drive", 0, 40, 12, "dB"),
                    new Param("tone", "Tone (dark to bright)", 0, 100, 60, "%"),
                    new Param("mix", "Mix", 0, 100, 100, "%"),
                    new Param("output", "Output", -24, 6, -6, "dB"),
            };
        }

        @Override void reset() { lpL = lpR = 0; }

        private static float shape(int kind, float x) {
            switch (kind) {
                case 1: return Math.max(-0.8f, Math.min(0.8f, x)) / 0.8f;
                case 2: return x > 0 ? (float) (1 - Math.exp(-x)) : (float) (-1 + Math.exp(x * 0.6)) * 0.9f;
                default: return (float) Math.tanh(x);
            }
        }

        @Override void process(float[] b, int n, double bpm) {
            int kind = (int) Math.round(v("kind"));
            float g = (float) Math.pow(10, v("drive") / 20), out = (float) Math.pow(10, v("output") / 20);
            float mix = (float) (v("mix") / 100);
            float a = (float) Math.exp(-2 * Math.PI * (600 + 14000 * v("tone") / 100) / rate);
            for (int i = 0; i < n; i++) {
                float l = shape(kind, b[2 * i] * g), r = shape(kind, b[2 * i + 1] * g);
                lpL = (1 - a) * l + a * lpL; lpR = (1 - a) * r + a * lpR;
                b[2 * i] = (b[2 * i] * (1 - mix) + lpL * mix) * out;
                b[2 * i + 1] = (b[2 * i + 1] * (1 - mix) + lpR * mix) * out;
            }
        }

        @Override String summary() { return p("kind").text() + ", " + p("drive").text(); }
    }

    // ---- Phaser: six allpass stages swept by a slow wave ---------------------------------------------

    static final class Phaser extends Effect {
        private final float[] xl = new float[6], yl = new float[6], xr = new float[6], yr = new float[6];
        private double phase;
        private float fbL, fbR;

        Phaser(int rate) {
            super("Phaser", rate);
            params = new Param[]{
                    new Param("rate", "Speed", 0.05, 5, 0.4, "Hz"),
                    new Param("depth", "Depth", 0, 100, 70, "%"),
                    new Param("feedback", "Feedback (sharper)", 0, 90, 40, "%"),
                    new Param("mix", "Mix", 0, 100, 50, "%"),
            };
        }

        @Override void reset() {
            java.util.Arrays.fill(xl, 0); java.util.Arrays.fill(yl, 0); java.util.Arrays.fill(xr, 0); java.util.Arrays.fill(yr, 0);
            fbL = fbR = 0;
        }

        private static float coef(double f, int rate) {
            double t = Math.tan(Math.PI * Math.min(f, rate * 0.45) / rate);
            return (float) ((1 - t) / (1 + t));
        }

        @Override void process(float[] b, int n, double bpm) {
            double inc = 2 * Math.PI * v("rate") / rate, depth = v("depth") / 100;
            float fb = (float) (v("feedback") / 100), mix = (float) (v("mix") / 100);
            for (int i = 0; i < n; i++) {
                double lfoL = 0.5 + 0.5 * Math.sin(phase), lfoR = 0.5 + 0.5 * Math.sin(phase + Math.PI / 2);
                phase += inc; if (phase > 2 * Math.PI) phase -= 2 * Math.PI;
                float aL = coef(250 * Math.pow(12, lfoL * depth), rate), aR = coef(250 * Math.pow(12, lfoR * depth), rate);
                float sl = b[2 * i] + fbL * fb, sr = b[2 * i + 1] + fbR * fb;
                for (int k = 0; k < 6; k++) {
                    float o = aL * sl + xl[k] - aL * yl[k]; xl[k] = sl; yl[k] = o; sl = o;
                    o = aR * sr + xr[k] - aR * yr[k]; xr[k] = sr; yr[k] = o; sr = o;
                }
                fbL = sl; fbR = sr;
                b[2 * i] = b[2 * i] * (1 - mix * 0.5f) + sl * mix * 0.5f;
                b[2 * i + 1] = b[2 * i + 1] * (1 - mix * 0.5f) + sr * mix * 0.5f;
            }
        }

        @Override String summary() { return p("rate").text() + ", " + p("depth").text(); }
    }

    // ---- Auto-tune: hear the note being sung, snap it to the nearest allowed note ----------------------
    //
    // Pitch is found with the YIN method (de Cheveigné & Kawahara, 2002) on a half-rate copy of the sound, every
    // 256 samples. The correction is eased toward its target ("Speed": 0 = instant, the robotic effect) and applied
    // by a delay-line pitch shifter: two read taps sliding through a short window, cross-faded so their sum stays
    // even. Notes default to all twelve (no key needed); a key and scale can narrow them.

    static final class AutoTune extends Effect {
        static final String[] KEYS = {"Any (all notes)", "C", "C#", "D", "Eb", "E", "F", "F#", "G", "Ab", "A", "Bb", "B"};
        private static final int[] MAJOR = {0, 2, 4, 5, 7, 9, 11}, MINOR = {0, 2, 3, 5, 7, 8, 10};
        private static final int HOP = 256, AN = 2048;          // analysis every HOP samples over AN samples
        private final float[] hist = new float[AN];
        private int hw, sinceHop;
        private final float[] dline = new float[8192];
        private int dw;
        private double phase, corrNow, corrTarget;
        private final int win;
        volatile double heardMidi = -1, targetMidi = -1;          // for the screen

        AutoTune(int rate) {
            super("Auto-tune", rate);
            params = new Param[]{
                    new Param("speed", "Speed (0 = robotic snap)", 0, 200, 20, "ms"),
                    new Param("amount", "Amount", 0, 100, 100, "%"),
                    new Param("key", "Key (optional)", KEYS, 0),
                    new Param("scale", "Scale (with a key)", new String[]{"Major", "Minor"}, 0),
                    new Param("mix", "Mix", 0, 100, 100, "%"),
            };
            win = Math.max(256, rate / 48);                       // ~21 ms
        }

        @Override void reset() {
            java.util.Arrays.fill(hist, 0); java.util.Arrays.fill(dline, 0);
            corrNow = corrTarget = 0; phase = 0; heardMidi = targetMidi = -1;
        }

        /** The nearest allowed note to a (fractional) MIDI note. */
        private double snap(double midi) {
            int key = (int) Math.round(v("key"));
            if (key == 0) return Math.round(midi);
            int root = key - 1;
            int[] sc = v("scale") >= 0.5 ? MINOR : MAJOR;
            double best = Math.round(midi), bd = 99;
            for (int o = -1; o <= 1; o++) {
                int base = (int) Math.floor(midi / 12) * 12 + o * 12;
                for (int d : sc) {
                    double n = base + root + d;
                    if (Math.abs(n - midi) < bd) { bd = Math.abs(n - midi); best = n; }
                }
            }
            return best;
        }

        /** YIN on the last AN samples, decimated by 2. Returns Hz, or -1 when not clearly a note. */
        private double detect() {
            int n = AN / 2, sr = rate / 2;
            float[] x = new float[n];
            for (int i = 0; i < n; i++) {
                int a = (hw + 2 * i) % AN, b = (hw + 2 * i + 1) % AN;
                x[i] = (hist[a] + hist[b]) * 0.5f;
            }
            double energy = 0;
            for (float v : x) energy += v * v;
            if (energy / n < 1e-6) return -1;                      // silence
            int tMin = Math.max(2, sr / 1000), tMax = Math.min(n / 2, sr / 70);
            int W = n - tMax;
            double[] d = new double[tMax + 1];
            for (int t = 1; t <= tMax; t++) {
                double sum = 0;
                for (int i = 0; i < W; i++) { double df = x[i] - x[i + t]; sum += df * df; }
                d[t] = sum;
            }
            double run = 0;
            double[] cm = new double[tMax + 1];
            cm[0] = 1;
            for (int t = 1; t <= tMax; t++) { run += d[t]; cm[t] = run > 0 ? d[t] * t / run : 1; }
            int tau = -1;
            for (int t = tMin; t <= tMax; t++) {
                if (cm[t] < 0.15) {
                    while (t + 1 <= tMax && cm[t + 1] < cm[t]) t++;
                    tau = t;
                    break;
                }
            }
            if (tau < 0) return -1;
            double tt = tau;                                       // parabolic refinement
            if (tau > 1 && tau < tMax) {
                double a = cm[tau - 1], b = cm[tau], c = cm[tau + 1], den = a + c - 2 * b;
                if (Math.abs(den) > 1e-12) tt = tau + 0.5 * (a - c) / den;
            }
            return sr / tt;
        }

        @Override void process(float[] b, int n, double bpm) {
            double amount = v("amount") / 100, mix = v("mix") / 100;
            double sp = v("speed");
            double ease = sp <= 0.5 ? 1 : 1 - Math.exp(-1.0 / (sp * 0.001 * rate));
            int dlen = dline.length;
            for (int i = 0; i < n; i++) {
                float x = (b[2 * i] + b[2 * i + 1]) * 0.5f;
                hist[hw] = x;
                if (++hw >= AN) hw = 0;
                if (++sinceHop >= HOP) {
                    sinceHop = 0;
                    double f = detect();
                    if (f > 0) {
                        double midi = 69 + 12 * Math.log(f / 440) / Math.log(2);
                        double tgt = snap(midi);
                        heardMidi = midi; targetMidi = tgt;
                        corrTarget = (tgt - midi) * amount;
                    } else {
                        heardMidi = targetMidi = -1;
                        corrTarget = 0;
                    }
                }
                corrNow += (corrTarget - corrNow) * ease;
                double ratio = Math.pow(2, corrNow / 12);
                dline[dw] = x;
                phase += (1 - ratio) / win;
                if (phase >= 1) phase -= 1; else if (phase < 0) phase += 1;
                double p2 = phase + 0.5; if (p2 >= 1) p2 -= 1;
                float y = (float) (tap(dw, 2 + phase * win) * Math.pow(Math.sin(Math.PI * phase), 2)
                        + tap(dw, 2 + p2 * win) * Math.pow(Math.sin(Math.PI * p2), 2));
                if (++dw >= dlen) dw = 0;
                float out = (float) (x * (1 - mix) + y * mix);
                float side = (b[2 * i] - b[2 * i + 1]) * 0.5f * (float) (1 - mix);
                b[2 * i] = out + side;
                b[2 * i + 1] = out - side;
            }
        }

        private float tap(int w, double back) {
            double pos = w - back;
            while (pos < 0) pos += dline.length;
            int i0 = (int) pos;
            float f = (float) (pos - i0);
            return dline[i0 % dline.length] * (1 - f) + dline[(i0 + 1) % dline.length] * f;
        }

        static String noteName(double midi) {
            String[] nm = {"C", "C#", "D", "Eb", "E", "F", "F#", "G", "Ab", "A", "Bb", "B"};
            int m = (int) Math.round(midi);
            return nm[((m % 12) + 12) % 12] + (m / 12 - 1);
        }

        @Override String summary() {
            return (v("key") < 0.5 ? "all notes" : p("key").text() + " " + p("scale").text().toLowerCase()) + ", " + p("speed").text();
        }
    }

    // ---- Flanger: a very short echo whose length sweeps ----------------------------------------------

    static final class Flanger extends Effect {
        private final float[] bl, br;
        private int w;
        private double phase;

        Flanger(int rate) {
            super("Flanger", rate);
            params = new Param[]{
                    new Param("rate", "Speed", 0.05, 5, 0.25, "Hz"),
                    new Param("depth", "Depth", 0, 5, 2, "ms"),
                    new Param("delay", "Base delay", 0.3, 10, 1, "ms"),
                    new Param("feedback", "Feedback (metallic)", -90, 90, 50, "%"),
                    new Param("mix", "Mix", 0, 100, 50, "%"),
            };
            bl = new float[(int) (0.02 * rate)];
            br = new float[(int) (0.02 * rate)];
        }

        @Override void reset() { java.util.Arrays.fill(bl, 0); java.util.Arrays.fill(br, 0); }

        private float read(float[] buf, double back) {
            double pos = w - back;
            while (pos < 0) pos += buf.length;
            int i0 = (int) pos, i1 = (i0 + 1) % buf.length;
            float f = (float) (pos - i0);
            return buf[i0 % buf.length] * (1 - f) + buf[i1] * f;
        }

        @Override void process(float[] b, int n, double bpm) {
            double inc = 2 * Math.PI * v("rate") / rate, base = v("delay") * 0.001 * rate, dep = v("depth") * 0.001 * rate;
            float fb = (float) (v("feedback") / 100), mix = (float) (v("mix") / 100);
            for (int i = 0; i < n; i++) {
                double dL = base + dep * (0.5 + 0.5 * Math.sin(phase)), dR = base + dep * (0.5 + 0.5 * Math.sin(phase + Math.PI / 2));
                phase += inc; if (phase > 2 * Math.PI) phase -= 2 * Math.PI;
                dL = Math.min(bl.length - 2, Math.max(1, dL)); dR = Math.min(br.length - 2, Math.max(1, dR));
                float yl = read(bl, dL), yr = read(br, dR);
                float xl = b[2 * i], xr = b[2 * i + 1];
                bl[w] = xl + yl * fb;
                br[w] = xr + yr * fb;
                if (++w >= bl.length) w = 0;
                b[2 * i] = xl * (1 - mix * 0.5f) + yl * mix * 0.5f;
                b[2 * i + 1] = xr * (1 - mix * 0.5f) + yr * mix * 0.5f;
            }
        }

        @Override String summary() { return p("rate").text() + ", " + p("feedback").text(); }
    }
}
