package com.atlas.fm1station;

import android.app.Activity;
import android.app.AlertDialog;
import android.app.PendingIntent;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.hardware.usb.UsbDevice;
import android.hardware.usb.UsbManager;
import android.os.Handler;
import android.os.Looper;

import com.atlas.fm1station.addons.Addon;
import com.atlas.fm1station.addons.Addons;

import java.io.File;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.ExecutorService;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Imports what's on the FM-1 into a song: keeps a copy of the whole FM-1 as "Import N" (so that version can be put
 * back later), then records each track on its own (TrackPasses) and saves one clip per track, named
 * "<track> · Import N · <bpm> BPM · <bars> bars", into the song's folder.
 */
final class FM1Import {
    interface Ui {
        void say(String s);
        void finished(boolean ok);
    }

    private void end(boolean ok) { active = false; out.finished(ok); }

    private static final String ACTION = "com.atlas.fm1station.IMPORT_USB_PERMISSION";
    private static final Pattern IMPORT = Pattern.compile("^Import (\\d+)");

    private final Activity act;
    private final String song;
    private final ExecutorService worker;
    private final Ui out;
    private final UsbManager usb;
    private final Handler ui = new Handler(Looper.getMainLooper());
    private final Recorder recorder = new Recorder();
    private final double songBpm;

    FM1Import(Activity act, String song, double songBpm, ExecutorService worker, Ui out) {
        this.act = act; this.song = song; this.songBpm = songBpm; this.worker = worker; this.out = out;
        usb = (UsbManager) act.getSystemService(Context.USB_SERVICE);
    }

    /** True while any import owns the FM-1 (the home screen then leaves it alone). */
    static volatile boolean active;

    boolean isRunning() { return recorder.isRunning(); }

    void stop() { recorder.stop(); }

    /** The number the next import gets: one more than the highest "Import N" kept for this song. */
    static int nextNumber(Context ctx, String song) {
        int max = 0;
        for (Store.Item it : Store.songFiles(ctx, song)) {
            Matcher m = IMPORT.matcher(it.name);
            if (m.find()) max = Math.max(max, Integer.parseInt(m.group(1)));
        }
        return max + 1;
    }

    void start() {
        active = true;
        UsbDevice dev = UsbAudio.find(usb);
        if (dev == null) { out.say("Plug the FM-1 in first."); end(false); return; }
        if (usb.hasPermission(dev)) { prepare(dev); return; }
        BroadcastReceiver r = new BroadcastReceiver() {
            @Override public void onReceive(Context c, Intent i) {
                act.unregisterReceiver(this);
                if (i.getBooleanExtra(UsbManager.EXTRA_PERMISSION_GRANTED, false)) prepare(dev);
                else { out.say("The phone didn't allow USB access. Tap Import again and choose Allow."); end(false); }
            }
        };
        act.registerReceiver(r, new IntentFilter(ACTION), Context.RECEIVER_NOT_EXPORTED);
        Intent i = new Intent(ACTION).setPackage(act.getPackageName());
        usb.requestPermission(dev, PendingIntent.getBroadcast(act, 1, i, PendingIntent.FLAG_MUTABLE | PendingIntent.FLAG_UPDATE_CURRENT));
    }

    /** Firmware, its settings, the tempo; asks before changing settings or importing at a different tempo. */
    private void prepare(UsbDevice dev) {
        out.say("Talking to the FM-1…");
        worker.execute(() -> {
            try {
                Addon a = Addons.detect(act);
                if (!a.canLoadTestBeat()) throw new IllegalStateException("Importing tracks isn't available for this firmware yet");
                List<Addon.Setting> issues = a.checkSettings(act);
                double bpm = a.tempo(act);
                ui.post(() -> {
                    if (!issues.isEmpty()) {
                        StringBuilder sb = new StringBuilder("The FM-1 needs a setting changed to import:");
                        boolean canFix = true;
                        for (Addon.Setting x : issues) { sb.append("\n• ").append(x.problem); if (!x.canFix) canFix = false; }
                        if (!canFix) { out.say(sb + "\nChange it on the FM-1, then import again."); end(false); return; }
                        new AlertDialog.Builder(act).setTitle("Change the FM-1's settings?").setMessage(sb)
                                .setPositiveButton("Fix it and import", (d, w) -> worker.execute(() -> {
                                    try { a.fixSettings(act, issues); ui.post(() -> tempoCheck(dev, a, bpm)); }
                                    catch (Exception e) { out.say("Couldn't change the settings: " + e.getMessage()); end(false); }
                                }))
                                .setNegativeButton("Cancel", (d, w) -> end(false))
                                .setCancelable(false).show();
                    } else tempoCheck(dev, a, bpm);
                });
            } catch (Exception e) {
                out.say("Couldn't import: " + e.getMessage());
                end(false);
            }
        });
    }

    private void tempoCheck(UsbDevice dev, Addon a, double bpm) {
        if (songBpm > 0 && bpm > 0 && Math.abs(bpm - songBpm) > 0.01) {
            new AlertDialog.Builder(act).setTitle("Different tempo")
                    .setMessage(String.format(Locale.US, "This song is at %s BPM but the FM-1 is at %s BPM. "
                            + "Parts at a different tempo won't line up with the rest. The app can set the FM-1 to %s first (the parts then play at the song's tempo).",
                            fmt(songBpm), fmt(bpm), fmt(songBpm)))
                    .setPositiveButton("Set FM-1 to " + fmt(songBpm) + " and import", (d, w) -> worker.execute(() -> {
                        boolean ok = a.setTempo(act, songBpm);
                        double now = a.tempo(act);
                        ui.post(() -> {
                            if (ok && Math.abs(now - songBpm) < 0.01) run(dev, a, now);
                            else { out.say("Couldn't change the FM-1's tempo: set it to " + fmt(songBpm) + " on the FM-1, then import."); end(false); }
                        });
                    }))
                    .setNeutralButton("Import anyway", (d, w) -> run(dev, a, bpm))
                    .setNegativeButton("Cancel", (d, w) -> end(false))
                    .setCancelable(false).show();
        } else run(dev, a, bpm);
    }

    private void run(UsbDevice dev, Addon a, double bpmIn) {
        final int n = nextNumber(act, song);
        out.say("Keeping a copy of the FM-1 as Import " + n + "…");
        worker.execute(() -> {
            try {
                if (a.canSaveSongs()) Store.saveSong(act, "Import " + n, a.saveSong(act, (d, t) -> { }).toString(), Store.tuneDir(Store.SONG_DIR, song));
                Addon.Track[] tracks = a.tracks(act);
                double bpm = bpmIn > 0 ? bpmIn : a.tempo(act);
                if (tracks == null || bpm <= 0) throw new IllegalStateException("The FM-1 didn't say its tracks and tempo");
                ui.post(() -> record(dev, a, tracks, bpm, n));
            } catch (Exception e) {
                out.say("Couldn't import: " + e.getMessage());
                end(false);
            }
        });
    }

    private void record(UsbDevice dev, Addon a, Addon.Track[] tracks, double bpm, int n) {
        File tmp = new File(act.getCacheDir(), "import.wav");
        final TrackPasses[] tp = new TrackPasses[1];
        Recorder.Listener l = new Recorder.Listener() {
            @Override public void onLevel(float peak) { }

            @Override public void onError(String message) { out.say("Stopped: " + message); end(false); }

            @Override public void onDone(File wav, long frames, int rate, Recorder.Timing t) {
                boolean ok = false;
                try {
                    if (recorder.scriptError != null && !"Stopped".equals(recorder.scriptError)) out.say("Problem: " + recorder.scriptError);
                    android.content.SharedPreferences p = act.getSharedPreferences("fm1", Context.MODE_PRIVATE);
                    long[] measured = {Long.MIN_VALUE};
                    List<TrackPasses.Result> res = tp[0].cut(wav, rate, frames, act.getCacheDir(), p.getLong("shift2", 0), measured);
                    if (measured[0] != Long.MIN_VALUE) p.edit().putLong("shift2", measured[0]).apply();
                    String dir = Store.tuneDir(Store.REC_DIR, song);
                    for (TrackPasses.Result r : res) {
                        String bars = r.bars == Math.rint(r.bars) ? String.valueOf((long) r.bars) : String.format(Locale.US, "%.2f", r.bars);
                        Store.saveRecording(act, String.format(Locale.US, "%s · Import %d · %d BPM · %s bar%s",
                                r.track.name, n, Math.round(bpm), bars, r.bars == 1 ? "" : "s"), r.clip, dir);
                        r.clip.delete();
                    }
                    ok = !res.isEmpty();
                    out.say(ok ? "Import " + n + ": " + res.size() + " track" + (res.size() == 1 ? "" : "s") + " added as new lanes."
                            : "No tracks came out (did the FM-1 play?).");
                } catch (Exception e) {
                    out.say("Couldn't cut the tracks: " + e.getMessage());
                }
                wav.delete();
                end(ok);
            }
        };
        tp[0] = new TrackPasses(a, tracks, bpm, 48000, out::say);
        recorder.start(usb, dev, tmp, l, tp[0]);
    }

    private static String fmt(double v) { return v == Math.rint(v) ? String.valueOf((long) v) : String.format(Locale.US, "%.2f", v); }
}
