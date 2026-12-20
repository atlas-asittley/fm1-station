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
        c.startFrame = Math.max(0, Math.round(start));
        c.frames = Math.min(Math.round(bars * bar), totalFrames - c.startFrame);
        return c;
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
