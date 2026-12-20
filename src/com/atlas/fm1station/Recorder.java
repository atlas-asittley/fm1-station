package com.atlas.fm1station;

import android.hardware.usb.UsbDevice;
import android.hardware.usb.UsbDeviceConnection;
import android.hardware.usb.UsbInterface;
import android.hardware.usb.UsbManager;

import java.io.File;
import java.io.IOException;
import java.io.RandomAccessFile;

/**
 * Records the FM-1's USB audio straight off the cable (raw isochronous reads, bypassing Android's
 * audio path, which crackles on Pixels: isod89/sloop-fm1#99) into a WAV file. The capture loop
 * follows take-taker's Engine.rawRun (MIT).
 */
final class Recorder {
    interface Listener {
        void onLevel(float peak);           // 0..1, about 15 times a second
        void onError(String message);
        void onDone(File wav, long frames, int rate, Timing timing);
    }

    /** The FM-1's MIDI clock heard during the take, stamped in audio frames (24 ticks a beat). */
    static final class Timing {
        boolean midiFound;
        String midiError;
        final java.util.ArrayList<Long> ticks = new java.util.ArrayList<>();
        long start = -1, stop = -1;
        /** Every START (frame, index of the first tick after it) and STOP in the take: one per pass. */
        final java.util.ArrayList<long[]> starts = new java.util.ArrayList<>();
        final java.util.ArrayList<Long> stops = new java.util.ArrayList<>();
        /** Index in ticks of the first clock after START: beat 1 (MIDI: the sequencer starts on that tick). */
        int startTick = -1;

        /** Diagnostics: the phone's clock at each tick, and over the whole take. */
        final java.util.ArrayList<Long> tickNanos = new java.util.ArrayList<>();
        long wallStart, wallEnd, framesTotal;
        int rateAsked, channels, bytesPerSample;
        String rates = "";

        synchronized void tick(long f) { ticks.add(f); tickNanos.add(System.nanoTime()); }

        /** Beats a minute from the ticks, or 0. */
        synchronized double bpm(int rate) {
            if (ticks.size() < 48) return 0;
            double framesPerTick = (ticks.get(ticks.size() - 1) - ticks.get(0)) / (double) (ticks.size() - 1);
            return framesPerTick <= 0 ? 0 : 60.0 * rate / (framesPerTick * 24);
        }
    }

    // audio position for the MIDI thread: frames written, and when
    private volatile long framesNow, framesAtNanos;
    private int rateNow;

    private long frameNow() {
        long f = framesNow, t = framesAtNanos;
        return f + (System.nanoTime() - t) * rateNow / 1_000_000_000L;
    }

    private volatile boolean running;
    private Thread thread;

    boolean isRunning() { return running; }

    /** Runs on its own thread once the take is streaming; the take stops when it returns. */
    interface Script { void run(Recorder r) throws Exception; }

    private volatile Script script;
    volatile String scriptError;

    void start(final UsbManager um, final UsbDevice dev, final File out, final Listener l) { start(um, dev, out, l, null); }

    void start(final UsbManager um, final UsbDevice dev, final File out, final Listener l, Script sc) {
        script = sc;
        scriptError = null;
        midiConn = null;
        midiOut = null;
        running = true;
        thread = new Thread(() -> {
            try {
                run(um, dev, out, l);
            } catch (Exception e) {
                running = false;
                l.onError(e.getMessage() == null ? e.toString() : e.getMessage());
            }
        }, "fm1-record");
        thread.start();
    }

    void stop() {
        running = false;
    }

    private void run(UsbManager um, UsbDevice dev, File out, Listener l) throws IOException {
        UsbDeviceConnection conn = um.openDevice(dev);
        if (conn == null) throw new IOException("No USB permission for the FM-1");
        UsbAudio.Spec spec = UsbAudio.parse(conn.getRawDescriptors());
        if (spec == null) { conn.close(); throw new IOException("The FM-1 has no audio input this app understands"); }
        UsbInterface intf = null, zero = null;
        for (int i = 0; i < dev.getInterfaceCount(); i++) {
            UsbInterface f = dev.getInterface(i);
            if (f.getId() == spec.iface && f.getAlternateSetting() == spec.alt) intf = f;
            if (f.getId() == spec.iface && f.getAlternateSetting() == 0) zero = f;
        }
        if (intf == null) { conn.close(); throw new IOException("Audio interface missing"); }
        int rate = spec.rate();
        rateNow = rate;
        framesNow = 0;
        framesAtNanos = System.nanoTime();
        Timing timing = new Timing();
        current = timing;
        timing.rateAsked = rate;
        timing.channels = spec.channels;
        timing.bytesPerSample = spec.subframe;
        timing.rates = spec.rates.toString();
        Thread midi = null;
        long frames = 0;
        RandomAccessFile wav = new RandomAccessFile(out, "rw");
        wav.setLength(0);
        writeHeader(wav, spec.channels, rate, spec.subframe, 0);
        try {
            if (!conn.claimInterface(intf, true)) throw new IOException("Couldn't claim the FM-1's audio");
            if (!conn.setInterface(intf)) throw new IOException("Couldn't select the audio stream");
            if (spec.rates.size() > 1) {   // UAC1 SET_CUR sampling frequency on the endpoint
                byte[] data = {(byte) rate, (byte) (rate >> 8), (byte) (rate >> 16)};
                conn.controlTransfer(0x22, 0x01, 0x0100, spec.ep, data, 3, 500);
            }
            midi = startMidi(conn, dev, timing);
            timing.wallStart = System.nanoTime();
            int pkts = 8;
            long h = UsbIso.open(conn.getFileDescriptor(), spec.ep, spec.maxPacket, pkts, 8);
            if (h >= -4095L && h <= 0L) throw new IOException("USB stream failed (errno " + (-h) + ")");
            final Script sc = script;
            if (sc != null) {
                new Thread(() -> {
                    try { sc.run(this); }
                    catch (Exception e) { scriptError = e.getMessage() == null ? e.toString() : e.getMessage(); }
                    finally { running = false; }
                }, "fm1-script").start();
            }
            try {
                byte[] buf = new byte[spec.maxPacket * pkts];
                int frameBytes = spec.subframe * spec.channels;
                long lastLevel = 0;
                float peak = 0;
                while (running) {
                    int got = UsbIso.read(h, buf);
                    if (got < 0) { l.onError("The FM-1 was disconnected"); break; }
                    int f = got / frameBytes;
                    if (f == 0) continue;
                    int n = f * frameBytes;
                    wav.write(buf, 0, n);
                    frames += f;
                    framesNow = frames;
                    framesAtNanos = System.nanoTime();
                    // peak of the top two bytes of each sample (works for 16 and 24 bit)
                    for (int p = spec.subframe - 2; p < n; p += spec.subframe) {
                        int v = (buf[p] & 0xFF) | (buf[p + 1] << 8);
                        float a = Math.abs(v) / 32768f;
                        if (a > peak) peak = a;
                    }
                    long now = System.currentTimeMillis();
                    if (now - lastLevel > 66) { l.onLevel(peak); peak = 0; lastLevel = now; }
                }
            } finally {
                UsbIso.close(h);
            }
        } finally {
            running = false;
            midiConn = null;
            midiOut = null;
            timing.wallEnd = System.nanoTime();
            timing.framesTotal = frames;
            if (midi != null) { try { midi.join(500); } catch (InterruptedException ignored) {} }
            if (zero != null) { try { conn.setInterface(zero); } catch (Exception ignored) {} }
            conn.releaseInterface(intf);
            UsbIso.reattach(conn.getFileDescriptor(), spec.iface);
            conn.close();
            writeHeader(wav, spec.channels, rate, spec.subframe, frames * spec.subframe * spec.channels);
            wav.close();
        }
        l.onDone(out, frames, rate, timing);
    }

    /**
     * Reads the FM-1's USB-MIDI straight off its bulk endpoint while the audio streams (Android's MIDI service
     * can't share the device with the raw audio), keeping clock (F8), START (FA), CONTINUE (FB) and STOP (FC).
     */
    private Thread startMidi(UsbDeviceConnection conn, UsbDevice dev, Timing t) {
        UsbInterface mi = null;
        android.hardware.usb.UsbEndpoint in = null;
        for (int i = 0; i < dev.getInterfaceCount() && in == null; i++) {
            UsbInterface f = dev.getInterface(i);
            if (f.getInterfaceClass() != 1 || f.getInterfaceSubclass() != 3) continue;
            for (int e = 0; e < f.getEndpointCount(); e++) {
                android.hardware.usb.UsbEndpoint ep = f.getEndpoint(e);
                if (ep.getDirection() == android.hardware.usb.UsbConstants.USB_DIR_IN
                        && ep.getType() == android.hardware.usb.UsbConstants.USB_ENDPOINT_XFER_BULK) { mi = f; in = ep; break; }
            }
        }
        if (in == null) { t.midiError = "no MIDI port found"; return null; }
        if (!conn.claimInterface(mi, true)) { t.midiError = "couldn't claim the MIDI port"; return null; }
        for (int e = 0; e < mi.getEndpointCount(); e++) {
            android.hardware.usb.UsbEndpoint ep = mi.getEndpoint(e);
            if (ep.getDirection() == android.hardware.usb.UsbConstants.USB_DIR_OUT
                    && ep.getType() == android.hardware.usb.UsbConstants.USB_ENDPOINT_XFER_BULK) midiOut = ep;
        }
        midiConn = conn;
        t.midiFound = true;
        final UsbInterface fi = mi;
        final android.hardware.usb.UsbEndpoint ep = in;
        Thread th = new Thread(() -> {
            byte[] b = new byte[Math.max(64, ep.getMaxPacketSize())];
            try {
                while (running) {
                    int n = conn.bulkTransfer(ep, b, b.length, 100);
                    if (n <= 0) continue;
                    long now = frameNow();
                    for (int k = 0; k + 3 < n; k += 4) {
                        int cin = b[k] & 0x0F;
                        int st = b[k + 1] & 0xFF;
                        if (st == 0xF8) t.tick(now);
                        else if ((cin == 0xF || cin == 0x5) && (st == 0xFA || st == 0xFB)) {
                            synchronized (t) {
                                if (t.start < 0) { t.start = now; t.startTick = t.ticks.size(); }
                                t.starts.add(new long[]{now, t.ticks.size()});
                            }
                        }
                        else if ((cin == 0xF || cin == 0x5) && st == 0xFC) { synchronized (t) { if (t.stop < 0) t.stop = now; t.stops.add(now); } }
                        if (cin >= 0x4 && cin <= 0x7) sysexIn(b, k, cin);
                    }
                }
            } finally {
                conn.releaseInterface(fi);
                UsbIso.reattach(conn.getFileDescriptor(), fi.getId());
            }
        }, "fm1-midi");
        th.start();
        return th;
    }

    // ---- talking to the firmware while recording (raw USB-MIDI, SysEx) --------------------------

    private volatile UsbDeviceConnection midiConn;
    private volatile android.hardware.usb.UsbEndpoint midiOut;
    private final java.io.ByteArrayOutputStream sysexBuf = new java.io.ByteArrayOutputStream();
    private final java.util.concurrent.LinkedBlockingQueue<byte[]> sysexReplies = new java.util.concurrent.LinkedBlockingQueue<>();

    /** USB-MIDI packets with CIN 4..7 carry SysEx, 3 / 1 / 2 / 3 bytes each. */
    private void sysexIn(byte[] b, int k, int cin) {
        int n = cin == 0x4 ? 3 : cin == 0x5 ? 1 : cin == 0x6 ? 2 : 3;
        for (int i = 0; i < n; i++) {
            int x = b[k + 1 + i] & 0xFF;
            if (x == 0xF0) sysexBuf.reset();
            sysexBuf.write(x);
            if (x == 0xF7) { sysexReplies.offer(sysexBuf.toByteArray()); sysexBuf.reset(); }
        }
    }

    private volatile Timing current;

    /** The timing of the take in progress. */
    Timing timing() { return current; }

    /** True once the take is streaming and the FM-1's MIDI port is ours. */
    boolean canTalk() { return midiConn != null && midiOut != null; }

    /** Current position in the take, in frames. */
    long frames() { return frameNow(); }

    /**
     * Sends one SysEx frame (F0 … F7) and waits for a reply carrying the same command byte (index 4), as the
     * firmware's editor protocols answer every request. Returns the reply, or null.
     */
    byte[] sysex(byte[] frame, int timeoutMs) {
        UsbDeviceConnection c = midiConn;
        android.hardware.usb.UsbEndpoint out = midiOut;
        if (c == null || out == null) return null;
        java.io.ByteArrayOutputStream pk = new java.io.ByteArrayOutputStream();
        for (int i = 0; i < frame.length; i += 3) {
            int left = frame.length - i;
            int cin = left > 3 ? 0x4 : left == 1 ? 0x5 : left == 2 ? 0x6 : 0x7;
            pk.write(cin);
            for (int j = 0; j < 3; j++) pk.write(i + j < frame.length ? frame[i + j] : 0);
        }
        byte[] p = pk.toByteArray();
        for (int attempt = 0; attempt < 2; attempt++) {
            sysexReplies.clear();
            c.bulkTransfer(out, p, p.length, 200);
            long end = System.currentTimeMillis() + timeoutMs;
            for (;;) {
                long left = end - System.currentTimeMillis();
                if (left <= 0) break;
                byte[] r;
                try { r = sysexReplies.poll(left, java.util.concurrent.TimeUnit.MILLISECONDS); } catch (InterruptedException e) { return null; }
                if (r == null) break;
                if (r.length > 4 && frame.length > 4 && r[4] == frame[4]) return r;
            }
        }
        return null;
    }

    private static void writeHeader(RandomAccessFile f, int ch, int rate, int bytesPerSample, long dataLen) throws IOException {
        long pos = f.getFilePointer();
        f.seek(0);
        int blockAlign = ch * bytesPerSample;
        byte[] h = new byte[44];
        put4(h, 0, 0x46464952);                       // RIFF
        put4(h, 4, (int) Math.min(0xFFFFFFFFL, 36 + dataLen));
        put4(h, 8, 0x45564157);                       // WAVE
        put4(h, 12, 0x20746d66);                      // fmt
        put4(h, 16, 16);
        put2(h, 20, 1);                               // PCM
        put2(h, 22, ch);
        put4(h, 24, rate);
        put4(h, 28, rate * blockAlign);
        put2(h, 32, blockAlign);
        put2(h, 34, bytesPerSample * 8);
        put4(h, 36, 0x61746164);                      // data
        put4(h, 40, (int) Math.min(0xFFFFFFFFL, dataLen));
        f.write(h);
        if (pos > 44) f.seek(pos);
    }

    private static void put4(byte[] b, int o, int v) {
        b[o] = (byte) v; b[o + 1] = (byte) (v >> 8); b[o + 2] = (byte) (v >> 16); b[o + 3] = (byte) (v >> 24);
    }

    private static void put2(byte[] b, int o, int v) { b[o] = (byte) v; b[o + 1] = (byte) (v >> 8); }
}
