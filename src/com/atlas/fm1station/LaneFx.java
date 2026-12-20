package com.atlas.fm1station;

/**
 * One lane's effects, in order: compressor, then reverb. Each has a single "amount" from 0 (off) to 1.
 * Processes stereo interleaved blocks in place; keeps its state between blocks (so reverb tails ring on).
 */
final class LaneFx {
    volatile double compress;   // 0..1
    volatile double reverb;     // 0..1

    private final int rate;

    LaneFx(int rate) {
        this.rate = rate;
        double k = rate / 44100.0;
        for (int i = 0; i < COMBS.length; i++) {
            combL[i] = new Comb((int) (COMBS[i] * k));
            combR[i] = new Comb((int) ((COMBS[i] + SPREAD) * k));
        }
        for (int i = 0; i < ALLPASS.length; i++) {
            apL[i] = new Allpass((int) (ALLPASS[i] * k));
            apR[i] = new Allpass((int) ((ALLPASS[i] + SPREAD) * k));
        }
    }

    /** True if this lane must be processed even with no clip sounding (a reverb tail may still be ringing). */
    boolean ringing() { return reverb > 0 && tail > 1e-5; }

    /** Clears tails and the compressor's memory (on Play). */
    void reset() {
        for (Comb c : combL) c.clear();
        for (Comb c : combR) c.clear();
        for (Allpass a : apL) a.clear();
        for (Allpass a : apR) a.clear();
        env = 0;
        tail = 0;
    }

    void process(float[] buf, int n) {
        double cAmt = compress, rAmt = reverb;
        if (cAmt > 0) compress(buf, n, cAmt);
        if (rAmt > 0) reverb(buf, n, rAmt);
    }

    // ---- compressor: peak detector, gain computed in dB, automatic make-up ------------------------------

    private double env;

    private void compress(float[] buf, int n, double a) {
        double thr = -6 - 24 * a;                   // dB: more amount, lower threshold
        double ratio = 1 + 5 * a;                   // and a higher ratio
        double makeup = -thr * (1 - 1 / ratio) * 0.5;
        double att = Math.exp(-1.0 / (0.005 * rate)), rel = Math.exp(-1.0 / (0.12 * rate));
        for (int i = 0; i < n; i++) {
            double x = Math.max(Math.abs(buf[2 * i]), Math.abs(buf[2 * i + 1]));
            env = x > env ? att * env + (1 - att) * x : rel * env + (1 - rel) * x;
            double db = 20 * Math.log10(env + 1e-9);
            double over = db - thr;
            double gDb = (over > 0 ? -over * (1 - 1 / ratio) : 0) + makeup;
            float g = (float) Math.pow(10, gDb / 20);
            buf[2 * i] *= g;
            buf[2 * i + 1] *= g;
        }
    }

    // ---- reverb: the classic Schroeder/Moorer design as in the public-domain Freeverb -------------------

    private static final int[] COMBS = {1116, 1188, 1277, 1356, 1422, 1491, 1557, 1617};
    private static final int[] ALLPASS = {556, 441, 341, 225};
    private static final int SPREAD = 23;
    private final Comb[] combL = new Comb[8], combR = new Comb[8];
    private final Allpass[] apL = new Allpass[4], apR = new Allpass[4];
    private double tail;

    private void reverb(float[] buf, int n, double a) {
        float room = (float) (0.7 + 0.28 * (0.55 + 0.35 * a));   // more amount: a slightly bigger room too
        float damp = 0.25f;
        float wet = (float) (a * 0.9);
        double t = 0;
        for (int i = 0; i < n; i++) {
            float in = (buf[2 * i] + buf[2 * i + 1]) * 0.015f;
            float l = 0, r = 0;
            for (int k = 0; k < 8; k++) { l += combL[k].run(in, room, damp); r += combR[k].run(in, room, damp); }
            for (int k = 0; k < 4; k++) { l = apL[k].run(l); r = apR[k].run(r); }
            buf[2 * i] += l * wet * 3;
            buf[2 * i + 1] += r * wet * 3;
            t = Math.max(t, Math.abs(l) + Math.abs(r));
        }
        tail = t;
    }

    private static final class Comb {
        private final float[] b;
        private int i;
        private float store;
        Comb(int len) { b = new float[Math.max(1, len)]; }
        void clear() { java.util.Arrays.fill(b, 0); store = 0; }
        float run(float in, float feedback, float damp) {
            float out = b[i];
            store = out * (1 - damp) + store * damp;
            b[i] = in + store * feedback;
            if (++i >= b.length) i = 0;
            return out;
        }
    }

    private static final class Allpass {
        private final float[] b;
        private int i;
        Allpass(int len) { b = new float[Math.max(1, len)]; }
        void clear() { java.util.Arrays.fill(b, 0); }
        float run(float in) {
            float bo = b[i];
            float out = -in + bo;
            b[i] = in + bo * 0.5f;
            if (++i >= b.length) i = 0;
            return out;
        }
    }
}
