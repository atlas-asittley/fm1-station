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
        void onDone(File wav, long frames, int rate);
    }

    private volatile boolean running;
    private Thread thread;

    boolean isRunning() { return running; }

    void start(final UsbManager um, final UsbDevice dev, final File out, final Listener l) {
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
            int pkts = 8;
            long h = UsbIso.open(conn.getFileDescriptor(), spec.ep, spec.maxPacket, pkts, 8);
            if (h >= -4095L && h <= 0L) throw new IOException("USB stream failed (errno " + (-h) + ")");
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
            if (zero != null) { try { conn.setInterface(zero); } catch (Exception ignored) {} }
            conn.releaseInterface(intf);
            UsbIso.reattach(conn.getFileDescriptor(), spec.iface);
            conn.close();
            writeHeader(wav, spec.channels, rate, spec.subframe, frames * spec.subframe * spec.channels);
            wav.close();
        }
        l.onDone(out, frames, rate);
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
