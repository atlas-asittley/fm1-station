package com.atlas.fm1station;

import android.app.Activity;
import android.app.AlertDialog;
import android.app.PendingIntent;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.graphics.Color;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.hardware.usb.UsbDevice;
import android.hardware.usb.UsbManager;
import android.media.MediaPlayer;
import android.net.Uri;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.text.InputType;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.view.WindowManager;
import android.widget.Button;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.ProgressBar;
import android.widget.ScrollView;
import android.widget.TextView;

import com.atlas.fm1station.addons.Addon;
import com.atlas.fm1station.addons.Addons;

import org.json.JSONObject;

import java.io.File;
import java.text.SimpleDateFormat;
import java.util.Date;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

public class MainActivity extends Activity {
    private static final int BG = 0xFF111318, CARD = 0xFF1C1F26, ACCENT = 0xFFF2A541, RED = 0xFFE5484D,
            TEXT = 0xFFF1F1F1, DIM = 0xFF9AA0AA, BTN = 0xFF2B3040;
    private static final String ACTION_PERM = "com.atlas.fm1station.USB_PERMISSION";
    private static final int PICK_FILE = 7;

    private final Handler ui = new Handler(Looper.getMainLooper());
    private final ExecutorService worker = Executors.newSingleThreadExecutor();
    private UsbManager usb;
    private final Recorder recorder = new Recorder();
    private MediaPlayer player;
    private Uri playing;
    private boolean busy;
    private long recStart;
    private volatile double tempoHint;

    private TextView status, message, recTime;
    private LinearLayout updateBar, setupBar;
    private TextView setupText;
    private Button setupFix;
    private volatile Addon addon;
    private List<Addon.Setting> setupIssues;
    private boolean detecting;
    private int detectRetries;
    private final LoopPlayer looper = new LoopPlayer();
    private Uri looping;
    private TextView updateText;
    private BroadcastReceiver installReceiver;
    private Updater.Release pending;
    private Button saveBtn, openBtn, recBtn, testBtn;
    private ProgressBar progress;
    private View meterFill;
    private LinearLayout songList, recList, tuneList, homeList;
    private Button tracksBtn;
    private Runnable afterPermission;

    private final BroadcastReceiver permReceiver = new BroadcastReceiver() {
        @Override public void onReceive(Context c, Intent i) {
            UsbDevice d = i.getParcelableExtra(UsbManager.EXTRA_DEVICE);
            Runnable next = afterPermission;
            afterPermission = null;
            if (i.getBooleanExtra(UsbManager.EXTRA_PERMISSION_GRANTED, false) && d != null && next != null) next.run();
            else say("The phone didn't allow USB access, so I can't record. Tap Record again and choose Allow.");
        }
    };

    private final BroadcastReceiver detachReceiver = new BroadcastReceiver() {
        @Override public void onReceive(Context c, Intent i) { refreshStatus(); }
    };

    @Override protected void onCreate(Bundle b) {
        super.onCreate(b);
        usb = (UsbManager) getSystemService(USB_SERVICE);
        getWindow().setStatusBarColor(BG);
        getWindow().setNavigationBarColor(BG);
        buildUi();
        registerReceiver(permReceiver, new IntentFilter(ACTION_PERM), Context.RECEIVER_NOT_EXPORTED);
        IntentFilter f = new IntentFilter(UsbManager.ACTION_USB_DEVICE_DETACHED);
        f.addAction(UsbManager.ACTION_USB_DEVICE_ATTACHED);
        registerReceiver(detachReceiver, f, Context.RECEIVER_EXPORTED);
        installReceiver = Updater.register(this, this::say);
    }

    @Override protected void onResume() {
        super.onResume();
        refreshStatus();
        refreshLists();
        checkForUpdate();
    }

    @Override protected void onNewIntent(Intent intent) {
        super.onNewIntent(intent);
        refreshStatus();
    }

    @Override protected void onDestroy() {
        recorder.stop();
        stopPlayer();
        unregisterReceiver(permReceiver);
        unregisterReceiver(detachReceiver);
        unregisterReceiver(installReceiver);
        worker.shutdown();
        super.onDestroy();
    }

    // ---- layout --------------------------------------------------------------------------

    private void buildUi() {
        ScrollView scroll = new ScrollView(this);
        scroll.setBackgroundColor(BG);
        scroll.setFillViewport(true);
        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setPadding(dp(16), dp(28), dp(16), dp(32));
        scroll.addView(root);

        TextView title = text("FM-1 Station", 28, TEXT);
        title.setTypeface(Typeface.DEFAULT_BOLD);
        root.addView(title);
        status = text("", 15, DIM);
        status.setPadding(0, dp(4), 0, dp(12));
        root.addView(status);

        updateBar = new LinearLayout(this);
        updateBar.setOrientation(LinearLayout.VERTICAL);
        updateBar.setBackground(round(0xFF1F3A2C, 14));
        updateBar.setPadding(dp(14), dp(12), dp(14), dp(14));
        updateText = text("", 15, TEXT);
        updateBar.addView(updateText);
        Button upd = button("Install update", 0xFF3DD68C, Color.BLACK);
        upd.setOnClickListener(v -> installUpdate());
        updateBar.addView(upd, spaced(full()));
        updateBar.setVisibility(View.GONE);
        LinearLayout.LayoutParams ul = full();
        ul.bottomMargin = dp(12);
        root.addView(updateBar, ul);

        setupBar = new LinearLayout(this);
        setupBar.setOrientation(LinearLayout.VERTICAL);
        setupBar.setBackground(round(0xFF3A2E1A, 14));
        setupBar.setPadding(dp(14), dp(12), dp(14), dp(14));
        setupText = text("", 15, TEXT);
        setupBar.addView(setupText);
        setupFix = button("Fix it for me", ACCENT, Color.BLACK);
        setupFix.setOnClickListener(v -> fixSetup());
        setupBar.addView(setupFix, spaced(full()));
        setupBar.setVisibility(View.GONE);
        LinearLayout.LayoutParams sl = full();
        sl.bottomMargin = dp(12);
        root.addView(setupBar, sl);

        message = text("", 16, ACCENT);
        message.setPadding(0, 0, 0, dp(8));
        message.setVisibility(View.GONE);
        root.addView(message);

        // songs: the way in
        LinearLayout home = card(root, "Songs", "Each song: FM-1 parts on lanes, plus your vocals.");
        Button newSong = button("+ New song", ACCENT, Color.BLACK);
        newSong.setTextSize(18);
        newSong.setOnClickListener(v -> askNewSong());
        home.addView(newSong, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(60)));
        homeList = new LinearLayout(this);
        homeList.setOrientation(LinearLayout.VERTICAL);
        home.addView(homeList, spaced(full()));

        // more: whole-FM-1 backups and test tools, folded away
        Button moreBtn = button("More ▸", BTN, DIM);
        moreBtn.setTextSize(15);
        LinearLayout.LayoutParams ml = full();
        ml.topMargin = dp(16);
        root.addView(moreBtn, ml);
        LinearLayout more = new LinearLayout(this);
        more.setOrientation(LinearLayout.VERTICAL);
        more.setVisibility(View.GONE);
        root.addView(more, full());
        moreBtn.setOnClickListener(v -> {
            boolean open = more.getVisibility() != View.VISIBLE;
            more.setVisibility(open ? View.VISIBLE : View.GONE);
            moreBtn.setText(open ? "More ▾" : "More ▸");
        });
        LinearLayout songs = card(more, "FM-1 backups", "Your whole FM-1 (song, sections, sounds, samples, settings) saved as one file you can put back later. Needs Sloop.");
        saveBtn = button("Save song from FM-1", ACCENT, Color.BLACK);
        saveBtn.setOnClickListener(v -> askSongName());
        songs.addView(saveBtn, full());
        openBtn = button("Put a song file on the FM-1…", BTN, TEXT);
        openBtn.setOnClickListener(v -> pickFile());
        songs.addView(openBtn, spaced(full()));
        progress = new ProgressBar(this, null, android.R.attr.progressBarStyleHorizontal);
        progress.setMax(1000);
        progress.setVisibility(View.GONE);
        songs.addView(progress, spaced(full()));
        songList = new LinearLayout(this);
        songList.setOrientation(LinearLayout.VERTICAL);
        songs.addView(songList, spaced(full()));

        // the old Tunes and Record sections are gone from the screen (importing happens inside a song now);
        // their views are kept off-screen while the code that uses them is retired
        LinearLayout hidden = new LinearLayout(this);
        hidden.setOrientation(LinearLayout.VERTICAL);
        LinearLayout tunes = card(hidden, "Tunes", "Each FM-1 track recorded on its own, cut to its loop, ready for the lanes. A tune keeps collecting clips: record fills later into the same tune.");
        tracksBtn = button("Record separate tracks", ACCENT, Color.BLACK);
        tracksBtn.setOnClickListener(v -> askTune());
        tunes.addView(tracksBtn, full());
        tuneList = new LinearLayout(this);
        tuneList.setOrientation(LinearLayout.VERTICAL);
        tunes.addView(tuneList, spaced(full()));

        // recording
        LinearLayout rec = card(hidden, "Record", "Records the FM-1's sound straight off the cable, clean. Saved in Music, FM1 Station.");
        recBtn = button("● Record", RED, Color.WHITE);
        recBtn.setTextSize(22);
        recBtn.setOnClickListener(v -> toggleRecord());
        rec.addView(recBtn, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(72)));
        recTime = text("", 18, TEXT);
        recTime.setGravity(Gravity.CENTER);
        recTime.setPadding(0, dp(8), 0, dp(4));
        rec.addView(recTime);
        LinearLayout meter = new LinearLayout(this);
        meter.setBackground(round(0xFF0B0C10, 6));
        meterFill = new View(this);
        meterFill.setBackground(round(0xFF3DD68C, 6));
        meter.addView(meterFill, new LinearLayout.LayoutParams(0, dp(14)));
        rec.addView(meter, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(14)));
        testBtn = button("Load a test beat onto the FM-1", BTN, TEXT);
        testBtn.setTextSize(15);
        testBtn.setOnClickListener(v -> confirmTestBeat());
        LinearLayout tools = card(more, "Test tools", "A plain beat to check recordings with.");
        tools.addView(testBtn, full());
        recList = new LinearLayout(this);
        recList.setOrientation(LinearLayout.VERTICAL);
        rec.addView(recList, spaced(full()));

        setContentView(scroll);
    }

    private LinearLayout card(LinearLayout root, String heading, String blurb) {
        LinearLayout c = new LinearLayout(this);
        c.setOrientation(LinearLayout.VERTICAL);
        c.setBackground(round(CARD, 16));
        c.setPadding(dp(16), dp(14), dp(16), dp(16));
        TextView h = text(heading, 21, TEXT);
        h.setTypeface(Typeface.DEFAULT_BOLD);
        c.addView(h);
        TextView bl = text(blurb, 14, DIM);
        bl.setPadding(0, dp(2), 0, dp(12));
        c.addView(bl);
        LinearLayout.LayoutParams lp = full();
        lp.bottomMargin = dp(16);
        root.addView(c, lp);
        return c;
    }

    private TextView text(String s, int sp, int color) {
        TextView t = new TextView(this);
        t.setText(s);
        t.setTextSize(sp);
        t.setTextColor(color);
        return t;
    }

    private Button button(String s, int bg, int fg) {
        Button b = new Button(this);
        b.setText(s);
        b.setAllCaps(false);
        b.setTextSize(17);
        b.setTextColor(fg);
        b.setBackground(round(bg, 12));
        b.setMinHeight(dp(56));
        return b;
    }

    private Button small(String s) {
        Button b = button(s, BTN, TEXT);
        b.setTextSize(14);
        b.setMinHeight(dp(40));
        b.setMinimumHeight(dp(40));
        b.setPadding(dp(12), 0, dp(12), 0);
        return b;
    }

    private GradientDrawable round(int color, int radiusDp) {
        GradientDrawable g = new GradientDrawable();
        g.setColor(color);
        g.setCornerRadius(dp(radiusDp));
        return g;
    }

    private LinearLayout.LayoutParams full() {
        return new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
    }

    private LinearLayout.LayoutParams spaced(LinearLayout.LayoutParams lp) {
        lp.topMargin = dp(10);
        return lp;
    }

    private int dp(int v) { return Math.round(v * getResources().getDisplayMetrics().density); }

    // ---- status & lists ------------------------------------------------------------------

    private void refreshStatus() {
        UsbDevice d = UsbAudio.find(usb);
        if (d == null) {
            addon = null;
            detectRetries = 0;
            setupBar.setVisibility(View.GONE);
            status.setText("FM-1 not plugged in");
        } else {
            Addon a = addon;
            status.setText("FM-1 connected" + (a != null ? " · " + a.name() : ""));
            if (a == null) detectFirmware();
        }
        status.append("  ·  app v" + versionName());
        updateSongButtons();
    }

    private void updateSongButtons() {
        Addon a = addon;
        boolean ok = a == null || a.canSaveSongs();
        saveBtn.setText(ok ? "Save song from FM-1" : "Saving songs isn't available for this firmware yet");
        saveBtn.setEnabled(ok && !busy);
        openBtn.setEnabled(ok && !busy);
        testBtn.setVisibility(a != null && a.canLoadTestBeat() ? View.VISIBLE : View.GONE);
        tracksBtn.setEnabled(!busy && !recorder.isRunning());
        tracksBtn.setText(a == null || a.canLoadTestBeat() ? "Record separate tracks" : "Separate tracks: not available for this firmware yet");
        testBtn.setEnabled(!busy);
    }

    /** Which firmware, then the settings the app needs. Not while recording (the app owns the USB then). */
    private void detectFirmware() {
        if (detecting || busy || recorder.isRunning() || FM1Import.active) return;
        detecting = true;
        worker.execute(() -> {
            Addon a = Addons.detect(this);
            List<Addon.Setting> issues = java.util.Collections.emptyList();
            try { issues = a.checkSettings(this); } catch (Exception ignored) {}
            final List<Addon.Setting> found = issues;
            ui.post(() -> {
                detecting = false;
                if (UsbAudio.find(usb) == null) return;
                addon = a;
                showSetup(found);
                refreshStatus();
                // the MIDI port can show up a moment after the USB device: look again before settling on "unknown"
                if (a instanceof com.atlas.fm1station.addons.Generic && detectRetries++ < 2)
                    ui.postDelayed(() -> { if (addon instanceof com.atlas.fm1station.addons.Generic) { addon = null; refreshStatus(); } }, 2500);
            });
        });
    }

    private void showSetup(List<Addon.Setting> issues) {
        setupIssues = issues;
        if (issues == null || issues.isEmpty()) { setupBar.setVisibility(View.GONE); return; }
        StringBuilder sb = new StringBuilder("The FM-1 needs a setting changed:");
        boolean canFix = true;
        for (Addon.Setting x : issues) {
            sb.append("\n• ").append(x.problem);
            if (!x.canFix) { canFix = false; sb.append("\n  On the FM-1: ").append(x.byHand); }
        }
        setupText.setText(sb.toString());
        setupFix.setVisibility(canFix ? View.VISIBLE : View.GONE);
        setupBar.setVisibility(View.VISIBLE);
    }

    private void fixSetup() {
        final Addon a = addon;
        final List<Addon.Setting> issues = setupIssues;
        if (a == null || issues == null || busy || recorder.isRunning()) return;
        setupFix.setEnabled(false);
        worker.execute(() -> {
            List<Addon.Setting> left;
            try {
                a.fixSettings(this, issues);
                left = a.checkSettings(this);
                say(left.isEmpty() ? "Fixed: the FM-1 is set up." : "Some settings didn't change; do them on the FM-1 as shown.");
            } catch (Exception e) {
                left = issues;
                say("Couldn't change the settings: " + msg(e));
            }
            final List<Addon.Setting> l2 = left;
            ui.post(() -> { setupFix.setEnabled(true); showSetup(l2); });
        });
    }

    private void refreshLists() {
        fillHome();
        fillList(songList, Store.songs(this), true);
        fillList(recList, Store.recordings(this), false);
        fillTunes();
    }

    // ---- songs ---------------------------------------------------------------------------

    private static final class SongRow { String name; long modified; int clips; }

    /** Songs = folders of clips, plus songs made here that have no clips yet; newest first. */
    private List<SongRow> listSongs() {
        java.util.Map<String, SongRow> m = new java.util.HashMap<>();
        for (Store.Item it : Store.tuneClips(this)) {
            String n = it.dir.substring(Store.REC_DIR.length()).replaceAll("/$", "");
            SongRow r = m.get(n);
            if (r == null) { r = new SongRow(); r.name = n; m.put(n, r); }
            r.clips++;
            r.modified = Math.max(r.modified, it.modified * 1000);
        }
        File[] fs = new File(getFilesDir(), "arrangements").listFiles();
        if (fs != null) for (File f : fs) {
            try {
                String n = new JSONObject(new String(java.nio.file.Files.readAllBytes(f.toPath()), java.nio.charset.StandardCharsets.UTF_8)).optString("tune", "");
                if (n.isEmpty()) continue;
                SongRow r = m.get(n);
                if (r == null) { r = new SongRow(); r.name = n; m.put(n, r); }
                r.modified = Math.max(r.modified, f.lastModified());
            } catch (Exception ignored) { }
        }
        List<SongRow> out = new java.util.ArrayList<>(m.values());
        java.util.Collections.sort(out, (a, b) -> Long.compare(b.modified, a.modified));
        return out;
    }

    private void fillHome() {
        homeList.removeAllViews();
        List<SongRow> rows = listSongs();
        if (rows.isEmpty()) { homeList.addView(text("No songs yet. Tap New song.", 14, DIM)); return; }
        SimpleDateFormat df = new SimpleDateFormat("EEE d MMM yyyy, h:mm a", Locale.US);
        for (SongRow r : rows) {
            LinearLayout row = new LinearLayout(this);
            row.setGravity(Gravity.CENTER_VERTICAL);
            row.setPadding(dp(12), dp(10), dp(8), dp(10));
            row.setBackground(round(BTN, 12));
            LinearLayout words = new LinearLayout(this);
            words.setOrientation(LinearLayout.VERTICAL);
            TextView n = text(r.name, 17, TEXT);
            n.setTypeface(Typeface.DEFAULT_BOLD);
            words.addView(n);
            words.addView(text(df.format(new Date(r.modified)) + (r.clips > 0 ? "  ·  " + r.clips + " clip" + (r.clips == 1 ? "" : "s") : "  ·  empty"), 13, DIM));
            row.addView(words, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1));
            Button del = small("Delete");
            del.setOnClickListener(v -> confirmDeleteSong(r.name));
            row.addView(del, new LinearLayout.LayoutParams(dp(84), dp(40)));
            row.setOnClickListener(v -> openSong(r.name));
            row.setOnLongClickListener(v -> { askRenameSong(r.name); return true; });
            LinearLayout.LayoutParams lp = full();
            lp.topMargin = dp(8);
            homeList.addView(row, lp);
        }
    }

    private void openSong(String name) {
        stopPlayer();
        startActivity(new Intent(this, ArrangeActivity.class).putExtra(ArrangeActivity.EXTRA_TUNE, name));
    }

    private void askNewSong() {
        EditText in = new EditText(this);
        in.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_FLAG_CAP_SENTENCES);
        in.setText("Song " + new SimpleDateFormat("MMM d yyyy h.mm a", Locale.US).format(new Date()));
        in.selectAll();
        new AlertDialog.Builder(this)
                .setTitle("Name the new song")
                .setView(in)
                .setPositiveButton("Create", (d, w) -> {
                    String name = cleanName(in.getText().toString());
                    for (SongRow r : listSongs()) if (r.name.equalsIgnoreCase(name)) { say("There's already a song called \"" + name + "\"."); return; }
                    try {
                        JSONObject o = new JSONObject();
                        o.put("tune", name);
                        o.put("items", new org.json.JSONArray());
                        try (java.io.FileOutputStream out = new java.io.FileOutputStream(ArrangeActivity.arrangementFile(this, name))) {
                            out.write(o.toString().getBytes(java.nio.charset.StandardCharsets.UTF_8));
                        }
                    } catch (Exception e) {
                        say("Couldn't create it: " + msg(e));
                        return;
                    }
                    openSong(name);
                })
                .setNegativeButton("Cancel", null)
                .show();
    }

    private void askRenameSong(String old) {
        EditText in = new EditText(this);
        in.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_FLAG_CAP_SENTENCES);
        in.setText(old);
        in.setSelectAllOnFocus(true);
        AlertDialog dlg = new AlertDialog.Builder(this)
                .setTitle("Rename song")
                .setView(in)
                .setPositiveButton("Rename", (d, w) -> renameSong(old, cleanName(in.getText().toString())))
                .setNegativeButton("Cancel", null)
                .create();
        dlg.getWindow().setSoftInputMode(android.view.WindowManager.LayoutParams.SOFT_INPUT_STATE_ALWAYS_VISIBLE);
        dlg.show();
        in.requestFocus();
        in.selectAll();
    }

    private void renameSong(String old, String name) {
        if (name.isEmpty() || name.equals(old)) return;
        for (SongRow r : listSongs()) if (!r.name.equals(old) && r.name.equalsIgnoreCase(name)) { say("There's already a song called \"" + name + "\"."); return; }
        int failed = 0;
        for (Store.Item it : Store.songClips(this, old)) if (!Store.move(this, it.uri, Store.tuneDir(Store.REC_DIR, name))) failed++;
        for (Store.Item it : Store.songFiles(this, old)) if (!Store.move(this, it.uri, Store.tuneDir(Store.SONG_DIR, name))) failed++;
        File from = ArrangeActivity.arrangementFile(this, old);
        if (from.exists()) {
            try {
                JSONObject o = new JSONObject(new String(java.nio.file.Files.readAllBytes(from.toPath()), java.nio.charset.StandardCharsets.UTF_8));
                o.put("tune", name);
                try (java.io.FileOutputStream out = new java.io.FileOutputStream(ArrangeActivity.arrangementFile(this, name))) {
                    out.write(o.toString().getBytes(java.nio.charset.StandardCharsets.UTF_8));
                }
                if (!from.getAbsolutePath().equals(ArrangeActivity.arrangementFile(this, name).getAbsolutePath())) from.delete();
            } catch (Exception e) {
                failed++;
            }
        }
        say(failed == 0 ? "Renamed to \"" + name + "\"." : "Renamed, but " + failed + " file" + (failed == 1 ? "" : "s") + " couldn't be moved.");
        refreshLists();
    }

    private void confirmDeleteSong(String name) {
        new AlertDialog.Builder(this)
                .setTitle("Delete \"" + name + "\"?")
                .setMessage("Its clips, vocals, arrangement and kept FM-1 copies all go. This can't be undone.")
                .setPositiveButton("Delete", (d, w) -> {
                    for (Store.Item it : Store.songClips(this, name)) Store.delete(this, it.uri);
                    for (Store.Item it : Store.songFiles(this, name)) Store.delete(this, it.uri);
                    ArrangeActivity.arrangementFile(this, name).delete();
                    refreshLists();
                })
                .setNegativeButton("Cancel", null)
                .show();
    }

    private static int trackOrder(String n) {
        if (n.startsWith("Drums")) return 0;
        for (int t = 1; t <= 3; t++) if (n.startsWith("Track " + t)) return t;
        return 9;
    }

    /** Clips grouped by tune, newest tune first. */
    private void fillTunes() {
        tuneList.removeAllViews();
        List<Store.Item> clips = Store.tuneClips(this);
        if (clips.isEmpty()) { tuneList.addView(text("No tunes yet.", 14, DIM)); return; }
        java.util.LinkedHashMap<String, java.util.List<Store.Item>> byTune = new java.util.LinkedHashMap<>();
        for (Store.Item it : clips) {
            String t = it.dir.substring(Store.REC_DIR.length()).replaceAll("/$", "");
            if (!byTune.containsKey(t)) byTune.put(t, new java.util.ArrayList<>());
            byTune.get(t).add(it);
        }
        for (java.util.Map.Entry<String, java.util.List<Store.Item>> e : byTune.entrySet()) {
            TextView h = text(e.getKey(), 18, ACCENT);
            h.setTypeface(Typeface.DEFAULT_BOLD);
            h.setPadding(0, dp(10), 0, 0);
            tuneList.addView(h);
            final String tuneName = e.getKey();
            Button arr = button("Arrange on lanes", ACCENT, Color.BLACK);
            arr.setOnClickListener(v -> {
                stopPlayer();
                startActivity(new Intent(this, ArrangeActivity.class).putExtra(ArrangeActivity.EXTRA_TUNE, tuneName));
            });
            tuneList.addView(arr, spaced(full()));
            LinearLayout box = new LinearLayout(this);
            box.setOrientation(LinearLayout.VERTICAL);
            java.util.List<Store.Item> g = e.getValue();
            java.util.Collections.sort(g, (x, y) -> trackOrder(x.name) != trackOrder(y.name) ? trackOrder(x.name) - trackOrder(y.name) : x.name.compareTo(y.name));
            fillList(box, g, false);
            tuneList.addView(box);
        }
    }

    private void fillList(LinearLayout list, List<Store.Item> items, boolean songs) {
        list.removeAllViews();
        if (items.isEmpty()) {
            list.addView(text(songs ? "No saved songs yet." : "No recordings yet.", 14, DIM));
            return;
        }
        SimpleDateFormat df = new SimpleDateFormat("EEE d MMM yyyy, h:mm a", Locale.US);
        for (Store.Item it : items) {
            LinearLayout row = new LinearLayout(this);
            row.setOrientation(LinearLayout.VERTICAL);
            row.setPadding(0, dp(10), 0, dp(10));
            TextView name = text(it.name.replaceAll("\\.(json|wav)$", ""), 16, TEXT);
            row.addView(name);
            String sub = df.format(new Date(it.modified * 1000));
            if (!songs) sub += "  ·  " + secondsOf(it.size);
            row.addView(text(sub, 13, DIM));
            LinearLayout btns = new LinearLayout(this);
            btns.setPadding(0, dp(6), 0, 0);
            if (songs) {
                Button r = small("Put on FM-1");
                r.setOnClickListener(v -> confirmRestore(it.uri, name.getText().toString()));
                btns.addView(r, rowBtn());
            } else {
                Button p = small(it.uri.equals(playing) ? "■ Stop" : "▶ Play");
                p.setOnClickListener(v -> togglePlay(it.uri));
                btns.addView(p, rowBtn());
                Button lp = small(it.uri.equals(looping) ? "■ Stop" : "↻ Loop");
                lp.setOnClickListener(v -> toggleLoop(it.uri));
                btns.addView(lp, rowBtn());
            }
            Button s = small("Share");
            s.setOnClickListener(v -> share(it.uri, songs ? "application/json" : "audio/wav"));
            btns.addView(s, rowBtn());
            Button del = small("Delete");
            del.setOnClickListener(v -> confirmDelete(it.uri, name.getText().toString()));
            btns.addView(del, rowBtn());
            row.addView(btns);
            list.addView(row);
        }
    }

    /** Rough length of a WAV from its size (the FM-1 sends 16-bit stereo at 44.1 / 48 kHz). */
    private static String secondsOf(long bytes) {
        long s = Math.max(0, (bytes - 44) / (4 * 46000));
        return s < 60 ? "about " + s + " s" : "about " + (s / 60) + " min " + (s % 60) + " s";
    }

    private LinearLayout.LayoutParams rowBtn() {
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(0, dp(42), 1f);
        lp.rightMargin = dp(8);
        return lp;
    }

    private void say(String s) {
        ui.post(() -> {
            message.setText(s);
            message.setVisibility(s == null || s.isEmpty() ? View.GONE : View.VISIBLE);
        });
    }

    private void setBusy(boolean b) {
        busy = b;
        ui.post(() -> {
            updateSongButtons();
            saveBtn.setAlpha(b ? 0.5f : 1f);
            openBtn.setAlpha(b ? 0.5f : 1f);
            progress.setVisibility(b ? View.VISIBLE : View.GONE);
            progress.setProgress(0);
            if (b) getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
            else if (!recorder.isRunning()) getWindow().clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        });
    }

    private void showProgress(long done, long total) {
        ui.post(() -> progress.setProgress((int) (1000 * done / Math.max(1, total))));
    }

    // ---- songs ---------------------------------------------------------------------------

    private void askSongName() {
        if (busy || recorder.isRunning()) return;
        EditText in = new EditText(this);
        in.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_FLAG_CAP_SENTENCES);
        in.setText("Song " + new SimpleDateFormat("MMM d yyyy h.mm a", Locale.US).format(new Date()));
        in.selectAll();
        new AlertDialog.Builder(this)
                .setTitle("Name this song")
                .setView(in)
                .setPositiveButton("Save", (d, w) -> saveSong(cleanName(in.getText().toString())))
                .setNegativeButton("Cancel", null)
                .show();
    }

    private static String cleanName(String s) {
        s = s.replaceAll("[\\\\/:*?\"<>|]", "-").trim();
        return s.isEmpty() ? "Song" : s;
    }

    private void saveSong(String name) {
        setBusy(true);
        say("Saving from the FM-1… keep it plugged in.");
        worker.execute(() -> {
            try {
                Addon a = addon != null ? addon : Addons.detect(this);
                JSONObject file = a.saveSong(this, this::showProgress);
                Store.saveSong(this, name, file.toString());
                say("Saved \"" + name + "\".");
            } catch (Exception e) {
                say("Couldn't save: " + msg(e));
            } finally {
                setBusy(false);
                ui.post(this::refreshLists);
            }
        });
    }

    private void pickFile() {
        if (busy || recorder.isRunning()) return;
        Intent i = new Intent(Intent.ACTION_OPEN_DOCUMENT);
        i.addCategory(Intent.CATEGORY_OPENABLE);
        i.setType("*/*");
        startActivityForResult(i, PICK_FILE);
    }

    @Override protected void onActivityResult(int req, int res, Intent data) {
        super.onActivityResult(req, res, data);
        if (req == PICK_FILE && res == RESULT_OK && data != null && data.getData() != null) {
            Uri u = data.getData();
            String n = u.getLastPathSegment();
            confirmRestore(u, n == null ? "that file" : n.replaceAll(".*[/:]", ""));
        }
    }

    private void confirmRestore(Uri uri, String name) {
        if (busy || recorder.isRunning()) return;
        new AlertDialog.Builder(this)
                .setTitle("Put \"" + name + "\" on the FM-1?")
                .setMessage("This replaces everything on the FM-1 (song, sections, sounds, samples, settings) with this file. Stop the song on the FM-1 first.")
                .setPositiveButton("Put it on", (d, w) -> restore(uri, name))
                .setNegativeButton("Cancel", null)
                .show();
    }

    private void restore(Uri uri, String name) {
        setBusy(true);
        say("Putting \"" + name + "\" on the FM-1… keep it plugged in.");
        worker.execute(() -> {
            try {
                JSONObject file = new JSONObject(Store.readText(this, uri));
                Addon a = addon != null ? addon : Addons.detect(this);
                a.putSong(this, file, this::showProgress);
                say("Done: \"" + name + "\" is on the FM-1.");
            } catch (org.json.JSONException e) {
                say("That file isn't a song this app can read.");
            } catch (Exception e) {
                say("Couldn't put it on the FM-1: " + msg(e));
            } finally {
                setBusy(false);
            }
        });
    }

    private void confirmTestBeat() {
        if (busy || recorder.isRunning() || addon == null) return;
        new AlertDialog.Builder(this)
                .setTitle("Load a test beat?")
                .setMessage("A plain one-bar beat for checking recordings: kick on every beat, snare on 2 and 4, hi-hat on the 8ths. "
                        + "It replaces the drum pattern and mutes the other tracks. Your current song is saved first, so you can put it back.")
                .setPositiveButton("Load it", (d, w) -> loadTestBeat())
                .setNegativeButton("Cancel", null)
                .show();
    }

    private void loadTestBeat() {
        final Addon a = addon;
        setBusy(true);
        say("Saving your current song first…");
        worker.execute(() -> {
            try {
                String name = "Before test beat " + new SimpleDateFormat("MMM d yyyy h.mm a", Locale.US).format(new Date());
                if (a.canSaveSongs()) Store.saveSong(this, name, a.saveSong(this, this::showProgress).toString());
                a.loadTestBeat(this);
                say("Test beat loaded. Your song was saved as \"" + name + "\". Press PLAY on the FM-1 to hear it.");
            } catch (Exception e) {
                say("Couldn't load the test beat: " + msg(e));
            } finally {
                setBusy(false);
                ui.post(this::refreshLists);
            }
        });
    }

    // ---- separate tracks -------------------------------------------------------------------------------

    private void askTune() {
        if (busy || recorder.isRunning()) return;
        if (addon == null) { say("Plug the FM-1 in first."); return; }
        EditText in = new EditText(this);
        in.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_FLAG_CAP_SENTENCES);
        in.setText("Tune " + new SimpleDateFormat("MMM d yyyy h.mm a", Locale.US).format(new Date()));
        in.selectAll();
        new AlertDialog.Builder(this)
                .setTitle("Name this tune")
                .setMessage("The app saves the song, then plays the FM-1 once per track (twice round its loop each) with only that track on. Leave it alone till it's done.")
                .setView(in)
                .setPositiveButton("Start", (d, w) -> {
                    UsbDevice dev = UsbAudio.find(usb);
                    if (dev == null) { say("Plug the FM-1 in first."); return; }
                    String tune = cleanName(in.getText().toString());
                    withPermission(dev, () -> recordTracks(dev, tune));
                })
                .setNegativeButton("Cancel", null)
                .show();
    }

    private void recordTracks(UsbDevice dev, String tune) {
        final Addon a = addon;
        setBusy(true);
        say("Saving the song with the tune…");
        worker.execute(() -> {
            try {
                if (a.canSaveSongs()) Store.saveSong(this, tune + " song", a.saveSong(this, this::showProgress).toString(), Store.tuneDir(Store.SONG_DIR, tune));
                Addon.Track[] tracks = a.tracks(this);
                double bpm = a.tempo(this);
                if (tracks == null || bpm <= 0) throw new java.io.IOException("The FM-1 didn't say its tracks and tempo");
                setBusy(false);
                ui.post(() -> startTrackPasses(dev, tune, a, tracks, bpm));
            } catch (Exception e) {
                say("Couldn't start: " + msg(e));
                setBusy(false);
            }
        });
    }

    private void startTrackPasses(UsbDevice dev, String tune, Addon a, Addon.Track[] tracks, double bpm) {
        stopPlayer();
        File tmp = new File(getCacheDir(), "take.wav");
        final int rateGuess = 48000;
        final TrackPasses[] tp = new TrackPasses[1];
        recStart = System.currentTimeMillis();
        recBtn.setText("■ Stop");
        recBtn.setBackground(round(0xFF7A1E22, 12));
        tracksBtn.setEnabled(false);
        getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        Recorder.Listener l = new Recorder.Listener() {
            @Override public void onLevel(float peak) { levelUi(peak); }

            @Override public void onError(String message) { say("Stopped: " + message); ui.post(() -> resetRecUi()); }

            @Override public void onDone(File wav, long frames, int rate, Recorder.Timing t) {
                try {
                    if (recorder.scriptError != null && !"Stopped".equals(recorder.scriptError)) say("Problem: " + recorder.scriptError);
                    long[] measured = {Long.MIN_VALUE};
                    List<TrackPasses.Result> res = tp[0].cut(wav, rate, frames, getCacheDir(), prefs().getLong("shift2", 0), measured);
                    if (measured[0] != Long.MIN_VALUE) prefs().edit().putLong("shift2", measured[0]).apply();
                    String dir = Store.tuneDir(Store.REC_DIR, tune);
                    for (TrackPasses.Result r : res) {
                        String bars = r.bars == Math.rint(r.bars) ? String.valueOf((long) r.bars) : String.format(Locale.US, "%.2f", r.bars);
                        Store.saveRecording(MainActivity.this, String.format(Locale.US, "%s · %d BPM · %s bar%s", r.track.name, Math.round(bpm), bars, r.bars == 1 ? "" : "s"), r.clip, dir);
                        r.clip.delete();
                    }
                    say(res.isEmpty() ? "No track clips came out (did the FM-1 play?)." : "Tune \"" + tune + "\": " + res.size() + " track clip" + (res.size() == 1 ? "" : "s") + " saved. Tap Loop on each to check.");
                } catch (Exception e) {
                    say("Couldn't cut the tracks: " + msg(e));
                }
                wav.delete();
                ui.post(() -> { resetRecUi(); refreshLists(); });
            }
        };
        tp[0] = new TrackPasses(a, tracks, bpm, rateGuess, what -> say(what));
        recorder.start(usb, dev, tmp, l, tp[0]);
    }

    // ---- recording -----------------------------------------------------------------------

    private void toggleRecord() {
        if (recorder.isRunning()) { recorder.stop(); recBtn.setEnabled(false); return; }
        if (busy) { say("Wait for the song transfer to finish first."); return; }
        UsbDevice d = UsbAudio.find(usb);
        if (d == null) { say("Plug the FM-1 into the phone first."); return; }
        withPermission(d, () -> prepareAndRecord(d));
    }

    private void withPermission(UsbDevice d, Runnable r) {
        if (usb.hasPermission(d)) { r.run(); return; }
        afterPermission = r;
        Intent i = new Intent(ACTION_PERM).setPackage(getPackageName());
        PendingIntent pi = PendingIntent.getBroadcast(this, 0, i, PendingIntent.FLAG_MUTABLE | PendingIntent.FLAG_UPDATE_CURRENT);
        usb.requestPermission(d, pi);
    }

    /** Asks the firmware its tempo first (over MIDI: not possible once the recording owns the USB). */
    private void prepareAndRecord(UsbDevice d) {
        final Addon a = addon;
        recBtn.setEnabled(false);
        worker.execute(() -> {
            tempoHint = a != null ? a.tempo(this) : 0;
            ui.post(() -> { recBtn.setEnabled(true); startRecording(d); });
        });
    }

    private void startRecording(UsbDevice d) {
        stopPlayer();
        File tmp = new File(getCacheDir(), "take.wav");
        say("");
        recStart = System.currentTimeMillis();
        recBtn.setText("■ Stop");
        recBtn.setBackground(round(0xFF7A1E22, 12));
        getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        recorder.start(usb, d, tmp, new Recorder.Listener() {
            @Override public void onLevel(float peak) { levelUi(peak); }

            void unused(float peak) {
                ui.post(() -> {
                    View parent = (View) meterFill.getParent();
                    LinearLayout.LayoutParams lp = (LinearLayout.LayoutParams) meterFill.getLayoutParams();
                    lp.width = (int) (parent.getWidth() * Math.min(1f, peak));
                    meterFill.setLayoutParams(lp);
                    meterFill.setBackground(round(peak > 0.98f ? RED : 0xFF3DD68C, 6));
                    long s = (System.currentTimeMillis() - recStart) / 1000;
                    recTime.setText(String.format(Locale.US, "%d:%02d", s / 60, s % 60));
                });
            }

            @Override public void onError(String message) { say("Recording stopped: " + message); ui.post(() -> resetRecUi()); }

            @Override public void onDone(File wav, long frames, int rate, Recorder.Timing t) {
                String name = "FM-1 " + new SimpleDateFormat("yyyy-MM-dd HH.mm.ss", Locale.US).format(new Date(recStart));
                try {
                    if (frames > 0) {
                        Clips.Cut cut = Clips.plan(t, rate, frames, tempoHint);
                        boolean refined = cut != null && Clips.refine(wav, cut, frames, tempoHint > 0);
                        long d = 0;
                        if (cut != null) {
                            d = Clips.align(wav, cut, rate);
                            if (cut.measured) {
                                prefs().edit().putLong("shift2", d).apply();
                            } else {
                                d = prefs().getLong("shift2", 0);      // the last measured delay
                            }
                            cut.shift(d, frames);
                        }
                        if (cut != null && cut.bars >= 1) {
                            File clip = new File(getCacheDir(), "clip.wav");
                            Clips.write(wav, clip, cut);
                            String clipName = name + String.format(Locale.US, " · %d BPM · %d bar%s",
                                    Math.round(cut.bpm), cut.bars, cut.bars == 1 ? "" : "s");
                            Store.saveRecording(MainActivity.this, clipName, clip);
                            clip.delete();
                            say(String.format(Locale.US, "Saved a clip cut to %d bar%s at %.2f BPM. Timing correction %+.1f ms (%s). Tap Loop to check the cut.",
                                    cut.bars, cut.bars == 1 ? "" : "s", cut.bpm, d * 1000.0 / rate,
                                    cut.measured ? "measured from this take" : "from the last take with clear hits") + diagnostics(t, rate)
                                    + String.format(Locale.US, "\nTempo: FM-1 setting %s; bar length %s.", tempoHint > 0 ? String.format(Locale.US, "%.0f", tempoHint) : "unknown",
                                    refined ? String.format(Locale.US, "measured from the sound (match %.2f)", cut.loopSimilarity) : "from the FM-1's tempo (play the loop at least twice to double-check it from the sound)"));
                        } else {
                            Store.saveRecording(MainActivity.this, name, wav);
                            say("Saved a " + (frames / rate) + " s recording (not cut to bars).\n" + timingReport(t, rate) + diagnostics(t, rate));
                        }
                    } else say("Nothing came through from the FM-1.");
                } catch (Exception e) {
                    say("Couldn't save the recording: " + msg(e));
                }
                wav.delete();
                ui.post(() -> { resetRecUi(); refreshLists(); });
            }
        });
    }

    /** Three clocks compared: the phone's, the audio samples', the FM-1's beat signal. */
    private static String diagnostics(Recorder.Timing t, int rate) {
        double wall = (t.wallEnd - t.wallStart) / 1e9;
        StringBuilder sb = new StringBuilder("\n\nDiagnostics: ");
        sb.append(String.format(Locale.US, "%.2f s by the phone's clock; %d audio frames = %.0f a second (asked %d; offered %s; %d ch, %d bit). ",
                wall, t.framesTotal, wall > 0 ? t.framesTotal / wall : 0, t.rateAsked, t.rates, t.channels, t.bytesPerSample * 8));
        synchronized (t) {
            int n = t.tickNanos.size();
            if (n >= 2) {
                double span = (t.tickNanos.get(n - 1) - t.tickNanos.get(0)) / 1e9;
                sb.append(String.format(Locale.US, "%d ticks over %.2f s = %.2f BPM by the phone's clock; ", n, span, span > 0 ? (n - 1) / 24.0 / span * 60 : 0));
                long f = t.ticks.get(n - 1) - t.ticks.get(0);
                sb.append(String.format(Locale.US, "%.2f BPM by audio frames", f > 0 ? (n - 1) / 24.0 / (f / (double) rate) * 60 : 0));
                int k = t.startTick;
                if (k >= 0 && n - k >= 2) {
                    double sp = (t.tickNanos.get(n - 1) - t.tickNanos.get(k)) / 1e9;
                    sb.append(String.format(Locale.US, "; after START %d ticks = %.2f BPM", n - k, sp > 0 ? (n - 1 - k) / 24.0 / sp * 60 : 0));
                }
                if (k > 1) {
                    double sp = (t.tickNanos.get(k - 1) - t.tickNanos.get(0)) / 1e9;
                    sb.append(String.format(Locale.US, "; before START %d ticks = %.2f BPM", k, sp > 0 ? (k - 1) / 24.0 / sp * 60 : 0));
                }
                sb.append(".");
            } else sb.append(n).append(" ticks.");
        }
        return sb.toString();
    }

    /** What the beat-signal test heard, in plain words. */
    private static String timingReport(Recorder.Timing t, int rate) {
        if (!t.midiFound) return "Beat signal test: " + (t.midiError == null ? "no MIDI port" : t.midiError) + ".";
        int n = t.ticks.size();
        if (n == 0) return "Beat signal test: nothing heard. On the FM-1, turn on GLO, MIDI 3, CLOCK = OUT.";
        StringBuilder sb = new StringBuilder("Beat signal test: heard it! ");
        double bpm = t.bpm(rate);
        if (bpm > 0) sb.append(String.format(Locale.US, "Tempo %.2f BPM. ", bpm));
        sb.append(n).append(" ticks. ");
        sb.append(t.start >= 0 ? String.format(Locale.US, "Song started at %.3f s.", t.start / (double) rate)
                : "No start heard (press PLAY on the FM-1 after tapping Record).");
        return sb.toString();
    }

    private void levelUi(float peak) {
        ui.post(() -> {
            View parent = (View) meterFill.getParent();
            LinearLayout.LayoutParams lp = (LinearLayout.LayoutParams) meterFill.getLayoutParams();
            lp.width = (int) (parent.getWidth() * Math.min(1f, peak));
            meterFill.setLayoutParams(lp);
            meterFill.setBackground(round(peak > 0.98f ? RED : 0xFF3DD68C, 6));
            long s = (System.currentTimeMillis() - recStart) / 1000;
            recTime.setText(String.format(Locale.US, "%d:%02d", s / 60, s % 60));
        });
    }

    private void resetRecUi() {
        tracksBtn.setEnabled(true);
        recBtn.setEnabled(true);
        recBtn.setText("● Record");
        recBtn.setBackground(round(RED, 12));
        LinearLayout.LayoutParams lp = (LinearLayout.LayoutParams) meterFill.getLayoutParams();
        lp.width = 0;
        meterFill.setLayoutParams(lp);
        recTime.setText("");
        if (!busy) getWindow().clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
    }

    // ---- playback, share, delete ---------------------------------------------------------

    private void togglePlay(Uri uri) {
        boolean same = uri.equals(playing);
        stopPlayer();
        if (!same) {
            try {
                player = new MediaPlayer();
                player.setDataSource(this, uri);
                player.setOnCompletionListener(mp -> { stopPlayer(); refreshLists(); });
                player.prepare();
                player.start();
                playing = uri;
            } catch (Exception e) {
                stopPlayer();
                say("Couldn't play it: " + msg(e));
            }
        }
        refreshLists();
    }

    private void toggleLoop(Uri uri) {
        boolean same = uri.equals(looping);
        stopPlayer();
        if (!same) {
            looping = uri;
            looper.start(this, uri, () -> { say("Couldn't loop that file."); ui.post(() -> { looping = null; refreshLists(); }); });
        }
        refreshLists();
    }

    private void stopPlayer() {
        looper.stop();
        looping = null;
        if (player != null) { try { player.release(); } catch (Exception ignored) {} }
        player = null;
        playing = null;
    }

    private void share(Uri uri, String mime) {
        Intent s = new Intent(Intent.ACTION_SEND);
        s.setType(mime);
        s.putExtra(Intent.EXTRA_STREAM, uri);
        s.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);
        startActivity(Intent.createChooser(s, "Share"));
    }

    private void confirmDelete(Uri uri, String name) {
        new AlertDialog.Builder(this)
                .setTitle("Delete \"" + name + "\"?")
                .setPositiveButton("Delete", (d, w) -> {
                    if (uri.equals(playing)) stopPlayer();
                    if (!Store.delete(this, uri)) say("Couldn't delete it.");
                    refreshLists();
                })
                .setNegativeButton("Cancel", null)
                .show();
    }

    // ---- updates -------------------------------------------------------------------------

    private int versionCode() {
        try { return (int) getPackageManager().getPackageInfo(getPackageName(), 0).getLongVersionCode(); }
        catch (Exception e) { return 0; }
    }

    private String versionName() {
        try { return getPackageManager().getPackageInfo(getPackageName(), 0).versionName; }
        catch (Exception e) { return "?"; }
    }

    private void checkForUpdate() {
        final String cur = versionName();
        new Thread(() -> {
            Updater.Release r = Updater.check(cur);
            ui.post(() -> {
                pending = r;
                if (r == null) { updateBar.setVisibility(View.GONE); return; }
                updateText.setText("Update ready: version " + r.name + (r.notes.isEmpty() ? "" : "\n" + r.notes));
                updateBar.setVisibility(View.VISIBLE);
            });
        }, "fm1-update-check").start();
    }

    private void installUpdate() {
        if (pending == null) return;
        if (recorder.isRunning() || busy) { say("Finish the recording or transfer first."); return; }
        if (!getPackageManager().canRequestPackageInstalls()) {
            say("Allow FM-1 Station to install updates (one time), then come back and tap Install update.");
            startActivity(new Intent(android.provider.Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES,
                    Uri.parse("package:" + getPackageName())));
            return;
        }
        final Updater.Release r = pending;
        worker.execute(() -> {
            try { Updater.install(this, r, this::say); }
            catch (Exception e) { say("Couldn't update: " + msg(e)); }
        });
    }

    private android.content.SharedPreferences prefs() { return getSharedPreferences("fm1", MODE_PRIVATE); }

    private static String msg(Exception e) { return e.getMessage() == null ? e.toString() : e.getMessage(); }
}
