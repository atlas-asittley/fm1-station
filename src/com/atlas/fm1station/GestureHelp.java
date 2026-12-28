package com.atlas.fm1station;

import android.app.Activity;
import android.app.Dialog;
import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;
import android.graphics.RectF;
import android.graphics.Typeface;
import android.graphics.drawable.ColorDrawable;
import android.graphics.drawable.GradientDrawable;
import android.os.SystemClock;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.view.Window;
import android.widget.Button;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;

/** The lanes' "?" sheet: each gesture as a small looping animation with a few words under it. */
final class GestureHelp {
    private static final int BG = 0xFF111318, CARD = 0xFF1C1F26, ACCENT = 0xFFF2A541, TEXT = 0xFFF1F1F1, DIM = 0xFF9AA0AA;
    static final int SCROLL = 0, PINCH = 1, MOVE = 2, COPY = 3, TRIM = 4, RULER = 5, NAMES = 6, GROUP = 7;

    private GestureHelp() {}

    static void show(Activity a) {
        Dialog d = new Dialog(a, android.R.style.Theme_Black_NoTitleBar_Fullscreen);
        d.requestWindowFeature(Window.FEATURE_NO_TITLE);
        float den = a.getResources().getDisplayMetrics().density;
        LinearLayout list = new LinearLayout(a);
        list.setOrientation(LinearLayout.VERTICAL);
        list.setBackgroundColor(BG);
        int pad = (int) (14 * den);
        list.setPadding(pad, pad, pad, pad);

        LinearLayout top = new LinearLayout(a);
        top.setGravity(Gravity.CENTER_VERTICAL);
        TextView title = new TextView(a);
        title.setText("How the lanes work");
        title.setTextColor(ACCENT);
        title.setTextSize(20);
        title.setTypeface(Typeface.DEFAULT_BOLD);
        top.addView(title, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1));
        Button close = new Button(a);
        close.setText("Close");
        close.setAllCaps(false);
        close.setTextColor(Color.BLACK);
        GradientDrawable bg = new GradientDrawable();
        bg.setColor(ACCENT);
        bg.setCornerRadius(10 * den);
        close.setBackground(bg);
        close.setOnClickListener(v -> d.dismiss());
        top.addView(close, new LinearLayout.LayoutParams((int) (96 * den), (int) (44 * den)));
        list.addView(top);

        add(a, list, SCROLL, "Scroll bars", "Drag the bar along the bottom to go left and right, the one on the right to go up and down.");
        add(a, list, PINCH, "Two fingers, pinch", "Zoom in or out. (Moved a clip by accident? ↶ undoes it.)");
        add(a, list, RULER, "Bar numbers", "Tap: play from there. Drag: scroll sideways. Hold Play to turn Loop on (Play shows ↻); the green band shows what repeats: the selected clips, or the whole song.");
        add(a, list, NAMES, "Track names", "Tap: its menu (mute, solo, volume & effects, rename, delete). Drag: scroll up and down.");
        add(a, list, MOVE, "One finger on a clip", "Move it. It snaps to the grid (Edit ▸ Snap: bar, beat, 8th, 16th).");
        add(a, list, COPY, "Tap a clip, then Edit ▸ Copy after", "A copy lands right after it. Or tap an empty spot on a lane: its recording drops in there.");
        add(a, list, GROUP, "Hold clips to pick several", "Hold a clip to add it. Then taps add or remove, Edit ▸ Copy after copies them all as a block, and dragging one moves them all. Edit ▸ Select all picks everything; tap to leave some out.");
        add(a, list, TRIM, "Tap a clip, then drag an end", "Shorter, or longer: past its end it repeats.");

        ScrollView sv = new ScrollView(a);
        sv.setBackgroundColor(BG);
        sv.addView(list);
        d.setContentView(sv);
        if (d.getWindow() != null) d.getWindow().setBackgroundDrawable(new ColorDrawable(BG));
        d.show();
    }

    private static void add(Context c, LinearLayout list, int type, String head, String sub) {
        float den = c.getResources().getDisplayMetrics().density;
        LinearLayout card = new LinearLayout(c);
        card.setOrientation(LinearLayout.HORIZONTAL);
        card.setGravity(Gravity.CENTER_VERTICAL);
        GradientDrawable g = new GradientDrawable();
        g.setColor(CARD);
        g.setCornerRadius(14 * den);
        card.setBackground(g);
        int p = (int) (10 * den);
        card.setPadding(p, p, p, p);
        card.addView(new Demo(c, type), new LinearLayout.LayoutParams((int) (170 * den), (int) (110 * den)));
        LinearLayout words = new LinearLayout(c);
        words.setOrientation(LinearLayout.VERTICAL);
        words.setPadding(p, 0, 0, 0);
        TextView h = new TextView(c);
        h.setText(head);
        h.setTextColor(TEXT);
        h.setTextSize(16);
        h.setTypeface(Typeface.DEFAULT_BOLD);
        words.addView(h);
        TextView s = new TextView(c);
        s.setText(sub);
        s.setTextColor(DIM);
        s.setTextSize(14);
        words.addView(s);
        card.addView(words, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1));
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        lp.setMargins(0, (int) (12 * den), 0, 0);
        list.addView(card, lp);
    }

    /** A tiny lanes picture with fingers acting on it, looping every few seconds. */
    static final class Demo extends View {
        private final int type;
        private int mutedLane = -1;
        private boolean showBar;
        private float barX;
        private boolean group0, group1;
        private float groupCopy;
        private final Paint p = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final float den;
        private static final int[] COL = {0xFFF2A541, 0xFF5BC0EB, 0xFF9BC53D};

        Demo(Context c, int type) {
            super(c);
            this.type = type;
            den = c.getResources().getDisplayMetrics().density;
            GradientDrawable g = new GradientDrawable();
            g.setColor(0xFF161920);
            g.setCornerRadius(10 * den);
            setBackground(g);
        }

        private float dp(float v) { return v * den; }

        /** 0..1 eased progress of the part of the loop between a and b (fractions of the loop). */
        private static float seg(float t, float a, float b) {
            float x = Math.max(0, Math.min(1, (t - a) / (b - a)));
            return x * x * (3 - 2 * x);
        }

        @Override protected void onDraw(Canvas c) {
            float w = getWidth(), h = getHeight();
            float t = (SystemClock.uptimeMillis() % 3000) / 3000f;
            float ruler = dp(16), laneH = (h - ruler) / 3, labelW = dp(30);
            float beat = dp(16), scrollX = 0, scrollY = 0;
            float selStart = -1, selLen = 0, copyAlpha = 0, playhead = -1;
            int selLane = -1;
            float[][] clips = {{0, 0, 4}, {1, 4, 4}, {2, 0, 8}};   // lane, start beat, length
            float f1x = -1, f1y = -1, f2x = -1, f2y = -1;
            boolean press1 = false;
            mutedLane = -1;
            showBar = false;
            group0 = false; group1 = false; groupCopy = 0;

            switch (type) {
                case SCROLL: {
                    float k = seg(t, 0.15f, 0.75f);
                    scrollX = k * dp(50);
                    f1x = labelW + dp(30) + k * dp(50); f1y = h - dp(6);
                    press1 = true;
                    showBar = true; barX = labelW + dp(10) + k * dp(50);
                    break;
                }
                case PINCH: {
                    float k = seg(t, 0.15f, 0.75f);
                    beat = dp(10) + k * dp(14);
                    float cx = w * 0.62f, cy = h * 0.55f, d = dp(14) + k * dp(30);
                    f1x = cx - d; f1y = cy + d * 0.3f;
                    f2x = cx + d; f2y = cy - d * 0.3f;
                    break;
                }
                case MOVE: {
                    float k = seg(t, 0.15f, 0.7f);
                    float steps = Math.round(k * 4);        // snapped
                    clips[1][1] = 4 + steps;
                    selLane = 1; selStart = clips[1][1]; selLen = 4;
                    f1x = labelW + (6 + k * 4) * beat; f1y = ruler + laneH * 1.5f;
                    press1 = t > 0.1f && t < 0.75f;
                    break;
                }
                case COPY: {
                    boolean sel = t > 0.2f;
                    if (sel) { selLane = 0; selStart = 0; selLen = 4; }
                    copyAlpha = seg(t, 0.5f, 0.65f);
                    f1x = t < 0.35f ? labelW + 2 * beat : -1; f1y = ruler + laneH * 0.5f;
                    press1 = t > 0.12f && t < 0.25f;
                    break;
                }
                case GROUP: {
                    if (t < 0.3f) { f1x = labelW + 2 * beat; f1y = ruler + laneH * 0.5f; press1 = t > 0.05f; }
                    else if (t < 0.55f) { f1x = labelW + 6 * beat; f1y = ruler + laneH * 1.5f; press1 = t > 0.35f; }
                    group0 = t > 0.22f;
                    group1 = t > 0.47f;
                    groupCopy = seg(t, 0.7f, 0.85f);
                    break;
                }
                case TRIM: {
                    float k = t < 0.5f ? seg(t, 0.1f, 0.45f) : 1 - seg(t, 0.55f, 0.9f);
                    float len = 8 - Math.round(k * 5);      // snapped, 8 → 3 beats and back
                    clips[2][2] = len;
                    selLane = 2; selStart = 0; selLen = len;
                    f1x = labelW + (8 - k * 5) * beat; f1y = ruler + laneH * 2.5f;
                    press1 = true;
                    break;
                }
                case RULER: {
                    if (t < 0.5f) {
                        playhead = t > 0.25f ? 5 : 1;
                        f1x = labelW + 5 * beat; f1y = ruler * 0.5f;
                        press1 = t > 0.2f && t < 0.3f;
                    } else {
                        float k = seg(t, 0.55f, 0.9f);
                        playhead = 5;
                        scrollX = k * dp(40);
                        f1x = labelW + 7 * beat - k * dp(40); f1y = ruler * 0.5f;
                        press1 = true;
                    }
                    break;
                }
                case NAMES: {
                    if (t < 0.45f) {                        // tap a name: that lane goes grey
                        f1x = labelW * 0.5f; f1y = ruler + laneH * 1.5f;
                        press1 = t > 0.12f && t < 0.2f;
                        mutedLane = t > 0.2f ? 1 : -1;
                    } else {                                // drag the names: scroll
                        float k = t < 0.72f ? seg(t, 0.5f, 0.7f) : 1 - seg(t, 0.75f, 0.95f);
                        scrollY = k * laneH;
                        f1x = labelW * 0.5f; f1y = h * 0.75f - k * laneH;
                        press1 = true;
                    }
                    break;
                }
            }

            c.save();
            c.clipRect(0, 0, w, h);
            // grid
            for (int b = 0; b < 40; b++) {
                float x = labelW + b * beat - scrollX;
                if (x < labelW || x > w) continue;
                p.setColor(b % 4 == 0 ? 0xFF3A4050 : 0xFF242833);
                p.setStrokeWidth(b % 4 == 0 ? dp(1.5f) : dp(1));
                c.drawLine(x, ruler, x, h, p);
            }
            // clips
            c.save();
            c.clipRect(labelW, ruler, w, h);
            for (int i = 0; i < clips.length; i++) {
                float lane = clips[i][0], st = clips[i][1], ln = clips[i][2];
                drawClip(c, labelW, ruler, laneH, beat, scrollX, scrollY, (int) lane, st, ln,
                        selLane == lane && selStart == st, 1f);
            }
            if (group0 || group1) {
                p.setStyle(Paint.Style.STROKE);
                p.setStrokeWidth(dp(2));
                p.setColor(TEXT);
                if (group0) c.drawRoundRect(new RectF(labelW + dp(1) - scrollX, ruler + dp(3), labelW + 4 * beat - dp(1) - scrollX, ruler + laneH - dp(3)), dp(4), dp(4), p);
                if (group1) c.drawRoundRect(new RectF(labelW + 4 * beat + dp(1) - scrollX, ruler + laneH + dp(3), labelW + 8 * beat - dp(1) - scrollX, ruler + 2 * laneH - dp(3)), dp(4), dp(4), p);
                p.setStyle(Paint.Style.FILL);
            }
            if (groupCopy > 0) {
                drawClip(c, labelW, ruler, laneH, beat, scrollX, scrollY, 0, 8, 4, false, groupCopy);
                drawClip(c, labelW, ruler, laneH, beat, scrollX, scrollY, 1, 12, 4, false, groupCopy);
            }
            if (copyAlpha > 0) drawClip(c, labelW, ruler, laneH, beat, scrollX, scrollY, 0, 4, 4, false, copyAlpha);
            c.restore();
            // names column
            p.setColor(0xFF161920);
            c.drawRect(0, ruler, labelW, h, p);
            for (int i = 0; i < 4; i++) {
                float y = ruler + i * laneH - scrollY;
                if (y + laneH < ruler) continue;
                p.setColor(i == mutedLane ? 0xFFE5484D : COL[i % 3]);
                c.drawRoundRect(new RectF(dp(6), Math.max(ruler, y + laneH * 0.3f), labelW - dp(6), y + laneH * 0.7f), dp(3), dp(3), p);
            }
            // ruler
            p.setColor(0xFF1C1F26);
            c.drawRect(0, 0, w, ruler, p);
            p.setColor(DIM);
            p.setTextSize(dp(9));
            for (int b = 0; b < 40; b += 4) {
                float x = labelW + b * beat - scrollX;
                if (x >= labelW && x < w) c.drawText(String.valueOf(b / 4 + 1), x + dp(2), ruler - dp(4), p);
            }
            if (playhead >= 0) {
                float x = labelW + playhead * beat - scrollX;
                p.setColor(Color.WHITE);
                p.setStrokeWidth(dp(2));
                if (x >= labelW) c.drawLine(x, 0, x, h, p);
            }
            if (type == COPY && t > 0.35f) {           // the button being pressed
                RectF bt = new RectF(w - dp(72), h - dp(22), w - dp(4), h - dp(4));
                p.setColor(t > 0.42f && t < 0.52f ? ACCENT : 0xFF2B3040);
                c.drawRoundRect(bt, dp(5), dp(5), p);
                p.setColor(t > 0.42f && t < 0.52f ? Color.BLACK : TEXT);
                p.setTextSize(dp(10));
                c.drawText("Copy after", bt.left + dp(8), bt.bottom - dp(5), p);
                if (t < 0.55f) { f1x = bt.centerX(); f1y = bt.centerY(); press1 = t > 0.42f; }
            }
            if (showBar) {
                p.setColor(0xFF1C1F26);
                c.drawRect(labelW, h - dp(12), w, h, p);
                p.setColor(ACCENT);
                c.drawRoundRect(new RectF(barX, h - dp(10), barX + dp(50), h - dp(2)), dp(4), dp(4), p);
            }
            finger(c, f1x, f1y, press1 || type == PINCH);
            finger(c, f2x, f2y, true);
            c.restore();
            postInvalidateOnAnimation();
        }

        private void drawClip(Canvas c, float labelW, float ruler, float laneH, float beat, float sx, float sy,
                              int lane, float st, float ln, boolean sel, float alpha) {
            float top = ruler + lane * laneH - sy + dp(3), bot = top + laneH - dp(6);
            float l = labelW + st * beat - sx, r = labelW + (st + ln) * beat - sx;
            int col = lane == mutedLane ? 0xFF555A66 : COL[lane % 3];
            int a = (int) ((sel ? 0xEE : 0x99) * alpha);
            p.setColor((col & 0x00FFFFFF) | (a << 24));
            c.drawRoundRect(new RectF(l + dp(1), top, r - dp(1), bot), dp(4), dp(4), p);
            if (sel) {
                p.setColor(TEXT);
                c.drawRect(l + dp(1), top + dp(3), l + dp(4), bot - dp(3), p);
                c.drawRect(r - dp(4), top + dp(3), r - dp(1), bot - dp(3), p);
            }
        }

        private void finger(Canvas c, float x, float y, boolean down) {
            if (x < 0) return;
            p.setStyle(Paint.Style.FILL);
            p.setColor(down ? 0x88FFFFFF : 0x44FFFFFF);
            c.drawCircle(x, y, dp(down ? 10 : 12), p);
            p.setStyle(Paint.Style.STROKE);
            p.setStrokeWidth(dp(1.5f));
            p.setColor(0xDDFFFFFF);
            c.drawCircle(x, y, dp(down ? 10 : 12), p);
            p.setStyle(Paint.Style.FILL);
        }
    }
}
