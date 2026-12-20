package com.atlas.fm1station;

import android.content.Context;
import android.content.SharedPreferences;
import android.media.AudioAttributes;
import android.media.AudioDeviceInfo;
import android.media.AudioFormat;
import android.media.AudioManager;
import android.media.AudioRecord;
import android.media.AudioTimestamp;
import android.media.AudioTrack;
import android.media.MediaRecorder;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

/**
 * Plays something in the singer's ears while the PHONE'S OWN microphone records, and works out which moment of
 * what was playing each recorded sample lines up with. Two clocks do most of it: the player's and the recorder's
 * timestamps (both on the system's monotonic clock). What they can't see (Bluetooth delays a phone doesn't report,
 * and the singer's own reaction) is measured once per headphones by the clap-along check and remembered.
 * Works the same with any headphones and any phone: nothing is assumed about either.
 */
final class VocalTake {
    /** Fills `out` (stereo, interleaved) with what plays at frames [frame, frame + n). */
    interface Source { void mix(long frame, float[] out, int n); }

    interface Listener { void onLevel(float peak); }

    private final Context ctx;
    private final int rate;
    private volatile boolean running;

    // what came out
    float[] mic;                 // the take, mono
    long micStartsAtPlayFrame;   // the play frame (in the Source's frames) the take's first sample lines up with
    String error;

    VocalTake(Context ctx, int rate) { this.ctx = ctx; this.rate = rate; }

    void stop() { running = false; }

    boolean isRunning() { return running; }

    // ---- per-headphones correction --------------------------------------------------------------------

    /**
     * The headphones to play to: Bluetooth first, then wired or USB headphones, else the phone's speaker (null).
     * A plugged-in synth (the FM-1 shows up as a USB audio device) is never taken for headphones, and the song is
     * sent to the chosen device explicitly, so the FM-1 can stay plugged in.
     */
    static AudioDeviceInfo output(Context ctx) {
        AudioManager am = (AudioManager) ctx.getSystemService(Context.AUDIO_SERVICE);
        java.util.Set<String> synths = new java.util.HashSet<>();
        android.hardware.usb.UsbManager um = (android.hardware.usb.UsbManager) ctx.getSystemService(Context.USB_SERVICE);
        if (um != null) for (android.hardware.usb.UsbDevice u : um.getDeviceList().values()) {
            if (u.getVendorId() == 0x1209 && u.getProductName() != null) synths.add(u.getProductName().trim());
        }
        AudioDeviceInfo best = null;
        int rank = 0;
        for (AudioDeviceInfo d : am.getDevices(AudioManager.GET_DEVICES_OUTPUTS)) {
            int t = d.getType(), r = 0;
            if (t == AudioDeviceInfo.TYPE_BLUETOOTH_A2DP || t == 26 /* BLE_HEADSET */ || t == 27 /* BLE_SPEAKER */) r = 3;
            else if (t == AudioDeviceInfo.TYPE_WIRED_HEADPHONES || t == AudioDeviceInfo.TYPE_WIRED_HEADSET) r = 2;
            else if (t == AudioDeviceInfo.TYPE_USB_HEADSET || t == AudioDeviceInfo.TYPE_USB_DEVICE) {
                String n = d.getProductName() == null ? "" : d.getProductName().toString().trim();
                if (synths.contains(n) || n.toUpperCase(java.util.Locale.US).contains("FM-1") || n.toUpperCase(java.util.Locale.US).contains("FELUCCA")) continue;
                r = 2;
            }
            if (r > rank) { rank = r; best = d; }
        }
        return best;
    }

    /** The output in use, as a key for its remembered correction: e.g. "bt:Pixel Buds Pro" or "speaker". */
    static String outputKey(Context ctx) {
        AudioDeviceInfo d = output(ctx);
        if (d == null) return "speaker";
        int t = d.getType();
        String kind = (t == AudioDeviceInfo.TYPE_BLUETOOTH_A2DP || t == 26 || t == 27) ? "bt"
                : (t == AudioDeviceInfo.TYPE_USB_HEADSET || t == AudioDeviceInfo.TYPE_USB_DEVICE) ? "usb" : "wired";
        return kind + ":" + d.getProductName();
    }

    /** Sends a player to the chosen headphones (or the speaker), whatever else is plugged in. */
    static void route(Context ctx, AudioTrack at) {
        AudioDeviceInfo d = output(ctx);
        if (d == null) {
            AudioManager am = (AudioManager) ctx.getSystemService(Context.AUDIO_SERVICE);
            for (AudioDeviceInfo x : am.getDevices(AudioManager.GET_DEVICES_OUTPUTS))
                if (x.getType() == AudioDeviceInfo.TYPE_BUILTIN_SPEAKER) { d = x; break; }
        }
        if (d != null) at.setPreferredDevice(d);
    }

    static String outputName(String key) {
        if (key.equals("speaker")) return "the phone's speaker";
        int c = key.indexOf(':');
        return c > 0 ? key.substring(c + 1) : key;
    }

    private static SharedPreferences prefs(Context ctx) { return ctx.getSharedPreferences("vocal", Context.MODE_PRIVATE); }

    /** The remembered correction for these headphones in nanoseconds, or null if they haven't been checked. */
    static Long correction(Context ctx, String key) {
        SharedPreferences p = prefs(ctx);
        return p.contains("c:" + key) ? p.getLong("c:" + key, 0) : null;
    }

    static void saveCorrection(Context ctx, String key, long ns) { prefs(ctx).edit().putLong("c:" + key, ns).apply(); }

    // ---- the session ----------------------------------------------------------------------------------

    /**
     * Plays `src` from frame `from` for at most `maxFrames` (or until stop()) and records the mic meanwhile.
     * Blocks. Afterwards `mic` holds the take and `micStartsAtPlayFrame` where it belongs, using `correctionNs`.
     */
    void run(Source src, long from, long maxFrames, long correctionNs, Listener l) {
        running = true;
        error = null;
        int block = 1024;
        AudioTrack at = null;
        AudioRecord ar = null;
        List<float[]> chunks = new ArrayList<>();
        long[] trackTs = null, recTs = null;      // {frame, nanoTime}, the latest good stamps
        try {
            int min = AudioTrack.getMinBufferSize(rate, AudioFormat.CHANNEL_OUT_STEREO, AudioFormat.ENCODING_PCM_FLOAT);
            at = new AudioTrack.Builder()
                    .setAudioAttributes(new AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_MEDIA)
                            .setContentType(AudioAttributes.CONTENT_TYPE_MUSIC).build())
                    .setAudioFormat(new AudioFormat.Builder().setSampleRate(rate).setEncoding(AudioFormat.ENCODING_PCM_FLOAT)
                            .setChannelMask(AudioFormat.CHANNEL_OUT_STEREO).build())
                    .setBufferSizeInBytes(Math.max(min, block * 2 * 4 * 4))
                    .setTransferMode(AudioTrack.MODE_STREAM).build();
            route(ctx, at);
            int rmin = AudioRecord.getMinBufferSize(rate, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT);
            ar = new AudioRecord.Builder()
                    .setAudioSource(MediaRecorder.AudioSource.MIC)
                    .setAudioFormat(new AudioFormat.Builder().setSampleRate(rate).setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                            .setChannelMask(AudioFormat.CHANNEL_IN_MONO).build())
                    .setBufferSizeInBytes(Math.max(rmin, rate))
                    .build();
            // the phone's own mic, not a headset's (Bluetooth mics are poor and switch the earbuds to call quality)
            AudioManager am = (AudioManager) ctx.getSystemService(Context.AUDIO_SERVICE);
            for (AudioDeviceInfo d : am.getDevices(AudioManager.GET_DEVICES_INPUTS))
                if (d.getType() == AudioDeviceInfo.TYPE_BUILTIN_MIC) { ar.setPreferredDevice(d); break; }

            final AudioRecord rec = ar;
            final short[] rbuf = new short[block];
            Thread reader = new Thread(() -> {
                while (running) {
                    int n = rec.read(rbuf, 0, rbuf.length);
                    if (n <= 0) continue;
                    float[] f = new float[n];
                    float pk = 0;
                    for (int i = 0; i < n; i++) { f[i] = rbuf[i] / 32768f; pk = Math.max(pk, Math.abs(f[i])); }
                    synchronized (chunks) { chunks.add(f); }
                    if (l != null) l.onLevel(pk);
                }
            }, "fm1-mic");

            ar.startRecording();
            reader.start();
            at.play();
            float[] out = new float[block * 2];
            AudioTimestamp ts = new AudioTimestamp();
            long frame = from, end = from + maxFrames;
            while (running && frame < end) {
                Arrays.fill(out, 0);
                src.mix(frame, out, block);
                for (int i = 0; i < out.length; i++) out[i] = Math.max(-1f, Math.min(1f, out[i]));
                at.write(out, 0, out.length, AudioTrack.WRITE_BLOCKING);
                frame += block;
                if (at.getTimestamp(ts)) trackTs = new long[]{ts.framePosition, ts.nanoTime};
                if (ar.getTimestamp(ts, AudioTimestamp.TIMEBASE_MONOTONIC) == AudioRecord.SUCCESS) recTs = new long[]{ts.framePosition, ts.nanoTime};
            }
            running = false;
            reader.join(500);
            if (trackTs == null || recTs == null) throw new IllegalStateException("This phone didn't report its audio timing");
            int total = 0;
            for (float[] c : chunks) total += c.length;
            mic = new float[total];
            int at0 = 0;
            for (float[] c : chunks) { System.arraycopy(c, 0, mic, at0, c.length); at0 += c.length; }
            // when did the mic's first sample happen, and what was the listener hearing then?
            double recNs0 = recTs[1] - recTs[0] * 1e9 / rate;
            double heardNs = recNs0 - correctionNs;
            double playFrame = trackTs[0] + (heardNs - trackTs[1]) * rate / 1e9;   // frames since play()
            micStartsAtPlayFrame = from + Math.round(playFrame);
        } catch (Exception e) {
            error = e.getMessage() == null ? e.toString() : e.getMessage();
        } finally {
            running = false;
            if (at != null) { try { at.stop(); } catch (Exception ignored) { } at.release(); }
            if (ar != null) { try { ar.stop(); } catch (Exception ignored) { } ar.release(); }
        }
    }

    // ---- the clap-along check -------------------------------------------------------------------------

    static final int CHECK_CLICKS = 12, CHECK_COUNTED = 8;   // the first 4 are to get into the groove
    static final double CHECK_BPM = 75;

    /** A short click every beat. */
    static Source clicks(int rate, double bpm, int count, long lead) {
        long beat = Math.round(rate * 60.0 / bpm);
        int len = rate / 50;
        return (frame, out, n) -> {
            for (int i = 0; i < n; i++) {
                long f = frame + i - lead;
                if (f < 0 || f >= beat * count) continue;
                long k = f % beat;
                if (k < len) {
                    float v = (float) (Math.sin(2 * Math.PI * 1500 * k / rate) * Math.exp(-k / (rate * 0.004)) * 0.8);
                    out[2 * i] += v;
                    out[2 * i + 1] += v;
                }
            }
        };
    }

    /**
     * After a check run (with correction 0): the median gap between each counted click and the clap nearest it,
     * in nanoseconds, or null if too few claps were heard.
     */
    Long measureCheck(long lead) {
        if (mic == null) return null;
        long beat = Math.round(rate * 60.0 / CHECK_BPM);
        // claps: sharp rises of a 1 ms energy envelope
        int hop = rate / 1000;
        int n = mic.length / hop;
        double[] env = new double[n];
        double peak = 0;
        for (int i = 0; i < n; i++) {
            double e = 0;
            for (int k = 0; k < hop; k++) { double v = mic[i * hop + k]; e += v * v; }
            env[i] = Math.sqrt(e / hop);
            peak = Math.max(peak, env[i]);
        }
        if (peak < 0.02) return null;
        List<Long> onsets = new ArrayList<>();   // in play frames
        int last = -1000;
        for (int i = 5; i < n; i++) {
            double before = 0;
            for (int k = 1; k <= 5; k++) before = Math.max(before, env[i - k]);
            if (env[i] > peak * 0.25 && env[i] > before * 3 && i - last > 150) {
                onsets.add(micStartsAtPlayFrame + (long) i * hop);
                last = i;
            }
        }
        List<Long> gaps = new ArrayList<>();
        for (int c = CHECK_CLICKS - CHECK_COUNTED; c < CHECK_CLICKS; c++) {
            long click = lead + c * beat;
            Long best = null;
            for (long o : onsets) if (Math.abs(o - click) < beat * 0.47 && (best == null || Math.abs(o - click) < Math.abs(best - click))) best = o;
            if (best != null) gaps.add(best - click);
        }
        if (gaps.size() < CHECK_COUNTED / 2) return null;
        java.util.Collections.sort(gaps);
        long med = gaps.get(gaps.size() / 2);
        return Math.round(med * 1e9 / rate);
    }
}
