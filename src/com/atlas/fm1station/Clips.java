package com.atlas.fm1station;

import java.io.File;
import java.io.IOException;
import java.io.RandomAccessFile;
import java.util.List;

/**
 * Cuts a recording to whole bars using the FM-1's MIDI clock (core: any firmware that sends clock and START).
 * The clock's ticks are fitted with a straight line (frame = a + b * tick), which averages out the few
 * milliseconds of jitter in when each tick arrived; beat 1 is the first tick received after START; 4/4 assumed.
 */
final class Clips {
    static final class Cut {
        double bpm;
        int bars;
        long startFrame, frames;
        double framesPerTick, loopSimilarity;
        boolean measured;
        long shiftFrames, end;
        int rate;

        /** Bars, length and tempo from the start, the end and the bar length. */
        void recount(long totalFrames) {
            double bar = 96 * framesPerTick;
            long stop = Math.min(end, totalFrames);
            bars = (int) Math.floor((stop - startFrame) / bar + 0.02);
            while (bars > 1 && startFrame + Math.round(bars * bar) > totalFrames) bars--;
            frames = Math.max(0, Math.min(Math.round(bars * bar), totalFrames - startFrame));
            bpm = 60.0 * rate / (24 * framesPerTick);
        }

        /** Moves the cut by d frames, keeping whole bars inside the take. */
        void shift(long d, long totalFrames) {
            startFrame = Math.max(0, startFrame + d);
            recount(totalFrames);
        }
    }

    private Clips() {}

    /**
     * Where to cut, or null when there is no START or less than a bar. The tempo comes from the firmware add-on when
     * it can say (tempoHint), else from the clock; {@link #refine} then measures the true bar length from the sound.
     */
    static Cut plan(Recorder.Timing t, int rate, long totalFrames, double tempoHint) {
        List<Long> ticks;
        synchronized (t) { ticks = new java.util.ArrayList<>(t.ticks); }
        int n = ticks.size();
        if (t.start < 0) return null;
        double b;
        if (tempoHint > 0) b = rate * 60.0 / (tempoHint * 24);
        else {
            if (n < 48) return null;
            double sx = 0, sy = 0, sxx = 0, sxy = 0;   // least squares over (i, ticks[i])
            for (int i = 0; i < n; i++) {
                double y = ticks.get(i);
                sx += i; sy += y; sxx += (double) i * i; sxy += i * y;
            }
            b = (n * sxy - sx * sy) / (n * sxx - sx * sx);
        }
        if (!(b > 0)) return null;
        double start = t.start;
        if (t.startTick >= 0 && t.startTick < n) start = ticks.get(t.startTick);   // the downbeat's pulse
        Cut c = new Cut();
        c.end = t.stop >= 0 ? Math.min(t.stop, totalFrames) : totalFrames;
        c.framesPerTick = b;
        c.startFrame = Math.max(0, Math.round(start));
        c.rate = rate;
        c.recount(totalFrames);
        return c.bars < 1 ? null : c;
    }

    /**
     * The exact bar length from the sound: the take's first bar is compared with what follows it at every lag within
     * 2 % of the estimate when the firmware gave the tempo, else 25 % (coarse on a 16x-reduced copy, then sample by sample); where the pattern repeats best is
     * one bar, or the pattern's own length when it is longer than a bar. Needs about two plays of the loop.
     */
    static boolean refine(File wav, Cut c, long totalFrames, boolean tempoKnown) throws IOException {
        long est = Math.round(96 * c.framesPerTick);
        double range = tempoKnown ? 0.02 : 0.25;                 // a known tempo only needs checking
        int L = (int) est, lo = (int) (est * (1 - range)), hi = (int) (est * (1 + range));
        // compare the first 0.9 bar with what follows: needs (1 + range + 0.9) bars, so about two plays
        int cmp = (int) (est * 0.9);
        long need = c.startFrame + hi + cmp + 64;
        if (need > Math.min(totalFrames, c.end + est / 8)) return false;
        float[] x = mono(wav, c.startFrame, (int) (need - c.startFrame));
        L = cmp;
        int D = 16;
        float[] y = new float[x.length / D];
        for (int i = 0; i < y.length; i++) { float sum = 0; for (int k = 0; k < D; k++) sum += Math.abs(x[i * D + k]); y[i] = sum; }
        int bestLag = -1;
        double best = -2;
        int len = L / D;
        for (int lag = lo / D; lag <= hi / D; lag++) {
            double r = ncc(y, 0, y, lag, Math.min(len, y.length - lag));
            if (r > best) { best = r; bestLag = lag * D; }
        }
        if (bestLag < 0 || best < 0.5) return false;
        int fineLen = Math.min(L, x.length - bestLag - D);
        double fb = -2;
        int fl = bestLag;
        for (int lag = bestLag - 2 * D; lag <= bestLag + 2 * D; lag++) {
            if (lag <= 0 || lag + fineLen > x.length) continue;
            double r = ncc(x, 0, x, lag, fineLen);
            if (r > fb) { fb = r; fl = lag; }
        }
        // a pattern longer than a bar repeats at whole bars of it; keep the bar near the estimate when it fits
        double bars = Math.max(1, Math.round(fl / (double) est));
        c.framesPerTick = fl / bars / 96.0;
        c.loopSimilarity = fb;
        c.recount(totalFrames);
        return true;
    }

    private static double ncc(float[] a, int ia, float[] b, int ib, int n) {
        double ab = 0, aa = 0, bb = 0;
        for (int i = 0; i < n; i++) { double p = a[ia + i], q = b[ib + i]; ab += p * q; aa += p * p; bb += q * q; }
        return aa > 0 && bb > 0 ? ab / Math.sqrt(aa * bb) : 0;
    }

    /** Frames [from, from + n) of a 44-byte-header PCM WAV, channels averaged. */
    private static float[] mono(File wav, long from, int n) throws IOException {
        try (RandomAccessFile in = new RandomAccessFile(wav, "r")) {
            byte[] h = new byte[44];
            in.readFully(h);
            int ch = (h[22] & 0xFF) | ((h[23] & 0xFF) << 8);
            int bps = ((h[34] & 0xFF) | ((h[35] & 0xFF) << 8)) / 8;
            int block = ch * bps;
            byte[] buf = new byte[n * block];
            in.seek(44 + from * block);
            in.readFully(buf);
            float[] out = new float[n];
            for (int f = 0; f < n; f++) {
                float sum = 0;
                for (int k = 0; k < ch; k++) {
                    int p = f * block + k * bps + bps - 2;
                    sum += (short) ((buf[p] & 0xFF) | (buf[p + 1] << 8));
                }
                out[f] = sum / ch;
            }
            return out;
        }
    }

    /**
     * Measures how far the sound sits from the clock (the MIDI and audio paths have different delays) and moves the
     * cut by that much: an onset curve of the take (rises in energy, 0.25 ms hops) is scored on the 16th-note grid the
     * clock gives, for shifts up to 70 ms (under half a 16th) either way; the best-scoring shift is where the hits really are. Returns the
     * shift in frames, or 0 when the take has no clear hits (cut.measured stays false).
     */
    static long align(File wav, Cut c, int rate) throws IOException {
        int hop = Math.max(1, rate / 4000);                     // 0.25 ms
        float[] env;
        try (RandomAccessFile in = new RandomAccessFile(wav, "r")) {
            byte[] h = new byte[44];
            in.readFully(h);
            int ch = (h[22] & 0xFF) | ((h[23] & 0xFF) << 8);
            int bps = ((h[34] & 0xFF) | ((h[35] & 0xFF) << 8)) / 8;
            int block = ch * bps;
            long total = (in.length() - 44) / block;
            int n = (int) (total / hop);
            env = new float[n];
            byte[] buf = new byte[hop * block];
            for (int i = 0; i < n; i++) {
                in.readFully(buf);
                double e = 0;
                for (int f = 0; f < hop; f++) {
                    for (int k = 0; k < ch; k++) {
                        int p = f * block + k * bps + bps - 2;          // top 16 bits of the sample
                        int v = (buf[p] & 0xFF) | (buf[p + 1] << 8);
                        e += (double) v * v;
                    }
                }
                env[i] = (float) Math.log10(1e-9 + e / (hop * ch));
            }
        }
        float[] onset = new float[env.length];
        for (int i = 1; i < env.length; i++) onset[i] = Math.max(0, env[i] - env[i - 1]);
        double sixteenth = c.framesPerTick * 6;
        int maxShift = (int) Math.min(rate * 0.07, c.framesPerTick * 3 * 0.9);   // 70 ms, under half a 16th
        double best = -1, second = -1;
        long bestShift = 0;
        double avg = 0;
        int grid = 0;
        for (int d = -maxShift; d <= maxShift; d += Math.max(1, rate / 4000)) {   // 0.25 ms steps
            double score = 0;
            int cnt = 0;
            for (double pos = c.startFrame + d; pos < c.startFrame + c.frames; pos += sixteenth) {
                int i = (int) Math.floor(pos / hop);
                if (i < 1 || i + 1 >= onset.length) continue;
                score += Math.max(onset[i], Math.max(onset[i - 1], onset[i + 1]));
                cnt++;
            }
            if (cnt == 0) continue;
            score /= cnt;
            avg += score;
            grid++;
            if (score > best) { second = best; best = score; bestShift = d; }
        }
        if (grid == 0) return 0;
        avg /= grid;
        if (best < avg * 2) return 0;                            // no clear hits on the grid: don't guess
        c.measured = true;
        c.shiftFrames = bestShift;
        return bestShift;
    }

    /** Writes frames [start, start + frames) of a 44-byte-header PCM WAV to a new WAV. */
    static void write(File src, File dst, Cut c) throws IOException {
        try (RandomAccessFile in = new RandomAccessFile(src, "r"); RandomAccessFile out = new RandomAccessFile(dst, "rw")) {
            byte[] h = new byte[44];
            in.readFully(h);
            int blockAlign = (h[32] & 0xFF) | ((h[33] & 0xFF) << 8);
            long len = c.frames * blockAlign;
            putInt(h, 4, (int) (36 + len));
            putInt(h, 40, (int) len);
            out.setLength(0);
            out.write(h);
            in.seek(44 + c.startFrame * blockAlign);
            byte[] buf = new byte[1 << 16];
            long left = len;
            while (left > 0) {
                int r = in.read(buf, 0, (int) Math.min(buf.length, left));
                if (r <= 0) break;
                out.write(buf, 0, r);
                left -= r;
            }
        }
    }

    private static void putInt(byte[] b, int o, int v) {
        b[o] = (byte) v; b[o + 1] = (byte) (v >> 8); b[o + 2] = (byte) (v >> 16); b[o + 3] = (byte) (v >> 24);
    }
}
