package com.atlas.fm1station;

import com.atlas.fm1station.addons.Addon;

import java.io.File;
import java.io.IOException;
import java.io.RandomAccessFile;
import java.util.ArrayList;
import java.util.List;

/**
 * Separate tracks: during one raw recording the app plays the FM-1 once per track with only that track on (the
 * firmware add-on supplies the mute and PLAY commands), then cuts each track's clip from its SECOND play, which
 * already carries the tails (reverb, echo, release) spilling over from the end of the first, as a seamless loop needs.
 * Drums go first so their hits measure the MIDI-vs-audio delay used for every track.
 */
final class TrackPasses implements Recorder.Script {
    interface Progress { void at(String what); }

    static final class Pass {
        final Addon.Track track;
        int startIndex = -1;   // into Timing.starts
        Pass(Addon.Track t) { track = t; }
    }

    private final Addon addon;
    private final double bpm;
    private int rate;
    private final Progress progress;
    private Recorder.Timing timing;
    final List<Pass> passes = new ArrayList<>();
    private final Addon.Track[] tracks;

    TrackPasses(Addon addon, Addon.Track[] tracks, double bpm, int rate, Progress progress) {
        this.addon = addon; this.tracks = tracks; this.bpm = bpm; this.rate = rate; this.progress = progress;
        for (int order : new int[]{3, 0, 1, 2}) {
            if (order < tracks.length && !tracks[order].muted && tracks[order].loopBeats > 0) passes.add(new Pass(tracks[order]));
        }
    }

    long loopFrames(Addon.Track t) { return Math.round(t.loopBeats * 60.0 / bpm * rate); }

    @Override public void run(Recorder r) throws Exception {
        timing = r.timing();
        long until = System.currentTimeMillis() + 3000;
        while (!r.canTalk() && System.currentTimeMillis() < until) Thread.sleep(20);
        if (!r.canTalk()) throw new IOException("Couldn't talk to the FM-1 while recording");
        send(r, addon.playFrame(false));
        sleepFrames(r, rate / 2);
        try {
            int n = 0;
            for (Pass p : passes) {
                n++;
                progress.at("Recording " + p.track.name + " (" + n + " of " + passes.size() + ")…");
                for (Addon.Track t : tracks) send(r, addon.muteFrame(t.index, t.index != p.track.index));
                sleepFrames(r, rate / 5);
                int before;
                synchronized (timing) { before = timing.starts.size(); }
                send(r, addon.playFrame(true));
                long deadline = System.currentTimeMillis() + 2000;
                for (;;) {
                    synchronized (timing) { if (timing.starts.size() > before) break; }
                    if (System.currentTimeMillis() > deadline) throw new IOException("The FM-1 didn't start playing");
                    if (!r.isRunning()) throw new IOException("Stopped");
                    Thread.sleep(5);
                }
                long startFrame;
                synchronized (timing) { p.startIndex = before; startFrame = timing.starts.get(before)[0]; }
                long end = startFrame + 2 * loopFrames(p.track) + rate / 5;
                while (r.frames() < end) { if (!r.isRunning()) throw new IOException("Stopped"); Thread.sleep(10); }
                send(r, addon.playFrame(false));
                sleepFrames(r, rate);              // let the tail ring out before the next pass
            }
        } finally {
            send(r, addon.playFrame(false));
            for (Addon.Track t : tracks) send(r, addon.muteFrame(t.index, t.muted));   // as they were
        }
    }

    private static void send(Recorder r, byte[] f) {
        if (f != null) r.sysex(f, 300);
    }

    private static void sleepFrames(Recorder r, long frames) throws InterruptedException, IOException {
        long end = r.frames() + frames;
        while (r.frames() < end) { if (!r.isRunning()) throw new IOException("Stopped"); Thread.sleep(10); }
    }

    // ---- after the take -------------------------------------------------------------------------------

    static final class Result {
        final Addon.Track track;
        final File clip;
        final double bars;
        Result(Addon.Track t, File f, double bars) { track = t; clip = f; this.bars = bars; }
    }

    /**
     * Cuts each pass's clip. delayFallback is used when the drums give no clear hits. Returns the clips with sound in
     * them (silent tracks are left out), and sets measuredDelay[0] (frames) when the delay was measured.
     */
    List<Result> cut(File take, int takeRate, long totalFrames, File dir, long delayFallback, long[] measuredDelay) throws IOException {
        rate = takeRate;
        if (timing == null) return new ArrayList<>();
        double framesPerTick = rate * 60.0 / (bpm * 24);
        Long delay = null;
        List<Result> out = new ArrayList<>();
        for (Pass p : passes) {
            if (p.startIndex < 0) continue;
            long downbeat;
            synchronized (timing) {
                long[] st = timing.starts.get(p.startIndex);
                int k = (int) st[1];
                downbeat = k < timing.ticks.size() ? timing.ticks.get(k) : st[0];
            }
            long loop = loopFrames(p.track);
            if (delay == null) {
                Clips.Cut c = new Clips.Cut();
                c.startFrame = downbeat;
                c.framesPerTick = framesPerTick;
                c.frames = Math.min(2 * loop, totalFrames - downbeat);
                c.rate = rate;
                long d = Clips.align(take, c, rate);
                if (c.measured) { delay = d; measuredDelay[0] = d; }
            }
            long d = delay != null ? delay : delayFallback;
            Clips.Cut c = new Clips.Cut();
            c.startFrame = Math.max(0, downbeat + loop + d);
            c.frames = Math.min(loop, totalFrames - c.startFrame);
            if (c.frames < loop * 0.98) continue;                   // the take ended early
            if (peak(take, c.startFrame, c.frames) < 0.003f) continue; // nothing on this track
            File f = new File(dir, "track" + p.track.index + ".wav");
            Clips.write(take, f, c);
            out.add(new Result(p.track, f, p.track.loopBeats / 4));
        }
        return out;
    }

    private static float peak(File wav, long from, long n) throws IOException {
        try (RandomAccessFile in = new RandomAccessFile(wav, "r")) {
            byte[] h = new byte[44];
            in.readFully(h);
            int ch = (h[22] & 0xFF) | ((h[23] & 0xFF) << 8);
            int bps = ((h[34] & 0xFF) | ((h[35] & 0xFF) << 8)) / 8;
            int block = ch * bps;
            in.seek(44 + from * block);
            byte[] buf = new byte[block * 4096];
            float pk = 0;
            long left = n;
            while (left > 0) {
                int want = (int) Math.min(4096, left);
                in.readFully(buf, 0, want * block);
                for (int i = bps - 2; i < want * block; i += bps) {
                    float a = Math.abs((short) ((buf[i] & 0xFF) | (buf[i + 1] << 8))) / 32768f;
                    if (a > pk) pk = a;
                }
                left -= want;
            }
            return pk;
        }
    }
}
