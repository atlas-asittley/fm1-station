package com.atlas.fm1station;

import android.app.Activity;
import android.app.AlertDialog;
import android.app.Dialog;
import android.graphics.Color;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.os.Handler;
import android.os.Looper;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.Button;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.SeekBar;
import android.widget.TextView;

import java.util.Locale;

/**
 * A track's sound: its volume, then its effects chain as a list you read top to bottom (the order the sound goes
 * through). Add an effect, move it up or down, switch it off, or tap it for every setting.
 */
final class FxScreen {
    interface Host {
        boolean isPlaying();
        void togglePlay();
        void changed();
        int rate();
    }

    private static final int BG = 0xFF111318, CARD = 0xFF1C1F26, ACCENT = 0xFFF2A541, TEXT = 0xFFF1F1F1, DIM = 0xFF9AA0AA,
            BTN = 0xFF2B3040, GREEN = 0xFF3DD68C;
    static final double MIN_DB = -30, MAX_DB = 12;

    private final Activity a;
    private final Host host;
    private final float den;

    FxScreen(Activity a, Host host) {
        this.a = a;
        this.host = host;
        den = a.getResources().getDisplayMetrics().density;
    }

    private int dp(float v) { return Math.round(v * den); }

    // ---- the chain -----------------------------------------------------------------------------------

    /** gain: read/write the lane's volume in dB through the array's first element. */
    void showTrack(String title, int color, double[] gainDb, Runnable gainChanged, LaneFx fx) {
        Dialog d = new Dialog(a, android.R.style.Theme_Black_NoTitleBar);
        LinearLayout list = column();
        list.addView(header(title, color, d));

        // volume
        LinearLayout vol = card();
        LinearLayout line = new LinearLayout(a);
        line.addView(label("Volume", 15, TEXT, true), new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1));
        TextView val = label(dbText(gainDb[0]), 15, TEXT, false);
        line.addView(val);
        vol.addView(line);
        SeekBar sb = new SeekBar(a);
        sb.setMax((int) ((MAX_DB - MIN_DB) * 2));
        sb.setProgress((int) Math.round((Math.max(MIN_DB, gainDb[0]) - MIN_DB) * 2));
        sb.setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener() {
            @Override public void onProgressChanged(SeekBar b, int p, boolean user) {
                if (!user) return;
                gainDb[0] = p == 0 ? -120 : MIN_DB + p / 2.0;
                val.setText(dbText(gainDb[0]));
                gainChanged.run();
            }
            @Override public void onStartTrackingTouch(SeekBar b) { }
            @Override public void onStopTrackingTouch(SeekBar b) { host.changed(); }
        });
        vol.addView(sb, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(40)));
        val.setOnClickListener(v -> { gainDb[0] = 0; sb.setProgress((int) Math.round(-MIN_DB * 2)); val.setText(dbText(0)); gainChanged.run(); host.changed(); });
        list.addView(vol, gap());

        TextView hint = label("Effects, top to bottom: the sound goes through them in this order. Tap one for all its settings.", 13, DIM, false);
        hint.setPadding(0, dp(14), 0, dp(4));
        list.addView(hint);
        LinearLayout chainBox = new LinearLayout(a);
        chainBox.setOrientation(LinearLayout.VERTICAL);
        list.addView(chainBox);
        Runnable[] redraw = new Runnable[1];
        redraw[0] = () -> fillChain(chainBox, fx, redraw[0]);
        redraw[0].run();

        Button add = button("+ Add effect", ACCENT, Color.BLACK);
        add.setOnClickListener(v -> {
            String[] items = new String[Effect.TYPES.length];
            for (int i = 0; i < items.length; i++) items[i] = Effect.TYPES[i] + "  —  " + Effect.BLURBS[i];
            new AlertDialog.Builder(a).setTitle("Add which effect?").setItems(items, (dd, w) -> {
                Effect e = Effect.create(Effect.TYPES[w], host.rate());
                fx.chain.add(e);
                host.changed();
                redraw[0].run();
                showEffect(e, fx, redraw[0]);
            }).show();
        });
        LinearLayout.LayoutParams al = gap();
        al.height = dp(52);
        list.addView(add, al);

        finish(d, list);
    }

    private void fillChain(LinearLayout box, LaneFx fx, Runnable redraw) {
        box.removeAllViews();
        box.addView(flow("▼  the track"));
        if (fx.chain.isEmpty()) {
            TextView none = label("No effects yet.", 14, DIM, false);
            none.setPadding(dp(14), dp(10), 0, dp(10));
            box.addView(none);
        }
        for (int i = 0; i < fx.chain.size(); i++) {
            final Effect e = fx.chain.get(i);
            final int idx = i;
            LinearLayout row = new LinearLayout(a);
            row.setGravity(Gravity.CENTER_VERTICAL);
            row.setPadding(dp(12), dp(8), dp(6), dp(8));
            row.setBackground(round(e.on ? CARD : 0xFF16181E, 12));
            LinearLayout words = new LinearLayout(a);
            words.setOrientation(LinearLayout.VERTICAL);
            words.addView(label((i + 1) + ".  " + e.type, 16, e.on ? TEXT : DIM, true));
            words.addView(label(e.on ? e.summary() : "off", 13, DIM, false));
            row.addView(words, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1));
            Button up = small("▲"), down = small("▼"), onOff = small(e.on ? "On" : "Off");
            onOff.setBackground(round(e.on ? GREEN : BTN, 8));
            onOff.setTextColor(e.on ? Color.BLACK : TEXT);
            up.setEnabled(i > 0); up.setAlpha(i > 0 ? 1 : 0.3f);
            down.setEnabled(i < fx.chain.size() - 1); down.setAlpha(i < fx.chain.size() - 1 ? 1 : 0.3f);
            up.setOnClickListener(v -> { move(fx, idx, -1); host.changed(); redraw.run(); });
            down.setOnClickListener(v -> { move(fx, idx, 1); host.changed(); redraw.run(); });
            onOff.setOnClickListener(v -> { e.on = !e.on; if (!e.on) e.reset(); host.changed(); redraw.run(); });
            row.addView(up, sq(44));
            row.addView(down, sq(44));
            row.addView(onOff, new LinearLayout.LayoutParams(dp(52), dp(40)));
            row.setOnClickListener(v -> showEffect(e, fx, redraw));
            LinearLayout.LayoutParams lp = gap();
            lp.topMargin = dp(4);
            box.addView(row, lp);
            box.addView(flow("▼"));
        }
        box.addView(flow("out to the mix"));
    }

    private static void move(LaneFx fx, int i, int by) {
        int j = i + by;
        if (j < 0 || j >= fx.chain.size()) return;
        java.util.List<Effect> l = new java.util.ArrayList<>(fx.chain);
        Effect e = l.remove(i);
        l.add(j, e);
        fx.chain.clear();
        fx.chain.addAll(l);   // one swap: the audio thread sees either order, never a gap
    }

    // ---- one effect's settings -----------------------------------------------------------------------

    private void showEffect(Effect e, LaneFx fx, Runnable redrawChain) {
        Dialog d = new Dialog(a, android.R.style.Theme_Black_NoTitleBar);
        LinearLayout list = column();
        list.addView(header(e.type, ACCENT, d));
        int ti = java.util.Arrays.asList(Effect.TYPES).indexOf(e.type);
        TextView blurb = label(ti >= 0 ? Effect.BLURBS[ti] : "", 14, DIM, false);
        blurb.setPadding(0, 0, 0, dp(8));
        list.addView(blurb);

        Runnable[] refresh = new Runnable[1];
        java.util.List<Runnable> updaters = new java.util.ArrayList<>();
        refresh[0] = () -> { for (Runnable r : updaters) r.run(); };
        Effect.Preset[] presets = Effect.presets(e.type);
        if (presets.length > 0) {                       // one tap sets everything
            LinearLayout pc = card();
            pc.addView(label("Presets", 15, TEXT, true));
            TextView pnote = label("Tap one to start from it, then adjust anything below.", 13, DIM, false);
            pc.addView(pnote);
            android.widget.HorizontalScrollView hs = new android.widget.HorizontalScrollView(a);
            hs.setHorizontalScrollBarEnabled(false);
            LinearLayout row = new LinearLayout(a);
            for (Effect.Preset pr : presets) {
                Button b = small(pr.name);
                b.setOnClickListener(v -> { e.apply(pr); refresh[0].run(); host.changed(); pnote.setText(pr.name + " set. Adjust anything below."); });
                LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, dp(42));
                lp.rightMargin = dp(6);
                row.addView(b, lp);
            }
            hs.addView(row);
            LinearLayout.LayoutParams hl = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            hl.topMargin = dp(8);
            pc.addView(hs, hl);
            list.addView(pc, gap());
        }
        for (Effect.Param p : e.params) {
            LinearLayout c = card();
            LinearLayout line = new LinearLayout(a);
            line.addView(label(p.label, 15, TEXT, true), new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1));
            TextView val = label(p.text(), 15, ACCENT, false);
            line.addView(val);
            c.addView(line);
            if (p.choices != null) {                     // a row of buttons, one per choice
                android.widget.HorizontalScrollView hs = new android.widget.HorizontalScrollView(a);
                hs.setHorizontalScrollBarEnabled(false);
                LinearLayout opts = new LinearLayout(a);
                Button[] bs = new Button[p.choices.length];
                for (int k = 0; k < p.choices.length; k++) {
                    final int kk = k;
                    Button b = small(p.choices[k]);
                    b.setOnClickListener(v -> { p.v = kk; e.onChoice(p); refresh[0].run(); host.changed(); });
                    bs[k] = b;
                    LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, dp(40));
                    lp.rightMargin = dp(6);
                    opts.addView(b, lp);
                }
                hs.addView(opts);
                LinearLayout.LayoutParams hl = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
                hl.topMargin = dp(6);
                c.addView(hs, hl);
                updaters.add(() -> {
                    val.setText(p.text());
                    for (int k = 0; k < bs.length; k++) {
                        boolean sel = Math.round(p.v) == k;
                        bs[k].setBackground(round(sel ? ACCENT : BTN, 8));
                        bs[k].setTextColor(sel ? Color.BLACK : TEXT);
                    }
                });
            } else {
                SeekBar sb = new SeekBar(a);
                sb.setMax(1000);
                boolean log = p.unit.equals("ms") || p.unit.equals("Hz") || p.unit.equals(":1");   // fine control low down
                sb.setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener() {
                    @Override public void onProgressChanged(SeekBar b, int pr, boolean user) {
                        if (!user) return;
                        p.v = fromPos(p, pr / 1000.0, log);
                        val.setText(p.text());
                    }
                    @Override public void onStartTrackingTouch(SeekBar b) { }
                    @Override public void onStopTrackingTouch(SeekBar b) { host.changed(); }
                });
                c.addView(sb, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(40)));
                updaters.add(() -> { val.setText(p.text()); sb.setProgress((int) Math.round(toPos(p, log) * 1000)); });
                val.setOnClickListener(v -> { p.v = p.def; refresh[0].run(); host.changed(); });
            }
            list.addView(c, gap());
        }
        refresh[0].run();

        if (e instanceof Effect.AutoTune) {              // live: the note heard and the note it's snapped to
            TextView meter = label("", 16, TEXT, false);
            meter.setPadding(dp(4), dp(12), 0, 0);
            list.addView(meter);
            Handler h = new Handler(Looper.getMainLooper());
            Runnable tick = new Runnable() {
                @Override public void run() {
                    Effect.AutoTune at = (Effect.AutoTune) e;
                    double heard = at.heardMidi, tgt = at.targetMidi;
                    if (!host.isPlaying()) meter.setText("Press Play to see the notes it hears.");
                    else if (heard < 0) meter.setText("Hearing: no clear note");
                    else {
                        int cents = (int) Math.round((heard - tgt) * 100);
                        meter.setText(String.format(Locale.US, "Hearing %s (%+d cents) → snapping to %s",
                                Effect.AutoTune.noteName(heard), cents, Effect.AutoTune.noteName(tgt)));
                    }
                    if (d.isShowing()) h.postDelayed(this, 120);
                }
            };
            d.setOnShowListener(x -> h.post(tick));
        }
        if (e instanceof Effect.Compressor) {            // live meter: how much it's squashing
            TextView meter = label("", 15, TEXT, false);
            meter.setPadding(dp(4), dp(12), 0, 0);
            list.addView(meter);
            Handler h = new Handler(Looper.getMainLooper());
            Runnable tick = new Runnable() {
                @Override public void run() {
                    double r = ((Effect.Compressor) e).reductionDb;
                    int bars = (int) Math.min(20, Math.round(r));
                    StringBuilder sb = new StringBuilder("Squashing now: ");
                    for (int i = 0; i < 20; i++) sb.append(i < bars ? '▮' : '▯');
                    sb.append(String.format(Locale.US, "  %.1f dB", host.isPlaying() ? r : 0));
                    meter.setText(host.isPlaying() ? sb : "Squashing now: (press Play to see it)");
                    if (d.isShowing()) h.postDelayed(this, 100);
                }
            };
            d.setOnShowListener(x -> h.post(tick));
        }

        TextView tip = label("Tap a value to put it back to its starting setting.", 13, DIM, false);
        tip.setPadding(dp(4), dp(10), 0, 0);
        list.addView(tip);
        Button remove = button("Remove this effect", 0xFF7A1E22, TEXT);
        remove.setOnClickListener(v -> new AlertDialog.Builder(a).setTitle("Remove " + e.type + "?")
                .setPositiveButton("Remove", (dd, w) -> { fx.chain.remove(e); host.changed(); d.dismiss(); })
                .setNegativeButton("Cancel", null).show());
        LinearLayout.LayoutParams rl = gap();
        rl.topMargin = dp(18);
        rl.height = dp(48);
        list.addView(remove, rl);
        d.setOnDismissListener(x -> redrawChain.run());
        finish(d, list);
    }

    private static double fromPos(Effect.Param p, double t, boolean log) {
        if (log && p.min > 0) return p.min * Math.pow(p.max / p.min, t);
        return p.min + (p.max - p.min) * t;
    }

    private static double toPos(Effect.Param p, boolean log) {
        if (log && p.min > 0) return Math.log(p.v / p.min) / Math.log(p.max / p.min);
        return (p.v - p.min) / (p.max - p.min);
    }

    static String dbText(double db) {
        if (db <= -100) return "silent";
        if (Math.abs(db) < 0.01) return "0 dB";
        return String.format(Locale.US, "%+.1f dB", db);
    }

    // ---- small builders ------------------------------------------------------------------------------

    private LinearLayout header(String title, int color, Dialog d) {
        LinearLayout head = new LinearLayout(a);
        head.setGravity(Gravity.CENTER_VERTICAL);
        head.setPadding(0, 0, 0, dp(10));
        TextView t = label(title, 19, color, true);
        head.addView(t, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1));
        Button play = button(host.isPlaying() ? "■ Stop" : "▶ Play", ACCENT, Color.BLACK);
        play.setOnClickListener(v -> { host.togglePlay(); play.setText(host.isPlaying() ? "■ Stop" : "▶ Play"); });
        Handler h = new Handler(Looper.getMainLooper());     // follow the song: back to Play when it ends
        Runnable follow = new Runnable() {
            @Override public void run() {
                play.setText(host.isPlaying() ? "■ Stop" : "▶ Play");
                if (play.isAttachedToWindow()) h.postDelayed(this, 250);
            }
        };
        play.addOnAttachStateChangeListener(new View.OnAttachStateChangeListener() {
            @Override public void onViewAttachedToWindow(View v) { h.post(follow); }
            @Override public void onViewDetachedFromWindow(View v) { h.removeCallbacks(follow); }
        });
        head.addView(play, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, dp(44)));
        Button done = button("Done", BTN, TEXT);
        done.setOnClickListener(v -> d.dismiss());
        LinearLayout.LayoutParams dl = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, dp(44));
        dl.leftMargin = dp(6);
        head.addView(done, dl);
        return head;
    }

    private void finish(Dialog d, LinearLayout list) {
        ScrollView sv = new ScrollView(a);
        sv.setBackgroundColor(BG);
        sv.addView(list);
        d.setContentView(sv);
        d.show();
    }

    private LinearLayout column() {
        LinearLayout l = new LinearLayout(a);
        l.setOrientation(LinearLayout.VERTICAL);
        l.setBackgroundColor(BG);
        l.setPadding(dp(14), dp(14), dp(14), dp(24));
        return l;
    }

    private LinearLayout card() {
        LinearLayout c = new LinearLayout(a);
        c.setOrientation(LinearLayout.VERTICAL);
        c.setPadding(dp(12), dp(10), dp(12), dp(8));
        c.setBackground(round(CARD, 12));
        return c;
    }

    private TextView flow(String s) {
        TextView t = label(s, 12, DIM, false);
        t.setGravity(Gravity.CENTER);
        t.setPadding(0, dp(2), 0, dp(2));
        return t;
    }

    private TextView label(String s, int size, int color, boolean bold) {
        TextView t = new TextView(a);
        t.setText(s);
        t.setTextColor(color);
        t.setTextSize(size);
        if (bold) t.setTypeface(Typeface.DEFAULT_BOLD);
        return t;
    }

    private Button button(String s, int bg, int fg) {
        Button b = new Button(a);
        b.setText(s);
        b.setAllCaps(false);
        b.setTextColor(fg);
        b.setTextSize(15);
        b.setBackground(round(bg, 10));
        b.setPadding(dp(14), 0, dp(14), 0);
        return b;
    }

    private Button small(String s) {
        Button b = button(s, BTN, TEXT);
        b.setTextSize(14);
        b.setPadding(dp(10), 0, dp(10), 0);
        b.setMinWidth(0);
        b.setMinimumWidth(0);
        return b;
    }

    private LinearLayout.LayoutParams sq(int size) {
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(dp(size), dp(40));
        lp.rightMargin = dp(4);
        return lp;
    }

    private LinearLayout.LayoutParams gap() {
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        lp.topMargin = dp(8);
        return lp;
    }

    private GradientDrawable round(int color, int r) {
        GradientDrawable g = new GradientDrawable();
        g.setColor(color);
        g.setCornerRadius(dp(r));
        return g;
    }
}
