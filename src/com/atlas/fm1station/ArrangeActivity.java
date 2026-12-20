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
    private Item selected;
    private LanesView lanes;
    private TextView info;
    private Button playBtn, snapBtn, copyBtn, delBtn;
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
        playBtn = button("▶ Play", ACCENT, Color.BLACK);
        playBtn.setOnClickListener(v -> { if (playing) stop(); else play(); });
        top.addView(playBtn, btnLp());
        snapBtn = button("Snap: beat", BTN, TEXT);
        snapBtn.setOnClickListener(v -> cycleSnap());
        top.addView(snapBtn, btnLp());
        Button help = button("?", BTN, ACCENT);
        help.setTextSize(20);
        help.setTypeface(Typeface.DEFAULT_BOLD);
        help.setOnClickListener(v -> GestureHelp.show(this));
        LinearLayout.LayoutParams hl = btnLp();
        hl.width = dp(48);
        top.addView(help, hl);
        root.addView(top);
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

        lanes = new LanesView(this);
        root.addView(lanes, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1));

        LinearLayout bottom = new LinearLayout(this);
        bottom.setGravity(Gravity.CENTER_VERTICAL);
        bottom.setPadding(0, dp(6), 0, 0);
        copyBtn = button("Copy after", BTN, TEXT);
        copyBtn.setOnClickListener(v -> copySelected());
        delBtn = button("Delete", BTN, TEXT);
        delBtn.setOnClickListener(v -> deleteSelected());
        Button addBtn = button("Back to start", BTN, TEXT);
        addBtn.setOnClickListener(v -> { playFrom = 0; playBeat = 0; lanes.scrollBeats = 0; lanes.invalidate(); });
        bottom.addView(copyBtn, btnLp());
        bottom.addView(delBtn, btnLp());
        bottom.addView(addBtn, btnLp());
        root.addView(bottom);
        setContentView(root);
        updateButtons();

        worker.execute(this::load);
    }

    @Override protected void onPause() {
        super.onPause();
        stop();
        save();
    }

    @Override protected void onDestroy() {
        super.onDestroy();
        worker.shutdown();
    }

    // ---- loading and saving -------------------------------------------------------------------------

    private static final Pattern BPM = Pattern.compile("· (\\d+(?:\\.\\d+)?) BPM");

    private void load() {
        String dir = Store.tuneDir(Store.REC_DIR, tune);
        List<Store.Item> clips = new ArrayList<>();
        for (Store.Item it : Store.tuneClips(this)) if (dir.equals(it.dir)) clips.add(it);
        Collections.sort(clips, (a, b) -> order(a.name) - order(b.name) != 0 ? order(a.name) - order(b.name) : a.name.compareTo(b.name));
        try {
            for (Store.Item it : clips) {
                Source s = new Source();
                String n = it.name.replaceAll("\\.wav$", "");
                Matcher m = BPM.matcher(n);
                if (m.find()) bpm = Double.parseDouble(m.group(1));
                s.name = n.replaceAll(" · [0-9.]+ BPM.*$", "");
                if (!readWav(it, s)) continue;
                sources.add(s);
            }
            for (Source s : sources) s.beats = Math.max(0.25, Math.round(s.l.length / framesPerBeat() * 4) / 4.0);
            if (!loadArrangement()) {
                for (int i = 0; i < sources.size(); i++) {
                    Item x = new Item();
                    x.lane = i; x.start = 0; x.offset = 0; x.length = sources.get(i).beats;
                    items.add(x);
                }
            }
            ui.post(() -> {
                info.setText(sources.isEmpty() ? "No clips in this tune." : String.format(Locale.US,
                        "%d lanes · %s BPM. Tap ? for how it works.",
                        sources.size(), fmt(bpm)));
                lanes.requestLayout();
                lanes.invalidate();
            });
        } catch (Exception e) {
            ui.post(() -> info.setText("Couldn't load the clips: " + e.getMessage()));
        }
    }

    /** Drums first, then Track 1, 2, 3, then anything else. */
    private static int order(String name) {
        if (name.startsWith("Drums")) return 0;
        for (int t = 1; t <= 3; t++) if (name.startsWith("Track " + t)) return t;
        return 9;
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

    private File arrangementFile() {
        File d = new File(getFilesDir(), "arrangements");
        d.mkdirs();
        return new File(d, tune.replaceAll("[^A-Za-z0-9 ._-]", "_") + ".json");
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
                    x.lane = k; x.length = sources.get(k).beats;
                    items.add(x);
                }
            }
            if (o.has("snap")) snap = o.getDouble("snap");
            ui.post(() -> snapBtn.setText("Snap: " + snapName()));
            return true;
        } catch (Exception e) {
            return false;
        }
    }

    private void save() {
        if (sources.isEmpty()) return;
        try {
            JSONObject o = new JSONObject();
            o.put("tune", tune);
            o.put("bpm", bpm);
            o.put("snap", snap);
            JSONArray ln = new JSONArray();
            for (Source s : sources) ln.put(s.name);
            o.put("lanes", ln);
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

    private void cycleSnap() {
        snap = snap == 4 ? 1 : snap == 1 ? 0.25 : 4;
        snapBtn.setText("Snap: " + snapName());
        save();
    }

    private String snapName() { return snap == 4 ? "bar" : snap == 1 ? "beat" : "¼ beat"; }

    private void copySelected() {
        if (selected == null) return;
        Item x = new Item();
        x.lane = selected.lane; x.offset = selected.offset; x.length = selected.length;
        x.start = selected.start + selected.length;
        synchronized (items) {
            pushRight(x.lane, x.start, x.length, null);
            items.add(x);
        }
        selected = x;
        lanes.reveal(x);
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
        if (selected == null) return;
        synchronized (items) { items.remove(selected); }
        selected = null;
        changed();
    }

    private void changed() {
        updateButtons();
        lanes.invalidate();
        save();
    }

    private void updateButtons() {
        copyBtn.setEnabled(selected != null);
        delBtn.setEnabled(selected != null);
        copyBtn.setAlpha(selected != null ? 1f : 0.4f);
        delBtn.setAlpha(selected != null ? 1f : 0.4f);
    }

    private double framesPerBeat() { return rate * 60.0 / bpm; }

    private double songBeats() {
        double end = 0;
        for (Item x : items) end = Math.max(end, x.start + x.length);
        return end;
    }

    // ---- playback -----------------------------------------------------------------------------------

    private void play() {
        if (sources.isEmpty() || songBeats() <= playFrom) { playFrom = 0; }
        playing = true;
        playBtn.setText("■ Stop");
        final double from = playFrom;
        player = new Thread(() -> render(from), "fm1-arrange");
        player.start();
        ui.post(tick);
    }

    private final Runnable tick = new Runnable() {
        @Override public void run() {
            lanes.followPlayhead();
            lanes.invalidate();
            if (playing) ui.postDelayed(this, 33);
            else playBtn.setText("▶ Play");
        }
    };

    private void stop() {
        playing = false;
        Thread t = player;
        if (t != null) try { t.join(500); } catch (InterruptedException ignored) { }
        player = null;
        if (playBtn != null) playBtn.setText("▶ Play");
    }

    private void render(double fromBeat) {
        int ch = 2, block = 1024;
        int min = AudioTrack.getMinBufferSize(rate, AudioFormat.CHANNEL_OUT_STEREO, AudioFormat.ENCODING_PCM_FLOAT);
        AudioTrack at = new AudioTrack.Builder()
                .setAudioAttributes(new AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_MEDIA)
                        .setContentType(AudioAttributes.CONTENT_TYPE_MUSIC).build())
                .setAudioFormat(new AudioFormat.Builder().setSampleRate(rate).setEncoding(AudioFormat.ENCODING_PCM_FLOAT)
                        .setChannelMask(AudioFormat.CHANNEL_OUT_STEREO).build())
                .setBufferSizeInBytes(Math.max(min, block * ch * 4 * 4))
                .setTransferMode(AudioTrack.MODE_STREAM).build();
        at.play();
        double fpb = framesPerBeat();
        long frame = Math.round(fromBeat * fpb);
        long end = Math.round(songBeats() * fpb);
        float[] out = new float[block * ch];
        List<Item> snapshot = new ArrayList<>();
        long written = 0;
        try {
            while (playing && frame < end) {
                synchronized (items) { snapshot.clear(); snapshot.addAll(items); }   // edits while playing are heard
                java.util.Arrays.fill(out, 0);
                for (Item x : snapshot) {
                    Source s = sources.get(x.lane);
                    long s0 = Math.round(x.start * fpb), s1 = Math.round((x.start + x.length) * fpb);
                    if (s1 <= frame || s0 >= frame + block) continue;
                    long off = Math.round(x.offset * fpb);
                    int n = s.l.length;
                    for (int i = 0; i < block; i++) {
                        long f = frame + i;
                        if (f < s0 || f >= s1) continue;
                        int k = (int) (((f - s0 + off) % n + n) % n);   // longer than the recording: it repeats
                        out[2 * i] += s.l[k];
                        out[2 * i + 1] += s.r[k];
                    }
                }
                for (int i = 0; i < out.length; i++) out[i] = Math.max(-1f, Math.min(1f, out[i]));
                at.write(out, 0, out.length, AudioTrack.WRITE_BLOCKING);
                frame += block;
                written += block;
                int head = at.getPlaybackHeadPosition();
                playBeat = fromBeat + head / fpb;
            }
            if (playing) {   // let the buffer play out
                long until = System.currentTimeMillis() + 1000;
                while (playing && at.getPlaybackHeadPosition() < written && System.currentTimeMillis() < until) {
                    playBeat = fromBeat + at.getPlaybackHeadPosition() / fpb;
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

    // ---- the lanes view -----------------------------------------------------------------------------

    private final class LanesView extends View {
        final float labelW = dp(92), rulerH = dp(28), laneH = dp(64), edge = dp(22);
        float pxPerBeat = dp(36);
        double scrollBeats = 0;
        float scrollY = 0;

        float yOf(int lane) { return rulerH + lane * laneH - scrollY; }

        int laneAt(float y) { return (int) Math.floor((y - rulerH + scrollY) / laneH); }

        float maxScrollY() { return Math.max(0, rulerH + sources.size() * laneH + dp(8) - getHeight()); }
        final Paint p = new Paint(Paint.ANTI_ALIAS_FLAG);

        // touch state
        private static final int NONE = 0, MOVE = 1, LEFT = 2, RIGHT = 3, PAN = 4, RULER = 5, TWO = 6;
        private int mode = NONE;
        private Item touched;
        private float downX, downY;
        private double origStart, origOffset, origLength, origScroll;
        private float origScrollY, origPx, dist0, midX0, midY0;
        private double anchorBeat;
        private boolean dragged;

        LanesView(Context c) {
            super(c);
            setBackgroundColor(0xFF161920);
        }

        float xOf(double beat) { return labelW + (float) ((beat - scrollBeats) * pxPerBeat); }

        double beatOf(float x) { return scrollBeats + (x - labelW) / pxPerBeat; }

        double snapTo(double b) { return Math.round(b / snap) * snap; }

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
            // clips
            for (Item x : items) {
                Source s = sources.get(x.lane);
                int col = LANE_COLORS[x.lane % LANE_COLORS.length];
                float top = yOf(x.lane) + dp(5), bot = top + laneH - dp(10);
                float l = Math.max(labelW, xOf(x.start)), r = xOf(x.start + x.length);
                if (r <= labelW || l >= w) continue;
                RectF rc = new RectF(l + dp(1), top, r - dp(1), bot);
                p.setStyle(Paint.Style.FILL);
                p.setColor((col & 0x00FFFFFF) | (x == selected ? 0xEE000000 : 0x88000000));
                c.drawRoundRect(rc, dp(6), dp(6), p);
                // waveform, repeating where the clip is longer than the recording
                p.setColor(x == selected ? 0xFF111318 : 0xCC111318);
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
                p.setColor(LANE_COLORS[i % LANE_COLORS.length]);
                String[] parts = sources.get(i).name.split(" · ", 2);
                c.drawText(parts[0], dp(6), y + laneH / 2 - (parts.length > 1 ? dp(2) : -dp(5)), p);
                if (parts.length > 1) {
                    p.setColor(DIM);
                    p.setTextSize(dp(11));
                    String sub = parts[1];
                    while (sub.length() > 1 && p.measureText(sub) > labelW - dp(10)) sub = sub.substring(0, sub.length() - 1);
                    c.drawText(sub, dp(6), y + laneH / 2 + dp(14), p);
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
            p.setColor(DIM);
            p.setTextSize(dp(10));
            c.drawText("bar", dp(6), rulerH - dp(9), p);
            // playhead
            double ph = playing ? playBeat : playFrom;
            float px = xOf(ph);
            if (px >= labelW) {
                p.setColor(playing ? 0xFFFFFFFF : 0xAAFFFFFF);
                p.setStrokeWidth(dp(2));
                c.drawLine(px, 0, px, h, p);
            }
        }

        @Override public boolean onTouchEvent(MotionEvent e) {
            float x = e.getX(), y = e.getY();
            switch (e.getActionMasked()) {
                case MotionEvent.ACTION_DOWN: {
                    downX = x; downY = y; dragged = false; touched = null;
                    origScroll = scrollBeats;
                    origScrollY = scrollY;
                    getParent().requestDisallowInterceptTouchEvent(true);
                    if (y < rulerH) { mode = RULER; return true; }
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
                    getParent().requestDisallowInterceptTouchEvent(true);
                    return true;
                }
                case MotionEvent.ACTION_POINTER_DOWN: {      // two fingers: zoom and scroll, never edit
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
                        scrollBeats = Math.max(0, anchorBeat - (mx - labelW) / pxPerBeat);
                        scrollY = Math.max(0, Math.min(maxScrollY(), origScrollY - (my - midY0)));
                        invalidate();
                        return true;
                    }
                    if (Math.abs(x - downX) > dp(8) || Math.abs(y - downY) > dp(8)) dragged = true;
                    if (!dragged) return true;
                    double d = (x - downX) / pxPerBeat;
                    synchronized (items) {
                        if (mode == MOVE) touched.start = Math.max(0, snapTo(origStart + d));
                        else if (mode == LEFT) {
                            double ns = snapTo(origStart + d);
                            ns = Math.min(ns, origStart + origLength - snap);
                            double moved = ns - origStart;
                            touched.start = ns;
                            touched.length = origLength - moved;
                            touched.offset = origOffset + moved;
                            if (touched.start < 0) { touched.offset -= touched.start; touched.length += touched.start; touched.start = 0; }
                        } else if (mode == RIGHT) {
                            double ne = snapTo(origStart + origLength + d);
                            touched.length = Math.max(snap, ne - origStart);
                        }
                    }
                    if (mode == PAN || mode == RULER) scrollBeats = Math.max(0, origScroll - d);
                    if (mode == PAN) scrollY = Math.max(0, Math.min(maxScrollY(), origScrollY - (y - downY)));
                    invalidate();
                    return true;
                }
                case MotionEvent.ACTION_UP: {
                    if (mode == TWO) { mode = NONE; return true; }
                    if (!dragged) {
                        if (mode == RULER) { playFrom = Math.max(0, snapTo(beatOf(x))); if (!playing) playBeat = playFrom; }
                        else selected = (touched != null && mode == MOVE && selected != touched) ? touched
                                : (mode == LEFT || mode == RIGHT) ? selected : null;
                    } else if (touched != null && mode != PAN && mode != RULER) {
                        selected = touched;
                    }
                    mode = NONE;
                    changed();
                    return true;
                }
                case MotionEvent.ACTION_CANCEL:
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
