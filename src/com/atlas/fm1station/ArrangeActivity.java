package com.atlas.fm1station;

import android.app.Activity;
import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;
import android.graphics.RectF;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.media.AudioAttributes;
import android.media.AudioFormat;
import android.media.AudioTrack;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.view.Gravity;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewGroup;
import android.view.WindowManager;
import android.widget.Button;
import android.widget.LinearLayout;
import android.widget.TextView;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * The lanes: one row per clip of a tune. Clips are placed on a beat grid: drag to move (snapped), tap to select,
 * then Copy (a copy goes right after it) or Delete; drag a selected clip's ends to shorten or lengthen it (snapped;
 * longer than the recording repeats it). Play runs from the top, or from where the ruler was tapped.
 * The arrangement is kept per tune in the app's own storage.
 */
public class ArrangeActivity extends Activity {
    static final String EXTRA_TUNE = "tune";

    private static final int BG = 0xFF111318, ACCENT = 0xFFF2A541, TEXT = 0xFFF1F1F1, DIM = 0xFF9AA0AA, BTN = 0xFF2B3040;
    private static final int[] LANE_COLORS = {0xFFF2A541, 0xFF5BC0EB, 0xFF9BC53D, 0xFFE55934, 0xFFB388EB, 0xFF3DD68C};

    /** One recorded clip of the tune (a lane). */
    static final class Source {
        String name;          // e.g. "Drums", "Track 1 · E.PIANO"
        float[] l, r;         // samples
        double beats;         // its loop length
        boolean muted, solo;
        volatile double gainDb;   // the lane's volume, 0 = as recorded
        LaneFx fx;                // its effects (made when first set)
        android.net.Uri uri;      // its recording
        String label;             // a name the user gave it, or null
    }

    /** One placement of a clip on its lane. */
    static final class Item {
        int lane;
        double start, offset, length;   // in beats
    }

    private String tune;
    private final List<Source> sources = new ArrayList<>();
    private final List<Item> items = new ArrayList<>();
    private double bpm = 120;
    private int rate = 48000;
    private double snap = 1;            // beats
    // ---- undo: the clips' places before each edit ----
    private final java.util.ArrayDeque<List<Item>> undo = new java.util.ArrayDeque<>(), redo = new java.util.ArrayDeque<>();

    private List<Item> copyItems() {
        List<Item> c = new ArrayList<>();
        synchronized (items) {
            for (Item x : items) { Item y = new Item(); y.lane = x.lane; y.start = x.start; y.offset = x.offset; y.length = x.length; c.add(y); }
        }
        return c;
    }

    /** Call just before changing where clips are. */
    private void remember() {
        undo.push(copyItems());
        while (undo.size() > 60) undo.removeLast();
        redo.clear();
    }

    private void restore(java.util.ArrayDeque<List<Item>> from, java.util.ArrayDeque<List<Item>> to) {
        if (from.isEmpty()) return;
        to.push(copyItems());
        List<Item> back = from.pop();
        synchronized (items) { items.clear(); items.addAll(back); }
        sel.clear();
        changed();
    }

    private Item selected;                                   // the one clip whose ends can be dragged
    private final java.util.LinkedHashSet<Item> sel = new java.util.LinkedHashSet<>();   // everything selected

    private void syncSel() {
        sel.retainAll(items);
        selected = sel.size() == 1 ? sel.iterator().next() : null;
    }
    private LanesView lanes;
    private TextView info;
    private Button playBtn, singBtn, fm1Btn, emptyImport, undoBtn;
    private FM1Import importer;
    private Button soloBar;

    private View scrollRow(LinearLayout row) {
        android.widget.HorizontalScrollView h = new android.widget.HorizontalScrollView(this);
        h.setHorizontalScrollBarEnabled(false);
        h.addView(row);
        h.setPadding(0, dp(6), 0, 0);
        return h;
    }
    private volatile boolean looping;

    /** What Loop repeats: the selected clips' span if any are selected, else the whole song. {start, end} in beats. */
    private double[] loopRange() {
        double a = Double.MAX_VALUE, b = 0;
        java.util.List<Item> pick = new ArrayList<>(sel);
        if (pick.isEmpty()) { a = 0; b = songBeats(); }
        else for (Item x : pick) { a = Math.min(a, x.start); b = Math.max(b, x.start + x.length); }
        return new double[]{a, b};
    }

    private GradientDrawable roundBg(int color) {
        GradientDrawable d = new GradientDrawable();
        d.setColor(color);
        d.setCornerRadius(dp(10));
        return d;
    }
    private volatile VocalTake take;
    private final Handler ui = new Handler(Looper.getMainLooper());
    private final ExecutorService worker = Executors.newSingleThreadExecutor();

    private volatile boolean playing;
    private volatile double playBeat;   // where the playhead is
    private double playFrom;
    private Thread player;

    @Override protected void onCreate(Bundle b) {
        super.onCreate(b);
        tune = getIntent().getStringExtra(EXTRA_TUNE);
        getWindow().setStatusBarColor(BG);
        getWindow().setNavigationBarColor(BG);
        getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);

        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setBackgroundColor(BG);
        root.setPadding(dp(8), dp(8), dp(8), dp(8));

        LinearLayout top = new LinearLayout(this);
        top.setGravity(Gravity.CENTER_VERTICAL);
        TextView title = new TextView(this);
        title.setText(tune);
        title.setTextColor(ACCENT);
        title.setTextSize(17);
        title.setTypeface(Typeface.DEFAULT_BOLD);
        title.setSingleLine(true);
        top.addView(title, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1));
        Button help = button("?", BTN, ACCENT);
        help.setTextSize(20);
        help.setTypeface(Typeface.DEFAULT_BOLD);
        help.setOnClickListener(v -> GestureHelp.show(this));
        LinearLayout.LayoutParams hl = btnLp();
        hl.width = dp(48);
        top.addView(help, hl);
        root.addView(top);
        // one row: Play (hold for loop), Sing, Undo, Edit, More. It scrolls sideways if a narrow screen can't fit it.
        LinearLayout transport = new LinearLayout(this);
        transport.setGravity(Gravity.CENTER_VERTICAL);
        transport.setPadding(0, dp(6), 0, 0);
        playBtn = button("▶ Play", ACCENT, Color.BLACK);
        playBtn.setOnClickListener(v -> { if (playing) stop(); else play(); });
        playBtn.setOnLongClickListener(v -> { playMenu(); return true; });
        transport.addView(playBtn, btnLp());
        singBtn = button("🎤 Sing", 0xFFE5484D, TEXT);
        singBtn.setOnClickListener(v -> { if (take != null && take.isRunning()) take.stop(); else askSing(); });
        transport.addView(singBtn, btnLp());
        undoBtn = button("↶", BTN, TEXT);
        undoBtn.setTextSize(22);
        undoBtn.setOnClickListener(v -> restore(undo, redo));
        LinearLayout.LayoutParams ul = btnLp();
        ul.width = dp(56);
        transport.addView(undoBtn, ul);
        Button editBtn = button("✎ Edit ▾", BTN, TEXT);
        editBtn.setOnClickListener(v -> editMenu());
        transport.addView(editBtn, btnLp());
        fm1Btn = button("⋯", BTN, TEXT);
        fm1Btn.setTextSize(22);
        fm1Btn.setOnClickListener(v -> moreMenu());
        LinearLayout.LayoutParams ml = btnLp();
        ml.width = dp(56);
        transport.addView(fm1Btn, ml);
        root.addView(scrollRow(transport));
        android.content.SharedPreferences pr = getSharedPreferences("arrange", MODE_PRIVATE);
        if (!pr.getBoolean("helpSeen", false)) {          // the first time, show how it works
            pr.edit().putBoolean("helpSeen", true).apply();
            ui.post(() -> GestureHelp.show(this));
        }

        info = new TextView(this);
        info.setTextColor(DIM);
        info.setTextSize(13);
        info.setPadding(0, dp(4), 0, dp(4));
        info.setText("Loading the clips…");
        root.addView(info);

        soloBar = button("Solo is on: only tracks marked S play. Tap to turn solo off.", 0xFF4A4220, 0xFFF2D541);
        soloBar.setTextSize(13);
        soloBar.setVisibility(View.GONE);
        soloBar.setOnClickListener(v -> { for (Source x : sources) x.solo = false; changed(); });
        root.addView(soloBar, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(40)));
        lanes = new LanesView(this);
        android.widget.FrameLayout stage = new android.widget.FrameLayout(this);
        stage.addView(lanes, new android.widget.FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
        emptyImport = button("Import from FM-1", ACCENT, Color.BLACK);
        emptyImport.setTextSize(18);
        emptyImport.setOnClickListener(v -> startImport());
        emptyImport.setVisibility(View.GONE);
        android.widget.FrameLayout.LayoutParams el = new android.widget.FrameLayout.LayoutParams(dp(260), dp(64), Gravity.CENTER);
        stage.addView(emptyImport, el);
        root.addView(stage, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1));

        setContentView(root);
        updateButtons();

        worker.execute(this::load);
    }

    @Override protected void onPause() {
        super.onPause();
        stop();
        if (take != null) take.stop();
        save();
    }

    @Override protected void onDestroy() {
        super.onDestroy();
        worker.shutdown();
    }

    // ---- loading and saving -------------------------------------------------------------------------

    private static final Pattern BPM = Pattern.compile("· (\\d+(?:\\.\\d+)?) BPM");

    private void load() {
        List<Store.Item> clips = new ArrayList<>(Store.songClips(this, tune));
        Collections.sort(clips, (a, b) -> order(a.name) - order(b.name) != 0 ? order(a.name) - order(b.name) : a.name.compareTo(b.name));
        try {
            for (Store.Item it : clips) {
                Source s = new Source();
                String n = it.name.replaceAll("\\.wav$", "");
                Matcher m = BPM.matcher(n);
                if (m.find()) bpm = Double.parseDouble(m.group(1));
                s.name = n.replaceAll(" · [0-9.]+ BPM.*$", "");
                if (!readWav(it, s)) continue;
                s.uri = it.uri;
                sources.add(s);
            }
            for (Source s : sources) s.beats = s.name.startsWith("Vocal") ? s.l.length / framesPerBeat()
                    : Math.max(0.25, Math.round(s.l.length / framesPerBeat() * 4) / 4.0);
            if (!loadArrangement()) {
                for (int i = 0; i < sources.size(); i++) {
                    Item x = new Item();
                    x.lane = i; x.start = 0; x.offset = 0; x.length = sources.get(i).beats;
                    items.add(x);
                }
            }
            ui.post(() -> {
                emptyImport.setVisibility(sources.isEmpty() ? View.VISIBLE : View.GONE);
                info.setText(sources.isEmpty() ? "Make some parts on the FM-1, plug it in, and import them." : String.format(Locale.US,
                        "%d lanes · %s BPM. Tap ? for how it works.",
                        sources.size(), fmt(bpm)));
                lanes.requestLayout();
                lanes.invalidate();
            });
        } catch (Exception e) {
            ui.post(() -> info.setText("Couldn't load the clips: " + e.getMessage()));
        }
    }

    private static final Pattern IMPORT_N = Pattern.compile("· Import (\\d+)");

    /** By import, then drums, Track 1, 2, 3 within it; vocals and anything else after all imports. */
    private static int order(String name) {
        if (name.startsWith("Vocal")) return 100000;
        Matcher m = IMPORT_N.matcher(name);
        int imp = m.find() ? Integer.parseInt(m.group(1)) : 0;
        int t = 9;
        if (name.startsWith("Drums")) t = 0;
        else for (int k = 1; k <= 3; k++) if (name.startsWith("Track " + k)) t = k;
        return imp * 10 + t;
    }

    private boolean readWav(Store.Item it, Source s) throws Exception {
        byte[] all;
        try (InputStream in = getContentResolver().openInputStream(it.uri)) {
            if (in == null) return false;
            ByteArrayOutputStream o = new ByteArrayOutputStream();
            byte[] buf = new byte[65536];
            int n;
            while ((n = in.read(buf)) > 0) o.write(buf, 0, n);
            all = o.toByteArray();
        }
        if (all.length < 44) return false;
        int ch = (all[22] & 0xFF) | ((all[23] & 0xFF) << 8);
        rate = (all[24] & 0xFF) | ((all[25] & 0xFF) << 8) | ((all[26] & 0xFF) << 16);
        int bps = ((all[34] & 0xFF) | ((all[35] & 0xFF) << 8)) / 8;
        int block = ch * bps;
        int frames = (all.length - 44) / block;
        s.l = new float[frames];
        s.r = new float[frames];
        for (int f = 0; f < frames; f++) {
            int p = 44 + f * block + bps - 2;
            float a = (short) ((all[p] & 0xFF) | (all[p + 1] << 8)) / 32768f;
            float b = a;
            if (ch > 1) {
                int q = p + bps;
                b = (short) ((all[q] & 0xFF) | (all[q + 1] << 8)) / 32768f;
            }
            s.l[f] = a;
            s.r[f] = b;
        }
        return true;
    }

    private File arrangementFile() { return arrangementFile(this, tune); }

    static File arrangementFile(Context ctx, String song) {
        File d = new File(ctx.getFilesDir(), "arrangements");
        d.mkdirs();
        return new File(d, song.replaceAll("[^A-Za-z0-9 ._-]", "_") + ".json");
    }

    private boolean loadArrangement() {
        File f = arrangementFile();
        if (!f.exists()) return false;
        try {
            JSONObject o = new JSONObject(new String(Files.readAllBytes(f.toPath()), StandardCharsets.UTF_8));
            JSONArray a = o.getJSONArray("items");
            List<Item> got = new ArrayList<>();
            for (int i = 0; i < a.length(); i++) {
                JSONObject j = a.getJSONObject(i);
                int lane = -1;
                for (int k = 0; k < sources.size(); k++) if (sources.get(k).name.equals(j.getString("clip"))) lane = k;
                if (lane < 0) continue;
                Item x = new Item();
                x.lane = lane; x.start = j.getDouble("start"); x.offset = j.getDouble("offset"); x.length = j.getDouble("length");
                got.add(x);
            }
            if (got.isEmpty()) return false;
            items.addAll(got);
            // a clip recorded into the tune after the last save gets its own lane with one copy at the start
            for (int k = 0; k < sources.size(); k++) {
                boolean used = false;
                for (Item x : items) if (x.lane == k) used = true;
                JSONArray known = o.optJSONArray("lanes");
                if (!used && known != null && !known.toString().contains("\"" + sources.get(k).name.replace("\"", "") + "\"")) {
                    Item x = new Item();
                    x.lane = k; x.length = sources.get(k).beats; x.start = playFrom;
                    items.add(x);
                }
            }
            if (o.has("snap")) snap = o.getDouble("snap");
            JSONObject labels = o.optJSONObject("labels");
            if (labels != null) for (Source x : sources) if (labels.has(x.name)) x.label = labels.optString(x.name, null);
            JSONObject chains = o.optJSONObject("chains");
            JSONObject fxs = o.optJSONObject("fx");                  // 0.22's two sliders, turned into a chain
            for (Source x : sources) {
                if (chains != null && chains.optJSONArray(x.name) != null) x.fx = LaneFx.fromJson(chains.optJSONArray(x.name), rate);
                else if (fxs != null && fxs.optJSONObject(x.name) != null) {
                    JSONObject fj = fxs.optJSONObject(x.name);
                    x.fx = LaneFx.fromOld(fj.optDouble("compress", 0), fj.optDouble("reverb", 0), rate);
                }
            }
            JSONObject gains = o.optJSONObject("gain");
            if (gains != null) for (Source x : sources) if (gains.has(x.name)) x.gainDb = gains.optDouble(x.name, 0);
            JSONArray so = o.optJSONArray("solo");
            if (so != null) for (int i = 0; i < so.length(); i++)
                for (Source x : sources) if (x.name.equals(so.optString(i))) x.solo = true;
            JSONArray mu = o.optJSONArray("muted");
            if (mu != null) for (int i = 0; i < mu.length(); i++)
                for (Source s : sources) if (s.name.equals(mu.optString(i))) s.muted = true;
            ui.post(() -> lanes.invalidate());
            return true;
        } catch (Exception e) {
            return false;
        }
    }

    private void save() {
        if (sources.isEmpty() && arrangementFile().exists()) return;
        try {
            JSONObject o = new JSONObject();
            o.put("tune", tune);
            o.put("bpm", bpm);
            o.put("snap", snap);
            JSONArray ln = new JSONArray();
            for (Source s : sources) ln.put(s.name);
            o.put("lanes", ln);
            JSONArray mu = new JSONArray();
            for (Source s : sources) if (s.muted) mu.put(s.name);
            o.put("muted", mu);
            JSONArray so = new JSONArray();
            for (Source x : sources) if (x.solo) so.put(x.name);
            o.put("solo", so);
            JSONObject gains = new JSONObject();
            for (Source x : sources) if (x.gainDb != 0) gains.put(x.name, x.gainDb);
            o.put("gain", gains);
            JSONObject chains = new JSONObject();
            for (Source x : sources) if (x.fx != null && !x.fx.isEmpty()) chains.put(x.name, x.fx.toJson());
            o.put("chains", chains);
            JSONObject labels = new JSONObject();
            for (Source x : sources) if (x.label != null) labels.put(x.name, x.label);
            o.put("labels", labels);
            JSONArray a = new JSONArray();
            for (Item x : items) {
                JSONObject j = new JSONObject();
                j.put("clip", sources.get(x.lane).name);
                j.put("start", x.start);
                j.put("offset", x.offset);
                j.put("length", x.length);
                a.put(j);
            }
            o.put("items", a);
            try (FileOutputStream out = new FileOutputStream(arrangementFile())) {
                out.write(o.toString(1).getBytes(StandardCharsets.UTF_8));
            }
        } catch (Exception ignored) {
        }
    }

    // ---- editing ------------------------------------------------------------------------------------

    private static final double[] SNAPS = {4, 1, 0.5, 0.25, 0};
    private static final String[] SNAP_NAMES = {"Bar", "Beat (quarter note)", "8th note", "16th note", "Off (anywhere)"};

    private String snapName() { return snap == 4 ? "bar" : snap == 1 ? "beat" : snap == 0.5 ? "8th" : snap == 0.25 ? "16th" : "off"; }

    private void snapMenu() {
        int now = 0;
        for (int k = 0; k < SNAPS.length; k++) if (Math.abs(SNAPS[k] - snap) < 1e-9) now = k;
        new android.app.AlertDialog.Builder(this)
                .setTitle("Clips snap to")
                .setSingleChoiceItems(SNAP_NAMES, now, (d, w) -> { snap = SNAPS[w]; save(); d.dismiss(); lanes.invalidate(); })
                .show();
    }

    private void setLooping(boolean on) {
        looping = on;
        playBtn.setText(playLabel());
        lanes.invalidate();
    }

    private String playLabel() { return playing ? "■ Stop" : looping ? "▶ Play ↻" : "▶ Play"; }

    /** Hold Play: loop and start. */
    private void playMenu() {
        String[] opts = {looping ? "↻  Loop is ON: tap to turn it off" : "↻  Loop is off: tap to turn it on", "⏮  Back to the start"};
        new android.app.AlertDialog.Builder(this)
                .setTitle("Play")
                .setItems(opts, (d, w) -> {
                    if (w == 0) setLooping(!looping);
                    else { playFrom = 0; playBeat = 0; lanes.scrollBeats = 0; lanes.invalidate(); }
                })
                .show();
    }

    private void editMenu() {
        syncSel();
        int n = sel.size();
        java.util.List<String> o = new java.util.ArrayList<>();
        java.util.List<Runnable> r = new java.util.ArrayList<>();
        if (!redo.isEmpty()) { o.add("↷  Redo"); r.add(() -> restore(redo, undo)); }
        o.add(n > 1 ? "⧉  Copy these " + n + " after" : "⧉  Copy after"); r.add(() -> { if (sel.isEmpty()) info.setText("Tap a clip first."); else copySelected(); });
        o.add(n > 1 ? "🗑  Delete these " + n : "🗑  Delete"); r.add(() -> { if (sel.isEmpty()) info.setText("Tap a clip first."); else deleteSelected(); });
        boolean all = n == items.size() && !items.isEmpty();
        o.add(all ? "☐  Select none" : "☑  Select all"); r.add(this::toggleSelectAll);
        o.add("▦  Snap: " + snapName() + "…"); r.add(this::snapMenu);
        new android.app.AlertDialog.Builder(this)
                .setTitle(n == 0 ? "Edit" : n == 1 ? "Edit: 1 clip picked" : "Edit: " + n + " clips picked")
                .setItems(o.toArray(new String[0]), (d, w) -> r.get(w).run())
                .show();
    }

    private void moreMenu() {
        if (importer != null && importer.isRunning()) { importer.stop(); return; }
        new android.app.AlertDialog.Builder(this)
                .setItems(new String[]{"🎚  Mix: every track's volume", "⬇  FM-1: import, put back, sounds, click…", "?  How the lanes work"}, (d, w) -> {
                    if (w == 0) showMixer();
                    else if (w == 1) fm1Menu();
                    else GestureHelp.show(this);
                })
                .show();
    }

    /** Copies everything selected as one block, right after the block's end, keeping their places relative to each other. */
    private void copySelected() {
        syncSel();
        if (sel.isEmpty()) return;
        remember();
        double a = Double.MAX_VALUE, b = 0;
        for (Item x : sel) { a = Math.min(a, x.start); b = Math.max(b, x.start + x.length); }
        double by = b - a;
        List<Item> copies = new ArrayList<>();
        synchronized (items) {
            java.util.Set<Integer> pushed = new java.util.HashSet<>();
            for (Item x : sel) if (pushed.add(x.lane)) pushRight(x.lane, b, by, null);
            for (Item x : sel) {
                Item c = new Item();
                c.lane = x.lane; c.offset = x.offset; c.length = x.length; c.start = x.start + by;
                copies.add(c);
            }
            items.addAll(copies);
        }
        sel.clear();
        sel.addAll(copies);
        syncSel();
        lanes.reveal(copies.get(copies.size() - 1));
        changed();
    }

    private void toggleSelectAll() {
        if (sel.size() == items.size() && !items.isEmpty()) sel.clear();
        else { sel.clear(); sel.addAll(items); }
        changed();
    }

    /** Makes room on a lane: clips at or after `at` move right by `by` beats, so a copy never lands on top of one. */
    private void pushRight(int lane, double at, double by, Item except) {
        boolean overlap = false;
        for (Item o : items) if (o != except && o.lane == lane && o.start < at + by && o.start + o.length > at) overlap = true;
        if (!overlap) return;
        for (Item o : items) if (o != except && o.lane == lane && o.start >= at - 1e-9) o.start += by;
    }

    private void deleteSelected() {
        syncSel();
        if (sel.isEmpty()) return;
        remember();
        synchronized (items) { items.removeAll(sel); }
        sel.clear();
        changed();
    }

    private void changed() {
        syncSel();
        updateButtons();
        lanes.invalidate();
        save();
    }

    private void updateButtons() {
        if (undoBtn != null) { undoBtn.setEnabled(!undo.isEmpty()); undoBtn.setAlpha(undo.isEmpty() ? 0.4f : 1f); }
        if (soloBar != null) {
            boolean anySolo = false;
            for (Source x : sources) if (x.solo) anySolo = true;
            soloBar.setVisibility(anySolo ? View.VISIBLE : View.GONE);
        }
    }

    private double framesPerBeat() { return rate * 60.0 / bpm; }

    private double songBeats() {
        double end = 0;
        for (Item x : items) end = Math.max(end, x.start + x.length);
        return end;
    }

    // ---- playback -----------------------------------------------------------------------------------

    private void play() {
        if (take != null && take.isRunning()) return;
        if (sources.isEmpty() || songBeats() <= playFrom) { playFrom = 0; }
        double start = playFrom;
        if (looping) {                                   // start inside the loop, without moving the white line
            double[] r = loopRange();
            if (start < r[0] || start >= r[1]) start = r[0];
        }
        playing = true;
        playBtn.setText("■ Stop");
        final double from = start;
        player = new Thread(() -> render(from), "fm1-arrange");
        player.start();
        ui.post(tick);
    }

    private final Runnable tick = new Runnable() {
        @Override public void run() {
            lanes.followPlayhead();
            lanes.invalidate();
            if (playing) ui.postDelayed(this, 33);
            else playBtn.setText(playLabel());
        }
    };

    private void stop() {
        playing = false;
        Thread t = player;
        if (t != null) try { t.join(500); } catch (InterruptedException ignored) { }
        player = null;
        if (playBtn != null) playBtn.setText(playLabel());
    }

    /** Adds the arrangement's frames [frame, frame + n) into out (stereo). Edits while playing are heard. */
    private void mix(long frame, float[] out, int n, List<Item> snapshot) {
        double fpb = framesPerBeat();
        synchronized (items) { snapshot.clear(); snapshot.addAll(items); }
        boolean anySolo = false;
        for (Source s : sources) if (s.solo) anySolo = true;
        if (laneBuf.length < n * 2) laneBuf = new float[n * 2];
        for (int lane = 0; lane < sources.size(); lane++) {       // each lane: its clips, its effects, its volume
            Source s = sources.get(lane);
            if (s.muted || (anySolo && !s.solo)) continue;
            boolean any = false;
            java.util.Arrays.fill(laneBuf, 0, n * 2, 0);
            for (Item x : snapshot) {
                if (x.lane != lane) continue;
                long s0 = Math.round(x.start * fpb), s1 = Math.round((x.start + x.length) * fpb);
                if (s1 <= frame || s0 >= frame + n) continue;
                any = true;
                long off = Math.round(x.offset * fpb);
                int len = s.l.length;
                for (int i = 0; i < n; i++) {
                    long f = frame + i;
                    if (f < s0 || f >= s1) continue;
                    int k = (int) (((f - s0 + off) % len + len) % len);   // longer than the recording: it repeats
                    laneBuf[2 * i] += s.l[k];
                    laneBuf[2 * i + 1] += s.r[k];
                }
            }
            LaneFx fx = s.fx;
            if (!any && (fx == null || !fx.ringing())) continue;
            if (fx != null) fx.process(laneBuf, n, bpm);
            float g = (float) Math.pow(10, s.gainDb / 20);
            for (int i = 0; i < n * 2; i++) out[i] += laneBuf[i] * g;
        }
    }

    private float[] laneBuf = new float[4096];

    /** Clears every lane's effect tails (a fresh start on Play). */
    private void resetFx() { for (Source s : sources) if (s.fx != null) s.fx.reset(); }

    private void render(double fromBeat) {
        resetFx();
        int ch = 2, block = 1024;
        int min = AudioTrack.getMinBufferSize(rate, AudioFormat.CHANNEL_OUT_STEREO, AudioFormat.ENCODING_PCM_FLOAT);
        AudioTrack at = new AudioTrack.Builder()
                .setAudioAttributes(new AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_MEDIA)
                        .setContentType(AudioAttributes.CONTENT_TYPE_MUSIC).build())
                .setAudioFormat(new AudioFormat.Builder().setSampleRate(rate).setEncoding(AudioFormat.ENCODING_PCM_FLOAT)
                        .setChannelMask(AudioFormat.CHANNEL_OUT_STEREO).build())
                .setBufferSizeInBytes(Math.max(min, block * ch * 4 * 4))
                .setTransferMode(AudioTrack.MODE_STREAM).build();
        VocalTake.route(this, at);
        at.play();
        double fpb = framesPerBeat();
        long frame = Math.round(fromBeat * fpb);
        float[] out = new float[block * ch];
        float[] part = new float[block * ch];
        List<Item> snapshot = new ArrayList<>();
        long written = 0;
        // where each written chunk came from, to place the playhead while it loops: {written, songFrame}
        java.util.ArrayDeque<long[]> marks = new java.util.ArrayDeque<>();
        marks.add(new long[]{0, frame});
        try {
            for (;;) {
                if (!playing) break;
                boolean loop = looping;
                double[] r = loop ? loopRange() : null;
                long end = loop ? Math.round(r[1] * fpb) : Math.round(songBeats() * fpb);
                long ls = loop ? Math.round(r[0] * fpb) : 0;
                if (loop && end - ls < rate / 20) loop = false;     // nothing to loop
                if (loop && (frame >= end || frame < ls)) { frame = ls; marks.add(new long[]{written, frame}); }
                if (!loop && frame >= end) break;
                java.util.Arrays.fill(out, 0);
                int n = (int) Math.min(block, end - frame);
                mix(frame, out, n, snapshot);
                frame += n;
                if (loop && n < block) {                         // wrap inside this block: seamless
                    frame = ls;
                    marks.add(new long[]{written + n, frame});
                    int m = block - n;
                    java.util.Arrays.fill(part, 0);
                    mix(frame, part, m, snapshot);
                    System.arraycopy(part, 0, out, n * 2, m * 2);
                    frame += m;
                    n = block;
                }
                for (int i = 0; i < n * 2; i++) out[i] = Math.max(-1f, Math.min(1f, out[i]));
                at.write(out, 0, n * 2, AudioTrack.WRITE_BLOCKING);
                written += n;
                playBeat = headBeat(at.getPlaybackHeadPosition(), marks, fpb);
            }
            if (playing) {   // let the buffer play out
                long until = System.currentTimeMillis() + 1000;
                while (playing && at.getPlaybackHeadPosition() < written && System.currentTimeMillis() < until) {
                    playBeat = headBeat(at.getPlaybackHeadPosition(), marks, fpb);
                    Thread.sleep(20);
                }
            }
        } catch (Exception ignored) {
        } finally {
            try { at.stop(); } catch (Exception ignored) { }
            at.release();
            playing = false;
        }
    }

    /** The song position being heard, from how far the player has got and where each chunk came from. */
    private static double headBeat(long head, java.util.ArrayDeque<long[]> marks, double fpb) {
        while (marks.size() > 1) {
            java.util.Iterator<long[]> it = marks.iterator();
            it.next();
            if (it.next()[0] <= head) marks.pollFirst(); else break;
        }
        long[] m = marks.peekFirst();
        return (m[1] + (head - m[0])) / fpb;
    }

    // ---- the mixer: one row per lane ---------------------------------------------------------------

    private static final double MIN_DB = -30, MAX_DB = 12;

    private void showMixer() { showMixer(-1); }

    /** The mixer: every lane, or just one (from a track's menu). */
    private void showMixer(int only) {
        if (sources.isEmpty()) return;
        android.app.Dialog d = new android.app.Dialog(this, android.R.style.Theme_Black_NoTitleBar);
        LinearLayout list = new LinearLayout(this);
        list.setOrientation(LinearLayout.VERTICAL);
        list.setBackgroundColor(BG);
        list.setPadding(dp(14), dp(14), dp(14), dp(14));
        LinearLayout head = new LinearLayout(this);
        head.setGravity(Gravity.CENTER_VERTICAL);
        TextView t = new TextView(this);
        t.setText(only >= 0 ? "Volume & effects" : "Mix");
        t.setTextColor(ACCENT);
        t.setTextSize(20);
        t.setTypeface(Typeface.DEFAULT_BOLD);
        head.addView(t, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1));
        Button play = button(playing ? "■ Stop" : "▶ Play", ACCENT, Color.BLACK);
        play.setOnClickListener(v -> { if (playing) stop(); else play(); play.setText(playing ? "■ Stop" : "▶ Play"); });
        Runnable follow = new Runnable() {                    // back to Play when the song ends
            @Override public void run() {
                play.setText(playing ? "■ Stop" : "▶ Play");
                if (d.isShowing()) ui.postDelayed(this, 250);
            }
        };
        d.setOnShowListener(x -> ui.post(follow));
        head.addView(play, btnLp());
        Button done = button("Done", BTN, TEXT);
        done.setOnClickListener(v -> d.dismiss());
        head.addView(done, btnLp());
        list.addView(head);
        TextView hint = new TextView(this);
        hint.setText("Slide to set each track's volume (tap the number to reset); Effects opens that track's effects. Everything changes while the song plays.");
        hint.setTextColor(DIM);
        hint.setTextSize(13);
        hint.setPadding(0, dp(6), 0, dp(6));
        list.addView(hint);
        for (int i = 0; i < sources.size(); i++) {
            if (only >= 0 && i != only) continue;
            final Source s = sources.get(i);
            LinearLayout row = new LinearLayout(this);
            row.setOrientation(LinearLayout.VERTICAL);
            row.setPadding(dp(12), dp(10), dp(12), dp(8));
            row.setBackground(roundBg(0xFF1C1F26));
            LinearLayout line = new LinearLayout(this);
            TextView name = new TextView(this);
            name.setText((s.label != null ? s.label + "  ·  " + s.name : s.name) + (s.muted ? "  (muted)" : ""));
            name.setTextColor(LANE_COLORS[i % LANE_COLORS.length]);
            name.setTextSize(15);
            name.setTypeface(Typeface.DEFAULT_BOLD);
            line.addView(name, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1));
            TextView val = new TextView(this);
            val.setTextColor(TEXT);
            val.setTextSize(15);
            val.setText(dbText(s.gainDb));
            line.addView(val);
            row.addView(line);
            android.widget.SeekBar sb = new android.widget.SeekBar(this);
            sb.setMax((int) ((MAX_DB - MIN_DB) * 2));
            sb.setProgress((int) Math.round((s.gainDb - MIN_DB) * 2));
            sb.setOnSeekBarChangeListener(new android.widget.SeekBar.OnSeekBarChangeListener() {
                @Override public void onProgressChanged(android.widget.SeekBar b, int p, boolean user) {
                    if (!user) return;
                    s.gainDb = p == 0 ? -120 : MIN_DB + p / 2.0;    // all the way left: silent
                    val.setText(dbText(s.gainDb));
                }
                @Override public void onStartTrackingTouch(android.widget.SeekBar b) { }
                @Override public void onStopTrackingTouch(android.widget.SeekBar b) { save(); }
            });
            row.addView(sb, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(40)));
            final int lane = i;
            Button fxb = button("Effects: " + (s.fx == null ? "none" : s.fx.summary()) + "  ▸", BTN, TEXT);
            fxb.setTextSize(13);
            fxb.setOnClickListener(v -> { d.dismiss(); openTrackFx(lane); });
            row.addView(fxb, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(40)));
            val.setOnClickListener(v -> { s.gainDb = 0; sb.setProgress((int) Math.round(-MIN_DB * 2)); val.setText(dbText(0)); save(); });
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            lp.topMargin = dp(8);
            list.addView(row, lp);
        }
        android.widget.ScrollView sv = new android.widget.ScrollView(this);
        sv.setBackgroundColor(BG);
        sv.addView(list);
        d.setContentView(sv);
        d.setOnDismissListener(x -> { save(); lanes.invalidate(); });
        d.show();
    }

    /** A track's volume and effects chain. */
    private void openTrackFx(int lane) {
        Source s = sources.get(lane);
        if (s.fx == null) s.fx = new LaneFx(rate);
        double[] g = {s.gainDb};
        new FxScreen(this, new FxScreen.Host() {
            @Override public boolean isPlaying() { return playing; }
            @Override public void togglePlay() { if (playing) stop(); else play(); }
            @Override public void changed() { save(); lanes.invalidate(); }
            @Override public int rate() { return rate; }
        }).showTrack(s.label != null ? s.label : s.name, LANE_COLORS[lane % LANE_COLORS.length], g, () -> s.gainDb = g[0], s.fx);
    }

    // ---- a track's menu: tap its name ------------------------------------------------------------------

    private void trackMenu(int lane, float rawX, float rawY) {
        Source s = sources.get(lane);
        LinearLayout box = new LinearLayout(this);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setPadding(dp(6), dp(6), dp(6), dp(6));
        box.setBackground(roundBg(0xFF262A35));
        android.widget.PopupWindow pw = new android.widget.PopupWindow(box, dp(230), ViewGroup.LayoutParams.WRAP_CONTENT, true);
        pw.setOutsideTouchable(true);                       // tap anywhere else to close it
        pw.setBackgroundDrawable(new android.graphics.drawable.ColorDrawable(Color.TRANSPARENT));
        pw.setElevation(dp(8));
        TextView head = new TextView(this);
        head.setText(s.label != null ? s.label : s.name);
        head.setTextColor(LANE_COLORS[lane % LANE_COLORS.length]);
        head.setTextSize(15);
        head.setTypeface(Typeface.DEFAULT_BOLD);
        head.setPadding(dp(10), dp(6), dp(10), dp(6));
        box.addView(head);
        box.addView(menuItem(s.muted ? "🔊  Unmute" : "🔇  Mute", () -> { s.muted = !s.muted; changed(); }, pw));
        box.addView(menuItem(s.solo ? "◎  Unsolo" : "◉  Solo (only soloed tracks play)", () -> { s.solo = !s.solo; changed(); }, pw));
        box.addView(menuItem("🎚  Volume & effects", () -> openTrackFx(lane), pw));
        box.addView(menuItem("✎  Rename", () -> renameTrack(s), pw));
        box.addView(menuItem("🗑  Delete track", () -> confirmDeleteTrack(lane), pw));
        box.measure(View.MeasureSpec.makeMeasureSpec(dp(230), View.MeasureSpec.EXACTLY), View.MeasureSpec.UNSPECIFIED);
        int hgt = box.getMeasuredHeight();
        int screenH = getResources().getDisplayMetrics().heightPixels;
        int y = (int) Math.min(rawY, screenH - hgt - dp(16));
        pw.showAtLocation(lanes, Gravity.NO_GRAVITY, (int) rawX + dp(8), Math.max(dp(16), y));
    }

    private View menuItem(String text, Runnable r, android.widget.PopupWindow pw) {
        TextView t = new TextView(this);
        t.setText(text);
        t.setTextColor(TEXT);
        t.setTextSize(16);
        t.setPadding(dp(10), dp(12), dp(10), dp(12));
        t.setBackground(roundBg(0x00000000));
        t.setOnClickListener(v -> { pw.dismiss(); r.run(); });
        return t;
    }

    private void confirmDeleteTrack(int lane) {
        Source s = sources.get(lane);
        new android.app.AlertDialog.Builder(this)
                .setTitle("Delete " + (s.label != null ? s.label : s.name) + "?")
                .setMessage("The track, its clips on the lanes and its recording are deleted. This can't be undone.")
                .setPositiveButton("Delete", (d, w) -> {
                    if (playing) stop();
                    synchronized (items) {
                        java.util.Iterator<Item> it = items.iterator();
                        while (it.hasNext()) { Item x = it.next(); if (x.lane == lane) it.remove(); else if (x.lane > lane) x.lane--; }
                        sources.remove(lane);
                    }
                    if (s.uri != null) Store.delete(this, s.uri);
                    undo.clear(); redo.clear();      // lane numbers changed: older undo steps no longer fit
                    sel.clear();
                    changed();
                    emptyImport.setVisibility(sources.isEmpty() ? View.VISIBLE : View.GONE);
                })
                .setNegativeButton("Cancel", null)
                .show();
    }

    private void renameTrack(Source s) {
        android.widget.EditText in = new android.widget.EditText(this);
        in.setInputType(android.text.InputType.TYPE_CLASS_TEXT | android.text.InputType.TYPE_TEXT_FLAG_CAP_WORDS);
        in.setText(s.label != null ? s.label : "");
        in.setHint(s.name.split(" · ", 2)[0]);
        new android.app.AlertDialog.Builder(this)
                .setTitle("Name this track")
                .setMessage("Its recording stays the same; this is just what the lane is called. Leave it empty for the original name.")
                .setView(in)
                .setPositiveButton("OK", (d, w) -> {
                    String v = in.getText().toString().trim();
                    s.label = v.isEmpty() ? null : v;
                    changed();
                })
                .setNegativeButton("Cancel", null)
                .show();
    }

    private static String dbText(double db) {
        if (db <= -100) return "silent";
        if (Math.abs(db) < 0.01) return "0 dB";
        return String.format(Locale.US, "%+.1f dB", db);
    }

    // ---- the FM-1: import new parts, put an import back ----------------------------------------------

    private void fm1Menu() {
        if (playing || (take != null && take.isRunning())) return;
        if (importer != null && importer.isRunning()) { importer.stop(); return; }
        new android.app.AlertDialog.Builder(this)
                .setTitle("FM-1")
                .setItems(new String[]{"Import from FM-1 (new lanes)", "Put an import back on the FM-1…",
                        "🎲  Random sounds on every track", "Hi-hat for timing…", "Click (metronome)…"}, (d, w) -> {
                    if (w == 0) startImport();
                    else if (w == 1) pickImportToPutBack();
                    else if (w == 2) randomSounds();
                    else if (w == 3) hiHatMenu();
                    else clickMenu();
                })
                .show();
    }

    /** Runs a job on the FM-1 through its add-on, off the main thread; done gets the result on the main thread. */
    private void jam(String doing, Jam job, java.util.function.Consumer<String> done) {
        info.setText(doing);
        worker.execute(() -> {
            try {
                com.atlas.fm1station.addons.Addon a = com.atlas.fm1station.addons.Addons.detect(this);
                if (!a.canJam()) throw new IllegalStateException("not available for " + a.name() + " yet");
                String r = job.run(a);
                ui.post(() -> done.accept(r));
            } catch (Exception e) {
                ui.post(() -> info.setText("Couldn't reach the FM-1: " + e.getMessage() + ". Is it plugged in?"));
            }
        });
    }

    private interface Jam { String run(com.atlas.fm1station.addons.Addon a) throws Exception; }

    private void randomSounds() {
        jam("Picking random sounds…", a -> a.randomSounds(this), r -> {
            info.setText("New sounds on the FM-1.");
            new android.app.AlertDialog.Builder(this)
                    .setTitle("🎲 Your sounds")
                    .setMessage(r + "\n\nYour notes are untouched; only the sounds changed.")
                    .setPositiveButton("Keep these", null)
                    .setNeutralButton("Roll again", (d, w) -> randomSounds())
                    .show();
        });
    }

    private void hiHatMenu() {
        new android.app.AlertDialog.Builder(this)
                .setTitle("Hi-hat for timing")
                .setMessage("Adds a closed hi-hat to the FM-1's drum pattern, on top of what's there. It's part of the beat, so it will be in your imports too."
                        + " For a click that's never recorded, use Click (metronome) instead.")
                .setItems(new String[]{"On every beat (quarter notes)", "On every 8th note", "Take every hi-hat off"}, (d, w) -> {
                    int every = w == 0 ? 1 : w == 1 ? 2 : 0;
                    jam(every == 0 ? "Taking the hi-hat off…" : "Putting the hi-hat on…", a -> { a.hiHat(this, every); return ""; },
                            r -> info.setText(every == 0 ? "Hi-hat taken off the drum pattern." : "Hi-hat on. Press PLAY on the FM-1 to hear it."));
                })
                .show();
    }

    private void clickMenu() {
        jam("Reading the FM-1's click…", a -> String.valueOf(a.click(this)), r -> {
            int now = Integer.parseInt(r);
            String[] opts = {"Off", "Only while recording on the FM-1 (best)", "Always on"};
            new android.app.AlertDialog.Builder(this)
                    .setTitle("The FM-1's click")
                    .setSingleChoiceItems(opts, now, (d, w) -> {
                        d.dismiss();
                        jam("Setting the click…", a -> { a.click(this, w); return ""; }, x -> info.setText(
                                w == 0 ? "Click off." : w == 1 ? "Click on while you record on the FM-1 (and during its count-in). It isn't recorded into your notes."
                                        : "Click always on. Turn it back to 'only while recording' before importing, or it will be in your clips."));
                    })
                    .setNegativeButton("Cancel", null)
                    .show();
            info.setText("");
        });
    }

    private void startImport() {
        if (playing || (take != null && take.isRunning()) || (importer != null && importer.isRunning())) return;
        new android.app.AlertDialog.Builder(this)
                .setTitle("Import from FM-1")
                .setMessage("The app keeps a copy of the FM-1 (so this version can be put back later), then plays it once per track,"
                        + " twice round each loop, with only that track on. Leave the FM-1 alone until it's done."
                        + " The new parts arrive as new lanes at the white line.")
                .setPositiveButton("Import", (d, w) -> {
                    save();
                    fm1Btn.setText("■");
                    emptyImport.setEnabled(false);
                    importer = new FM1Import(this, tune, sources.isEmpty() ? 0 : bpm, worker, new FM1Import.Ui() {
                        @Override public void say(String s) { ui.post(() -> info.setText(s)); }

                        @Override public void finished(boolean ok) {
                            ui.post(() -> {
                                fm1Btn.setText("⋯");
                                emptyImport.setEnabled(true);
                                if (ok) reload();
                            });
                        }
                    });
                    importer.start();
                })
                .setNegativeButton("Cancel", null)
                .show();
    }

    /** Reads the song's clips again (new lanes join; everything placed stays where it was). */
    private void reload() {
        final String msg = info.getText().toString();
        synchronized (items) { items.clear(); sources.clear(); }
        sel.clear();
        selected = null;
        worker.execute(() -> {
            load();
            ui.post(() -> { info.setText(msg); updateButtons(); save(); });
        });
    }

    private void pickImportToPutBack() {
        List<Store.Item> files = Store.songFiles(this, tune);
        if (files.isEmpty()) { info.setText("No FM-1 copies kept for this song yet: they're made when you import."); return; }
        String[] names = new String[files.size()];
        java.text.SimpleDateFormat df = new java.text.SimpleDateFormat("EEE d MMM yyyy, h:mm a", Locale.US);
        for (int i = 0; i < names.length; i++)
            names[i] = files.get(i).name.replaceAll("\\.json$", "") + "  (" + df.format(new java.util.Date(files.get(i).modified * 1000)) + ")";
        new android.app.AlertDialog.Builder(this)
                .setTitle("Put which one back on the FM-1?")
                .setItems(names, (d, w) -> confirmPutBack(files.get(w)))
                .show();
    }

    private void confirmPutBack(Store.Item f) {
        String n = f.name.replaceAll("\\.json$", "");
        new android.app.AlertDialog.Builder(this)
                .setTitle("Put " + n + " on the FM-1?")
                .setMessage("This replaces everything on the FM-1 with how it was at " + n + ". Stop the FM-1 first."
                        + " Save anything on it you want to keep by importing it first.")
                .setPositiveButton("Put it back", (d, w) -> {
                    info.setText("Putting " + n + " on the FM-1…");
                    worker.execute(() -> {
                        try {
                            com.atlas.fm1station.addons.Addon a = com.atlas.fm1station.addons.Addons.detect(this);
                            if (!a.canSaveSongs()) throw new IllegalStateException("the app couldn't talk to the FM-1 (" + a.name() + ")");
                            a.putSong(this, new JSONObject(Store.readText(this, f.uri)), (x, y) -> { });
                            ui.post(() -> info.setText(n + " is back on the FM-1."));
                        } catch (Exception e) {
                            ui.post(() -> info.setText("Couldn't put it back: " + e.getMessage()));
                        }
                    });
                })
                .setNegativeButton("Cancel", null)
                .show();
    }

    // ---- singing ------------------------------------------------------------------------------------

    private static final int MIC_PERM = 41;
    private Runnable afterMic;

    private void withMic(Runnable r) {
        if (checkSelfPermission(android.Manifest.permission.RECORD_AUDIO) == android.content.pm.PackageManager.PERMISSION_GRANTED) { r.run(); return; }
        afterMic = r;
        requestPermissions(new String[]{android.Manifest.permission.RECORD_AUDIO}, MIC_PERM);
    }

    @Override public void onRequestPermissionsResult(int code, String[] perms, int[] res) {
        if (code == MIC_PERM && res.length > 0 && res[0] == android.content.pm.PackageManager.PERMISSION_GRANTED && afterMic != null) afterMic.run();
        else if (code == MIC_PERM) info.setText("The app needs the microphone to record your voice.");
        afterMic = null;
    }

    private void askSing() {
        if (sources.isEmpty() || playing) return;
        String key = VocalTake.outputKey(this);
        Long c = VocalTake.correction(this, key);
        String where = VocalTake.outputName(key);
        android.app.AlertDialog.Builder b = new android.app.AlertDialog.Builder(this);
        if (c == null) {
            b.setTitle("First, a timing check")
             .setMessage("Listening on " + where + ". You'll hear 12 clicks: clap along with them (or say \"ta\"). "
                     + "It measures the delay of these headphones once, so your singing lands in time. Clap firmly; stay near the phone.")
             .setPositiveButton("Start the check", (d, w) -> withMic(() -> runCheck(key)))
             .setNegativeButton("Cancel", null);
        } else {
            b.setTitle("Sing")
             .setMessage("Listening on " + where + ". One bar of clicks counts you in, then the song plays from the white line"
                     + " while the phone's microphone records. Tap Stop when you're done.")
             .setPositiveButton("Start", (d, w) -> withMic(() -> runSing(key, c)))
             .setNeutralButton("Redo timing check", (d, w) -> withMic(() -> runCheck(key)))
             .setNegativeButton("Cancel", null);
        }
        b.show();
    }

    private void runCheck(String key) {
        final VocalTake t = new VocalTake(this, rate);
        take = t;
        singBtn.setText("■ Stop");
        info.setText("Clap along with the clicks…");
        final long lead = rate / 2;
        long beat = Math.round(rate * 60.0 / VocalTake.CHECK_BPM);
        worker.execute(() -> {
            t.run(VocalTake.clicks(rate, VocalTake.CHECK_BPM, VocalTake.CHECK_CLICKS, lead), 0,
                    lead + beat * VocalTake.CHECK_CLICKS + rate, 0, null);
            Long ns = t.error == null ? t.measureCheck(lead) : null;
            ui.post(() -> {
                singBtn.setText("🎤 Sing");
                if (t.error != null) info.setText("The check didn't work: " + t.error);
                else if (ns == null) info.setText("Couldn't hear enough claps. Try again, clapping firmly near the phone.");
                else {
                    VocalTake.saveCorrection(this, key, ns);
                    info.setText(String.format(Locale.US, "Timing check done: %s is %d ms behind. Tap Sing to record.",
                            VocalTake.outputName(key), Math.round(ns / 1e6)));
                }
            });
        });
    }

    private void runSing(String key, long correctionNs) {
        final VocalTake t = new VocalTake(this, rate);
        take = t;
        singBtn.setText("■ Stop");
        final double fpb = framesPerBeat();
        final long startFrame = Math.round(playFrom * fpb);
        final long lead = Math.round(4 * fpb);                   // a bar of clicks to count in
        final VocalTake.Source clicks = VocalTake.clicks(rate, bpm, 4, 0);
        final List<Item> snap0 = new ArrayList<>();
        final float[] tmp = new float[2048 * 2];
        VocalTake.Source src = (frame, out, n) -> {
            if (frame < lead) clicks.mix(frame, out, n);
            long song = frame - lead + startFrame;
            if (song + n > startFrame) {
                java.util.Arrays.fill(tmp, 0, n * 2, 0);
                mix(song, tmp, n, snap0);
                for (int i = 0; i < n; i++) if (song + i >= startFrame) { out[2 * i] += tmp[2 * i]; out[2 * i + 1] += tmp[2 * i + 1]; }
            }
        };
        final long songEnd = Math.round(songBeats() * fpb);
        final long max = lead + Math.max(0, songEnd - startFrame) + rate * 2;
        worker.execute(() -> {
            final long[] lastUi = {0};
            t.run(src, 0, max, correctionNs, pk -> {
                long now = System.currentTimeMillis();
                if (now - lastUi[0] < 150) return;
                lastUi[0] = now;
                int bars = (int) Math.min(12, pk * 24);
                StringBuilder m = new StringBuilder("Recording · mic ");
                for (int i = 0; i < 12; i++) m.append(i < bars ? '▮' : '▯');
                ui.post(() -> info.setText(m.toString()));
            });
            if (t.error != null || t.mic == null) {
                ui.post(() -> { singBtn.setText("🎤 Sing"); info.setText("The take didn't work: " + t.error); });
                return;
            }
            // where the take sits in the song; drop what was sung during the count-in
            long at = t.micStartsAtPlayFrame - lead + startFrame;
            int skip = (int) Math.max(0, startFrame - at);
            float[] v = skip >= t.mic.length ? new float[0] : java.util.Arrays.copyOfRange(t.mic, skip, t.mic.length);
            long vStart = at + skip;
            try {
                if (v.length < rate / 2) throw new IllegalStateException("too short");
                int num = 1;
                for (Source s : sources) if (s.name.startsWith("Vocal")) num++;
                String name = "Vocal " + num;
                File f = new File(getCacheDir(), "vocal.wav");
                writeMonoWav(f, v, rate);
                android.net.Uri saved = Store.saveRecording(this, String.format(Locale.US, "%s · %s BPM", name, fmt(bpm)), f, Store.tuneDir(Store.REC_DIR, tune));
                f.delete();
                Source s = new Source();
                s.name = name; s.l = v; s.r = v; s.beats = v.length / fpb; s.uri = saved;
                Item x = new Item();
                x.start = vStart / fpb; x.offset = 0; x.length = s.beats;
                synchronized (items) {
                    sources.add(s);
                    x.lane = sources.size() - 1;
                    items.add(x);
                }
                ui.post(() -> {
                    singBtn.setText("🎤 Sing");
                    sel.clear();
                    sel.add(x);
                    info.setText(name + " added on its own lane. Play it back from the top; Snap: off lets you nudge it freely.");
                    changed();
                });
            } catch (Exception e) {
                ui.post(() -> { singBtn.setText("🎤 Sing"); info.setText("Couldn't keep the take: " + e.getMessage()); });
            }
        });
    }

    private static void writeMonoWav(File f, float[] v, int rate) throws java.io.IOException {
        try (java.io.DataOutputStream o = new java.io.DataOutputStream(new java.io.BufferedOutputStream(new FileOutputStream(f)))) {
            int data = v.length * 2;
            o.writeBytes("RIFF"); o.writeInt(Integer.reverseBytes(36 + data)); o.writeBytes("WAVEfmt ");
            o.writeInt(Integer.reverseBytes(16)); o.writeShort(Short.reverseBytes((short) 1)); o.writeShort(Short.reverseBytes((short) 1));
            o.writeInt(Integer.reverseBytes(rate)); o.writeInt(Integer.reverseBytes(rate * 2));
            o.writeShort(Short.reverseBytes((short) 2)); o.writeShort(Short.reverseBytes((short) 16));
            o.writeBytes("data"); o.writeInt(Integer.reverseBytes(data));
            for (float x : v) o.writeShort(Short.reverseBytes((short) Math.round(Math.max(-1f, Math.min(1f, x)) * 32767)));
        }
    }

    // ---- the lanes view -----------------------------------------------------------------------------

    private final class LanesView extends View {
        final float labelW = dp(92), rulerH = dp(28), laneH = dp(64), edge = dp(22);
        float pxPerBeat = dp(36);
        double scrollBeats = 0;
        float scrollY = 0;

        float yOf(int lane) { return rulerH + lane * laneH - scrollY; }

        int laneAt(float y) { return (int) Math.floor((y - rulerH + scrollY) / laneH); }

        final float barH = dp(22);                     // the scroll bars' thickness

        float maxScrollY() { return Math.max(0, rulerH + sources.size() * laneH + dp(8) + barH - getHeight()); }

        /** How far right the song reaches, in beats, with room to keep going. */
        double contentBeats() {
            double visible = (getWidth() - labelW - barH) / pxPerBeat;
            return Math.max(songBeats() + 16, scrollBeats + visible);
        }

        double visibleBeats() { return (getWidth() - labelW - barH) / pxPerBeat; }

        /** The sideways bar's thumb: {left, right} in pixels. */
        float[] hThumb() {
            float x0 = labelW, x1 = getWidth() - barH;
            double total = contentBeats(), vis = visibleBeats();
            float w = (float) Math.max(dp(40), (x1 - x0) * Math.min(1, vis / total));
            float left = (float) (x0 + (x1 - x0 - w) * (total <= vis ? 0 : scrollBeats / (total - vis)));
            return new float[]{left, left + w};
        }

        /** The up-down bar's thumb: {top, bottom}, or null when every lane fits. */
        float[] vThumb() {
            float max = maxScrollY();
            if (max <= 0) return null;
            float y0 = rulerH, y1 = getHeight() - barH;
            float content = rulerH + sources.size() * laneH + dp(8) + barH;
            float hgt = Math.max(dp(40), (y1 - y0) * (getHeight() / content));
            float top = y0 + (y1 - y0 - hgt) * (scrollY / max);
            return new float[]{top, top + hgt};
        }
        final Paint p = new Paint(Paint.ANTI_ALIAS_FLAG);

        // touch state
        private static final int NONE = 0, MOVE = 1, LEFT = 2, RIGHT = 3, PAN = 4, RULER = 5, TWO = 6, HBAR = 7, VBAR = 8, EMPTY = 9;
        private float thumbGrab;
        private boolean remembered;
        private int mode = NONE;
        private Item touched;
        private float downX, downY;
        private double origStart, origOffset, origLength, origScroll;
        private float origScrollY, origPx, dist0, midX0, midY0;
        private double anchorBeat;
        private boolean dragged, longFired;
        private final java.util.Map<Item, Double> groupStarts = new java.util.HashMap<>();
        private final Runnable longPress = () -> {
            if (dragged || mode == TWO || mode == RULER || mode == NONE) return;
            longFired = true;
            performHapticFeedback(android.view.HapticFeedbackConstants.LONG_PRESS);
            if (downX < labelW) {
                longFired = false;                         // holding a name does nothing special (it scrolls)
                return;
            } else if (touched != null && mode == MOVE) {  // hold a clip: add it to / take it from the selection
                if (!sel.remove(touched)) sel.add(touched);
            }
            changed();
        };

        LanesView(Context c) {
            super(c);
            setBackgroundColor(0xFF161920);
        }

        float xOf(double beat) { return labelW + (float) ((beat - scrollBeats) * pxPerBeat); }

        double beatOf(float x) { return scrollBeats + (x - labelW) / pxPerBeat; }

        /** Puts the lane's whole recording at the tapped spot (snapped down to the grid), cut short before the next clip. */
        void dropAt(int lane, double beat) {
            if (lane < 0 || lane >= sources.size() || beat < 0) return;
            double start = snap > 0 ? Math.floor(beat / snap) * snap : beat;
            double len = sources.get(lane).beats, next = Double.MAX_VALUE;
            synchronized (items) {
                for (Item y : items) {
                    if (y.lane != lane) continue;
                    if (y.start <= start + 1e-6 && y.start + y.length > start + 1e-6) start = y.start + y.length;   // snapped into a clip: just after it
                }
                for (Item y : items) if (y.lane == lane && y.start > start + 1e-6) next = Math.min(next, y.start);
            }
            len = Math.min(len, next - start);
            if (len < minLen() - 1e-6) return;
            remember();
            Item x = new Item();
            x.lane = lane; x.start = start; x.offset = 0; x.length = len;
            synchronized (items) { items.add(x); }
            performHapticFeedback(android.view.HapticFeedbackConstants.VIRTUAL_KEY);
        }

        double snapTo(double b) { return snap <= 0 ? b : Math.round(b / snap) * snap; }

        double minLen() { return snap > 0 ? snap : 0.05; }

        void reveal(Item x) {
            double visible = (getWidth() - labelW) / pxPerBeat;
            if (x.start + x.length > scrollBeats + visible) scrollBeats = Math.max(0, x.start + x.length - visible + 1);
        }

        void followPlayhead() {
            double visible = (getWidth() - labelW) / pxPerBeat;
            if (playing && (playBeat > scrollBeats + visible * 0.85 || playBeat < scrollBeats)) scrollBeats = Math.max(0, playBeat - visible * 0.15);
        }

        @Override protected void onDraw(Canvas c) {
            int w = getWidth(), h = getHeight();
            double first = Math.floor(scrollBeats), last = beatOf(w);
            // grid
            for (double b = first; b <= last; b += 1) {
                if (b < 0) continue;
                float x = xOf(b);
                if (x < labelW) continue;
                boolean bar = Math.round(b) % 4 == 0;
                p.setColor(bar ? 0xFF3A4050 : 0xFF242833);
                p.setStrokeWidth(bar ? dp(2) : dp(1));
                c.drawLine(x, rulerH, x, h, p);
            }
            c.save();
            c.clipRect(0, rulerH, w, h);
            // lanes
            for (int i = 0; i < sources.size(); i++) {
                float y = yOf(i);
                p.setColor(0xFF242833);
                p.setStrokeWidth(dp(1));
                c.drawLine(0, y + laneH, w, y + laneH, p);
            }
            boolean anySolo = false;
            for (Source so : sources) if (so.solo) anySolo = true;
            // clips
            for (Item x : items) {
                Source s = sources.get(x.lane);
                int col = (s.muted || (anySolo && !s.solo)) ? 0xFF555A66 : LANE_COLORS[x.lane % LANE_COLORS.length];
                float top = yOf(x.lane) + dp(5), bot = top + laneH - dp(10);
                float l = Math.max(labelW, xOf(x.start)), r = xOf(x.start + x.length);
                if (r <= labelW || l >= w) continue;
                RectF rc = new RectF(l + dp(1), top, r - dp(1), bot);
                p.setStyle(Paint.Style.FILL);
                boolean on = sel.contains(x);
                p.setColor((col & 0x00FFFFFF) | (on ? 0xEE000000 : 0x88000000));
                c.drawRoundRect(rc, dp(6), dp(6), p);
                // waveform, repeating where the clip is longer than the recording
                p.setColor(on ? 0xFF111318 : 0xCC111318);
                p.setStrokeWidth(dp(1));
                float mid = (top + bot) / 2, amp = (bot - top) / 2 - dp(4);
                double fpb = framesPerBeat();
                for (float px = rc.left; px < rc.right; px += 2) {
                    double beat = beatOf(px) - x.start + x.offset;
                    int n = s.l.length;
                    int k0 = (int) (((long) (beat * fpb) % n + n) % n);
                    int span = (int) Math.max(1, fpb / pxPerBeat * 2);
                    float pk = 0;
                    for (int k = k0; k < k0 + span; k += 8) { float a = Math.abs(s.l[k % n]); if (a > pk) pk = a; }
                    pk = Math.min(1f, pk * 1.5f);
                    c.drawLine(px, mid - pk * amp, px, mid + pk * amp, p);
                }
                // where the recording repeats
                p.setColor(0x66111318);
                for (double b = s.beats - x.offset % s.beats; b < x.length - 1e-9; b += s.beats) {
                    if (b <= 1e-9) continue;
                    float xx = xOf(x.start + b);
                    if (xx > labelW) c.drawLine(xx, top + dp(2), xx, bot - dp(2), p);
                }
                if (on && sel.size() > 1) {   // part of a group: a white outline
                    p.setStyle(Paint.Style.STROKE);
                    p.setStrokeWidth(dp(2));
                    p.setColor(TEXT);
                    c.drawRoundRect(rc, dp(6), dp(6), p);
                    p.setStyle(Paint.Style.FILL);
                }
                if (x == selected) {   // end handles
                    p.setColor(TEXT);
                    c.drawRoundRect(new RectF(rc.left, top + dp(10), rc.left + dp(6), bot - dp(10)), dp(3), dp(3), p);
                    c.drawRoundRect(new RectF(rc.right - dp(6), top + dp(10), rc.right, bot - dp(10)), dp(3), dp(3), p);
                }
            }
            // labels column
            p.setStyle(Paint.Style.FILL);
            p.setColor(0xFF161920);
            c.drawRect(0, 0, labelW, h, p);
            p.setTextSize(dp(13));
            for (int i = 0; i < sources.size(); i++) {
                float y = yOf(i);
                Source src = sources.get(i);
                boolean quiet = src.muted || (anySolo && !src.solo);       // not heard: the whole lane greys out
                String[] parts = src.name.split(" · ", 2);
                String top = src.label != null ? src.label : parts[0];
                String sub = src.label != null ? src.name : (parts.length > 1 ? parts[1] : null);
                float iconW = (src.muted || src.solo) ? dp(18) : 0;
                p.setColor(quiet ? 0xFF555A66 : LANE_COLORS[i % LANE_COLORS.length]);
                p.setTextSize(dp(13));
                String t1 = top;
                while (t1.length() > 1 && p.measureText(t1) > labelW - dp(10) - iconW) t1 = t1.substring(0, t1.length() - 1);
                c.drawText(t1, dp(6), y + laneH / 2 - (sub != null ? dp(2) : -dp(5)), p);
                if (sub != null) {
                    p.setColor(quiet ? 0xFF444955 : DIM);
                    p.setTextSize(dp(11));
                    String t2 = sub;
                    while (t2.length() > 1 && p.measureText(t2) > labelW - dp(10)) t2 = t2.substring(0, t2.length() - 1);
                    c.drawText(t2, dp(6), y + laneH / 2 + dp(14), p);
                    p.setTextSize(dp(13));
                }
                float ix = labelW - dp(16), iy = y + dp(12);
                if (src.muted) drawMutedIcon(c, ix, iy);
                else if (src.solo) {
                    p.setColor(0xFFF2D541);
                    c.drawCircle(ix, iy, dp(7), p);
                    p.setColor(Color.BLACK);
                    p.setTextSize(dp(10));
                    p.setTypeface(Typeface.DEFAULT_BOLD);
                    c.drawText("S", ix - p.measureText("S") / 2, iy + dp(4), p);
                    p.setTypeface(Typeface.DEFAULT);
                    p.setTextSize(dp(13));
                }
            }
            c.restore();
            // ruler with bar numbers, on top
            p.setStyle(Paint.Style.FILL);
            p.setColor(0xFF1C1F26);
            c.drawRect(0, 0, w, rulerH, p);
            p.setTextSize(dp(12));
            for (double b = Math.max(0, Math.floor(scrollBeats / 4) * 4); b <= last; b += 4) {
                float x = xOf(b);
                if (x < labelW - dp(2)) continue;
                p.setColor(DIM);
                c.drawText(String.valueOf(Math.round(b) / 4 + 1), x + dp(3), rulerH - dp(9), p);
            }
            if (looping) {
                double[] r = loopRange();
                float a = Math.max(labelW, xOf(r[0])), b = xOf(r[1]);
                if (b > a) {
                    p.setColor(0x553DD68C);
                    c.drawRect(a, dp(3), b, rulerH - dp(3), p);
                }
            }
            p.setColor(DIM);
            p.setTextSize(dp(10));
            c.drawText("bar", dp(6), rulerH - dp(9), p);
            // scroll bars
            p.setStyle(Paint.Style.FILL);
            p.setColor(0xFF1C1F26);
            c.drawRect(labelW, h - barH, w, h, p);
            float[] ht = hThumb();
            p.setColor(mode == HBAR ? ACCENT : 0xFF5A6070);
            c.drawRoundRect(new RectF(ht[0], h - barH + dp(5), ht[1], h - dp(5)), dp(6), dp(6), p);
            float[] vt = vThumb();
            if (vt != null) {
                p.setColor(0xFF1C1F26);
                c.drawRect(w - barH, rulerH, w, h - barH, p);
                p.setColor(mode == VBAR ? ACCENT : 0xFF5A6070);
                c.drawRoundRect(new RectF(w - barH + dp(5), vt[0], w - dp(5), vt[1]), dp(6), dp(6), p);
            }
            // playhead
            double ph = playing ? playBeat : playFrom;
            float px = xOf(ph);
            if (px >= labelW) {
                p.setColor(playing ? 0xFFFFFFFF : 0xAAFFFFFF);
                p.setStrokeWidth(dp(2));
                c.drawLine(px, 0, px, h, p);
            }
        }

        /** A small speaker with a line through it. */
        private void drawMutedIcon(Canvas c, float cx, float cy) {
            p.setColor(0xFFE5484D);
            p.setStyle(Paint.Style.FILL);
            android.graphics.Path sp = new android.graphics.Path();
            sp.moveTo(cx - dp(7), cy - dp(3)); sp.lineTo(cx - dp(4), cy - dp(3)); sp.lineTo(cx, cy - dp(7));
            sp.lineTo(cx, cy + dp(7)); sp.lineTo(cx - dp(4), cy + dp(3)); sp.lineTo(cx - dp(7), cy + dp(3)); sp.close();
            c.drawPath(sp, p);
            p.setStrokeWidth(dp(2));
            c.drawLine(cx - dp(8), cy + dp(7), cx + dp(7), cy - dp(7), p);
        }

        private void scrollToThumbX(float x) {
            float x0 = labelW, x1 = getWidth() - barH;
            float[] t = hThumb();
            float w = t[1] - t[0];
            double total = contentBeats(), vis = visibleBeats();
            double f = Math.max(0, Math.min(1, (x - thumbGrab - x0) / Math.max(1, x1 - x0 - w)));
            scrollBeats = Math.max(0, f * Math.max(0, total - vis));
            invalidate();
        }

        private void scrollToThumbY(float y) {
            float[] t = vThumb();
            if (t == null) return;
            float y0 = rulerH, y1 = getHeight() - barH, hgt = t[1] - t[0];
            float f = Math.max(0, Math.min(1, (y - thumbGrab - y0) / Math.max(1, y1 - y0 - hgt)));
            scrollY = f * maxScrollY();
            invalidate();
        }

        @Override public boolean onTouchEvent(MotionEvent e) {
            float x = e.getX(), y = e.getY();
            switch (e.getActionMasked()) {
                case MotionEvent.ACTION_DOWN: {
                    downX = x; downY = y; dragged = false; touched = null; longFired = false; remembered = false;
                    removeCallbacks(longPress);
                    origScroll = scrollBeats;
                    origScrollY = scrollY;
                    getParent().requestDisallowInterceptTouchEvent(true);
                    if (y < rulerH) { mode = RULER; return true; }
                    if (y > getHeight() - barH && x > labelW) {           // the sideways scroll bar
                        float[] t = hThumb();
                        mode = HBAR;
                        thumbGrab = (x >= t[0] && x <= t[1]) ? x - t[0] : (t[1] - t[0]) / 2;
                        scrollToThumbX(x);
                        return true;
                    }
                    if (x > getWidth() - barH && vThumb() != null) {      // the up-down scroll bar
                        float[] t = vThumb();
                        mode = VBAR;
                        thumbGrab = (y >= t[0] && y <= t[1]) ? y - t[0] : (t[1] - t[0]) / 2;
                        scrollToThumbY(y);
                        return true;
                    }
                    int lane = laneAt(y);
                    double b = beatOf(x);
                    mode = PAN;
                    if (selected != null && selected.lane == lane) {   // a selected clip's ends come first
                        float l = xOf(selected.start), r = xOf(selected.start + selected.length);
                        if (Math.abs(x - l) < edge && x > labelW) { mode = LEFT; touched = selected; }
                        else if (Math.abs(x - r) < edge) { mode = RIGHT; touched = selected; }
                    }
                    if (mode == PAN && x > labelW) {
                        for (int i = items.size() - 1; i >= 0; i--) {
                            Item it = items.get(i);
                            if (it.lane == lane && b >= it.start && b < it.start + it.length) { touched = it; mode = MOVE; break; }
                        }
                    }
                    if (touched != null) { origStart = touched.start; origOffset = touched.offset; origLength = touched.length; }
                    if (mode == PAN && x > labelW) mode = EMPTY;               // empty space: a tap clears the selection; no scrolling
                    groupStarts.clear();
                    for (Item it : sel) groupStarts.put(it, it.start);
                    postDelayed(longPress, 450);
                    return true;
                }
                case MotionEvent.ACTION_POINTER_DOWN: {      // two fingers: zoom and scroll, never edit
                    removeCallbacks(longPress);
                    if (e.getPointerCount() != 2) return true;
                    if (touched != null && dragged) synchronized (items) {
                        touched.start = origStart; touched.offset = origOffset; touched.length = origLength;
                    }
                    touched = null;
                    mode = TWO;
                    dragged = true;
                    dist0 = Math.max(dp(20), Math.abs(e.getX(0) - e.getX(1)));
                    midX0 = (e.getX(0) + e.getX(1)) / 2;
                    midY0 = (e.getY(0) + e.getY(1)) / 2;
                    origPx = pxPerBeat;
                    origScrollY = scrollY;
                    anchorBeat = beatOf(midX0);
                    return true;
                }
                case MotionEvent.ACTION_MOVE: {
                    if (mode == TWO) {
                        if (e.getPointerCount() < 2) return true;
                        float dist = Math.max(dp(20), Math.abs(e.getX(0) - e.getX(1)));
                        float mx = (e.getX(0) + e.getX(1)) / 2, my = (e.getY(0) + e.getY(1)) / 2;
                        pxPerBeat = Math.max(dp(6), Math.min(dp(240), origPx * dist / dist0));
                        scrollBeats = Math.max(0, anchorBeat - (midX0 - labelW) / pxPerBeat);   // zoom only: no sliding
                        invalidate();
                        return true;
                    }
                    if (longFired) return true;
                    if (mode == HBAR) { scrollToThumbX(x); return true; }
                    if (mode == VBAR) { scrollToThumbY(y); return true; }
                    if (mode == EMPTY) return true;
                    if (Math.abs(x - downX) > dp(8) || Math.abs(y - downY) > dp(8)) { dragged = true; removeCallbacks(longPress); }
                    if (!dragged) return true;
                    double d = (x - downX) / pxPerBeat;
                    if (!remembered && (mode == MOVE || mode == LEFT || mode == RIGHT)) {
                        // the places before this drag, for Undo (taken from the starting values)
                        List<Item> before = copyItems();
                        if (touched != null) {
                            int k = items.indexOf(touched);
                            if (k >= 0) { before.get(k).start = origStart; before.get(k).offset = origOffset; before.get(k).length = origLength; }
                        }
                        for (java.util.Map.Entry<Item, Double> g : groupStarts.entrySet()) {
                            int k = items.indexOf(g.getKey());
                            if (k >= 0) before.get(k).start = g.getValue();
                        }
                        undo.push(before);
                        while (undo.size() > 60) undo.removeLast();
                        redo.clear();
                        remembered = true;
                    }
                    synchronized (items) {
                        if (mode == MOVE && sel.size() > 1 && sel.contains(touched)) {   // move the whole group together
                            double step = snapTo(d);
                            double minStart = Double.MAX_VALUE;
                            for (double v : groupStarts.values()) minStart = Math.min(minStart, v);
                            step = Math.max(step, -minStart);
                            for (Item it : sel) { Double o = groupStarts.get(it); if (o != null) it.start = o + step; }
                        }
                        else if (mode == MOVE) touched.start = Math.max(0, origStart + snapTo(d));   // moves by whole steps
                        else if (mode == LEFT) {
                            double ns = origStart + snapTo(d);
                            ns = Math.min(ns, origStart + origLength - minLen());
                            double moved = ns - origStart;
                            touched.start = ns;
                            touched.length = origLength - moved;
                            touched.offset = origOffset + moved;
                            if (touched.start < 0) { touched.offset -= touched.start; touched.length += touched.start; touched.start = 0; }
                        } else if (mode == RIGHT) {
                            double ne = origStart + origLength + snapTo(d);
                            touched.length = Math.max(minLen(), ne - origStart);
                        }
                    }
                    if (mode == RULER) scrollBeats = Math.max(0, origScroll - d);
                    if (mode == PAN) scrollY = Math.max(0, Math.min(maxScrollY(), origScrollY - (y - downY)));   // the names column
                    invalidate();
                    return true;
                }
                case MotionEvent.ACTION_UP: {
                    removeCallbacks(longPress);
                    if (mode == TWO || mode == HBAR || mode == VBAR) { mode = NONE; invalidate(); return true; }
                    if (longFired) { mode = NONE; return true; }
                    if (!dragged && mode == PAN && downX < labelW && downY > rulerH) {   // tap a name: its menu
                        int lane = laneAt(downY);
                        mode = NONE;
                        if (lane >= 0 && lane < sources.size()) trackMenu(lane, e.getRawX(), e.getRawY());
                        return true;
                    }
                    if (!dragged) {
                        if (mode == RULER) { playFrom = Math.max(0, snapTo(beatOf(x))); if (!playing) playBeat = playFrom; }
                        else if (mode == LEFT || mode == RIGHT) { /* tapped a handle: keep the selection */ }
                        else if (touched != null && sel.size() > 1) { if (!sel.remove(touched)) sel.add(touched); }  // group: tap toggles
                        else if (touched != null) { boolean was = sel.contains(touched); sel.clear(); if (!was) sel.add(touched); }
                        else if (mode == EMPTY && sel.isEmpty()) dropAt(laneAt(downY), beatOf(x));   // tap a gap: that lane's clip goes there
                        else sel.clear();
                    } else if (touched != null && mode != PAN && mode != RULER && !(sel.size() > 1 && sel.contains(touched))) {
                        sel.clear();
                        sel.add(touched);
                    }
                    mode = NONE;
                    changed();
                    return true;
                }
                case MotionEvent.ACTION_CANCEL:
                    removeCallbacks(longPress);
                    mode = NONE;
                    return true;
            }
            return true;
        }

        @Override protected void onMeasure(int wSpec, int hSpec) {
            super.onMeasure(wSpec, hSpec);
        }
    }

    // ---- small helpers ------------------------------------------------------------------------------

    private Button button(String label, int bg, int fg) {
        Button b = new Button(this);
        b.setText(label);
        b.setAllCaps(false);
        b.setTextColor(fg);
        b.setTextSize(14);
        GradientDrawable d = new GradientDrawable();
        d.setColor(bg);
        d.setCornerRadius(dp(10));
        b.setBackground(d);
        b.setPadding(dp(12), 0, dp(12), 0);
        return b;
    }

    private LinearLayout.LayoutParams btnLp() {
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, dp(44));
        lp.setMargins(dp(6), 0, 0, 0);
        return lp;
    }

    private static String fmt(double v) { return v == Math.rint(v) ? String.valueOf((long) v) : String.format(Locale.US, "%.2f", v); }

    private int dp(int v) { return Math.round(v * getResources().getDisplayMetrics().density); }
}
