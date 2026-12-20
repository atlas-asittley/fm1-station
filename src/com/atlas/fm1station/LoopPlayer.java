package com.atlas.fm1station;

import android.content.Context;
import android.media.AudioAttributes;
import android.media.AudioFormat;
import android.media.AudioTrack;
import android.net.Uri;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;

/**
 * Plays a WAV round and round with no gap, sample for sample, so you can hear whether a clip was cut
 * exactly on the bar (a bad cut stumbles at the seam). Reads our own 16 / 24 / 32-bit PCM WAVs.
 */
final class LoopPlayer {
    private volatile boolean running;
    private Thread thread;

    boolean isRunning() { return running; }

    void start(Context ctx, Uri uri, Runnable onError) {
        stop();
        running = true;
        thread = new Thread(() -> {
            AudioTrack track = null;
            try {
                byte[] wav = readAll(ctx, uri);
                int ch = u16(wav, 22), rate = u32(wav, 24), bits = u16(wav, 34);
                int dataAt = 12, dataLen = 0;
                while (dataAt + 8 <= wav.length) {           // find the data chunk
                    int id = u32(wav, dataAt), sz = u32(wav, dataAt + 4);
                    if (id == 0x61746164) { dataAt += 8; dataLen = Math.min(sz, wav.length - dataAt); break; }
                    dataAt += 8 + sz + (sz & 1);
                }
                int bps = bits / 8, frames = dataLen / (bps * ch);
                if (frames <= 0 || ch < 1) throw new IOException("empty");
                // stereo out: first two channels (or mono doubled)
                float[] pcm = new float[frames * 2];
                for (int f = 0; f < frames; f++) {
                    for (int c = 0; c < 2; c++) {
                        int p = dataAt + (f * ch + Math.min(c, ch - 1)) * bps;
                        int v;
                        if (bps == 2) v = (wav[p] & 0xFF) << 16 | wav[p + 1] << 24;
                        else if (bps == 3) v = (wav[p] & 0xFF) << 8 | (wav[p + 1] & 0xFF) << 16 | wav[p + 2] << 24;
                        else v = (wav[p] & 0xFF) | (wav[p + 1] & 0xFF) << 8 | (wav[p + 2] & 0xFF) << 16 | wav[p + 3] << 24;
                        pcm[f * 2 + c] = v / 2147483648f;
                    }
                }
                int min = AudioTrack.getMinBufferSize(rate, AudioFormat.CHANNEL_OUT_STEREO, AudioFormat.ENCODING_PCM_FLOAT);
                track = new AudioTrack.Builder()
                        .setAudioAttributes(new AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_MEDIA)
                                .setContentType(AudioAttributes.CONTENT_TYPE_MUSIC).build())
                        .setAudioFormat(new AudioFormat.Builder().setSampleRate(rate)
                                .setEncoding(AudioFormat.ENCODING_PCM_FLOAT).setChannelMask(AudioFormat.CHANNEL_OUT_STEREO).build())
                        .setBufferSizeInBytes(Math.max(min, 8192) * 2)
                        .setTransferMode(AudioTrack.MODE_STREAM).build();
                track.play();
                int pos = 0, chunk = 2048;
                while (running) {
                    int n = Math.min(chunk, pcm.length - pos);
                    int w = track.write(pcm, pos, n, AudioTrack.WRITE_BLOCKING);
                    if (w < 0) break;
                    pos += w;
                    if (pos >= pcm.length) pos = 0;
                }
            } catch (Exception e) {
                if (running) onError.run();
            } finally {
                running = false;
                if (track != null) { try { track.stop(); } catch (Exception ignored) {} track.release(); }
            }
        }, "fm1-loop");
        thread.start();
    }

    void stop() {
        running = false;
        if (thread != null) { try { thread.join(300); } catch (InterruptedException ignored) {} }
        thread = null;
    }

    private static byte[] readAll(Context ctx, Uri uri) throws IOException {
        try (InputStream is = ctx.getContentResolver().openInputStream(uri)) {
            if (is == null) throw new IOException("can't open");
            ByteArrayOutputStream bo = new ByteArrayOutputStream();
            byte[] b = new byte[1 << 16];
            int n;
            while ((n = is.read(b)) > 0) bo.write(b, 0, n);
            return bo.toByteArray();
        }
    }

    private static int u16(byte[] b, int o) { return (b[o] & 0xFF) | (b[o + 1] & 0xFF) << 8; }

    private static int u32(byte[] b, int o) {
        return (b[o] & 0xFF) | (b[o + 1] & 0xFF) << 8 | (b[o + 2] & 0xFF) << 16 | (b[o + 3] & 0xFF) << 24;
    }
}
