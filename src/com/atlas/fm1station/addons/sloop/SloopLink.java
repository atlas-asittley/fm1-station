package com.atlas.fm1station.addons.sloop;

import android.content.Context;
import android.media.midi.MidiDevice;
import android.media.midi.MidiDeviceInfo;
import android.media.midi.MidiInputPort;
import android.media.midi.MidiManager;
import android.media.midi.MidiOutputPort;
import android.media.midi.MidiReceiver;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;

/**
 * The SLOOP editor protocol (SysEx over USB-MIDI, web/EDITOR_PROTOCOL.md in isod89/sloop-fm1):
 * F0 7D 46 4C cmd args F7, one request at a time, every request gets one reply with the same cmd.
 * Blocking calls: use from a worker thread only.
 */
public final class SloopLink {
    static final int INFO = 1, GET = 2, SET = 3, DESC = 5, TRACK_MIX = 28, TRACK_PARAM = 31, DRUM_STEP = 33, SMP_BEGIN = 11, SMP_WRITE = 12, SMP_END = 13, SMP_ERASE = 14,
            BK_LIST = 34, BK_GET = 35, BK_PUT = 36;
    private static final int[] PUSH = {23, 24, 26, 32};

    private final MidiDevice device;
    private final MidiInputPort toDevice;
    private final MidiOutputPort fromDevice;
    private final LinkedBlockingQueue<byte[]> replies = new LinkedBlockingQueue<>();
    private final ByteArrayOutputStream partial = new ByteArrayOutputStream();
    private boolean inSysex;
    public final String name;

    private SloopLink(MidiDevice d, MidiInputPort in, MidiOutputPort out, String name) {
        device = d; toDevice = in; fromDevice = out; this.name = name;
        fromDevice.connect(new MidiReceiver() {
            @Override public void onSend(byte[] msg, int off, int count, long ts) { receive(msg, off, count); }
        });
    }

    /** Finds the FM-1's MIDI port ("Felucca" / "SLOOP" first, else any USB MIDI device) and opens it. */
    public static SloopLink open(Context ctx) throws IOException {
        MidiManager mm = (MidiManager) ctx.getSystemService(Context.MIDI_SERVICE);
        if (mm == null) throw new IOException("This phone has no MIDI support");
        MidiDeviceInfo pick = null;
        for (MidiDeviceInfo info : mm.getDevices()) {
            if (info.getInputPortCount() < 1 || info.getOutputPortCount() < 1) continue;
            String n = label(info).toLowerCase();
            boolean usb = info.getType() == MidiDeviceInfo.TYPE_USB;
            if (n.contains("felucca") || n.contains("sloop") || n.contains("fm-1") || n.contains("fm1")) { pick = info; break; }
            if (usb && pick == null) pick = info;
        }
        if (pick == null) throw new IOException("The FM-1 isn't showing up as a MIDI device. Is it plugged in?");
        final MidiDevice[] got = new MidiDevice[1];
        final CountDownLatch latch = new CountDownLatch(1);
        mm.openDevice(pick, d -> { got[0] = d; latch.countDown(); }, new Handler(Looper.getMainLooper()));
        try {
            if (!latch.await(5, TimeUnit.SECONDS)) throw new IOException("Opening the FM-1's MIDI timed out");
        } catch (InterruptedException e) { throw new IOException("interrupted"); }
        MidiDevice d = got[0];
        if (d == null) throw new IOException("Couldn't open the FM-1's MIDI port");
        MidiInputPort in = d.openInputPort(0);
        MidiOutputPort out = d.openOutputPort(0);
        if (in == null || out == null) { d.close(); throw new IOException("The FM-1's MIDI port is busy (close the Sloop editor?)"); }
        return new SloopLink(d, in, out, label(pick));
    }

    private static String label(MidiDeviceInfo info) {
        Bundle p = info.getProperties();
        String n = p.getString(MidiDeviceInfo.PROPERTY_NAME);
        if (n == null) n = p.getString(MidiDeviceInfo.PROPERTY_PRODUCT);
        return n == null ? "MIDI device" : n;
    }

    public void close() {
        try { fromDevice.close(); } catch (Exception ignored) {}
        try { toDevice.close(); } catch (Exception ignored) {}
        try { device.close(); } catch (Exception ignored) {}
    }

    // ---- receiving: SysEx may arrive in pieces --------------------------------------------

    private synchronized void receive(byte[] msg, int off, int count) {
        for (int i = off; i < off + count; i++) {
            int b = msg[i] & 0xFF;
            if (b == 0xF0) { partial.reset(); inSysex = true; partial.write(b); continue; }
            if (!inSysex) continue;
            if (b >= 0xF8) continue;                          // realtime bytes can interleave
            if (b == 0xF7) {
                partial.write(b);
                inSysex = false;
                byte[] f = partial.toByteArray();
                if (f.length >= 6 && f[1] == 0x7D && f[2] == 0x46 && f[3] == 0x4C && !isPush(f[4])) replies.offer(f);
                continue;
            }
            if (b >= 0x80) { inSysex = false; continue; }    // a status byte aborts the SysEx
            partial.write(b);
        }
    }

    private static boolean isPush(int cmd) {
        for (int p : PUSH) if (p == cmd) return true;
        return false;
    }

    // ---- requests ------------------------------------------------------------------------

    /** Sends cmd + args and returns the reply's args (after the cmd byte). */
    public int[] request(int cmd, int[] args, int timeoutMs, int retries) throws IOException {
        byte[] f = new byte[args.length + 6];
        f[0] = (byte) 0xF0; f[1] = 0x7D; f[2] = 0x46; f[3] = 0x4C; f[4] = (byte) cmd;
        for (int i = 0; i < args.length; i++) {
            if (args[i] < 0 || args[i] > 0x7F) throw new IllegalArgumentException("bad data byte " + args[i]);
            f[5 + i] = (byte) args[i];
        }
        f[f.length - 1] = (byte) 0xF7;
        for (int attempt = 0; attempt <= retries; attempt++) {
            replies.clear();
            toDevice.send(f, 0, f.length);
            long end = System.currentTimeMillis() + timeoutMs;
            for (;;) {
                long left = end - System.currentTimeMillis();
                if (left <= 0) break;
                byte[] r;
                try { r = replies.poll(left, TimeUnit.MILLISECONDS); } catch (InterruptedException e) { throw new IOException("interrupted"); }
                if (r == null) break;
                if ((r[4] & 0x7F) != cmd) continue;
                int[] a = new int[r.length - 6];
                for (int i = 0; i < a.length; i++) a[i] = r[5 + i] & 0xFF;
                if (matches(cmd, args, a)) return a;
            }
        }
        throw new IOException("The FM-1 didn't answer (command " + cmd + ")");
    }

    private static boolean matches(int cmd, int[] q, int[] a) {
        switch (cmd) {
            case SMP_BEGIN: case SMP_END: case SMP_ERASE:
                return a.length > 0 && a[0] == q[0];
            case SMP_WRITE:
                return a.length > 3 && a[0] == q[0] && a[1] == q[1] && a[2] == q[2] && a[3] == q[3];
            case BK_GET:
                if (a.length < 7) return false;
                for (int k = 0; k < 5; k++) if (a[2 + k] != q[1 + k]) return false;
                return a[0] == q[0];
            case BK_PUT:
                return a.length > 1 && a[0] == q[0] && a[1] == q[1];
            case TRACK_MIX: case DRUM_STEP:
                return a.length > 0 && a[0] == q[0];
            case TRACK_PARAM:
                return a.length > 1 && a[0] == q[0] && a[1] == q[1];
            default:
                return true;
        }
    }
}
