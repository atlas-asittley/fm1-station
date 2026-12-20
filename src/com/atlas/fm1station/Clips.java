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
        double framesPerTick;
        boolean measured;
        long shiftFrames;

        /** Moves the cut by d frames, keeping whole bars inside the take. */
        void shift(long d, long totalFrames) {
            startFrame = Math.max(0, startFrame + d);
            double bar = 96 * framesPerTick;
            while (bars > 1 && startFrame + Math.round(bars * bar) > totalFrames) bars--;
            frames = Math.min(Math.round(bars * bar), totalFrames - startFrame);
        }
    }

    private Clips() {}

    /** Where to cut, or null when the take has no usable clock / START, or less than a bar. */
    static Cut plan(Recorder.Timing t, int rate, long totalFrames) {
        List<Long> ticks;
        synchronized (t) { ticks = new java.util.ArrayList<>(t.ticks); }
        int n = ticks.size();
        if (n < 48 || t.start < 0) return null;
        // least squares over (i, ticks[i])
        double sx = 0, sy = 0, sxx = 0, sxy = 0;
        for (int i = 0; i < n; i++) {
            double y = ticks.get(i);
            sx += i; sy += y; sxx += (double) i * i; sxy += i * y;
        }
        double b = (n * sxy - sx * sy) / (n * sxx - sx * sx);   // frames per tick
        double a = (sy - b * sx) / n;
        if (!(b > 0)) return null;
        int k0 = t.startTick;                                    // the first tick after START, by arrival order
        if (k0 < 0 || k0 >= n) return null;
        double start = a + b * k0;
        long end = t.stop >= 0 ? Math.min(t.stop, totalFrames) : totalFrames;
        double bar = 96 * b;                                     // 24 ticks a beat, 4 beats
        int bars = (int) Math.floor((end - start) / bar + 0.02); // a hair of slack for a stop right on the bar
        if (bars < 1) return null;
        Cut c = new Cut();
        c.bpm = 60.0 * rate / (24 * b);
        c.bars = bars;
        c.framesPerTick = b;
        c.startFrame = Math.max(0, Math.round(start));
        c.frames = Math.min(Math.round(bars * bar), totalFrames - c.startFrame);
        return c;
    }

    /**
     * Measures how far the sound sits from the clock (the MIDI and audio paths have different delays) and moves the
     * cut by that much: an onset curve of the take (rises in energy, 0.25 ms hops) is scored on the 16th-note grid the
     * clock gives, for shifts of -50..+50 ms; the best-scoring shift is where the hits really are. Returns the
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
        int maxShift = rate / 20;                               // 50 ms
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
