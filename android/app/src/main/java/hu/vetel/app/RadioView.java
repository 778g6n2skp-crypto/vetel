package hu.vetel.app;

import android.content.Context;
import android.graphics.*;
import android.view.*;

/** A teljes radio-kezelofelulet: kijelzo, tekero, beszedgomb. */
final class RadioView extends View {
    interface Actions { void tune(int freq); boolean press(); void release(); void settings(); void power(); }

    static final int BODY = 0xFF23403A, EDGE = 0xFF19302B, LCD = 0xFFD5DDB8, INK = 0xFF1B2A20, KEY = 0xFFF0BE3C, TXT = 0xFFE9EDE0,
            LIVE = 0xFFE4572E;
    private final Paint p = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final RectF r = new RectF();
    private final float d = getResources().getDisplayMetrics().density;
    private final Actions act;
    private int top, bottom;
    int freq;
    boolean on, talking, held;
    float level;
    String status = "", who = "", people = "", code = "";
    private float dragX, dragAcc;
    private int mode;
    private float dialY0, dialY1, pttX, pttY, pttR, lcdBottom;

    RadioView(Context c, Actions a) {
        super(c);
        act = a;
        setBackgroundColor(BODY);
        setContentDescription("Rádió. A nagy gomb nyomva tartásával beszélsz.");
        setOnApplyWindowInsetsListener((v, in) -> {
            top = in.getSystemWindowInsetTop(); bottom = in.getSystemWindowInsetBottom();
            invalidate();
            return in;
        });
    }

    private void text(Canvas c, String s, float x, float y, float size, int col, Paint.Align al, Typeface f, float max) {
        p.setStyle(Paint.Style.FILL); p.setColor(col); p.setTextAlign(al); p.setTypeface(f); p.setTextSize(size);
        float w = p.measureText(s);
        if (w > max) p.setTextSize(size * Math.max(0.7f, max / w));
        while (s.length() > 1 && p.measureText(s) > max) s = s.substring(0, s.length() - 2) + "…";
        c.drawText(s, x, y, p);
    }

    @Override protected void onDraw(Canvas c) {
        float w = getWidth(), h = getHeight() - bottom, m = 20 * d;
        Typeface mono = Typeface.create(Typeface.MONOSPACE, Typeface.BOLD), sans = Typeface.create("sans-serif-medium", Typeface.NORMAL);
        float y = top + 14 * d;
        text(c, on ? "Kikapcsolás" : "Bekapcsolás", m, y + 24 * d, 16 * d, TXT, Paint.Align.LEFT, sans, w / 2);
        text(c, "Beállítások", w - m, y + 24 * d, 16 * d, TXT, Paint.Align.RIGHT, sans, w / 2);
        y += 48 * d;

        float lh = Math.min(230 * d, h * 0.32f);
        r.set(m, y, w - m, y + lh);
        p.setStyle(Paint.Style.FILL);
        p.setColor(!on ? 0xFF8E987F : LCD);
        c.drawRoundRect(r, 10 * d, 10 * d, p);
        float in = m + 16 * d, mw = w - 2 * in;
        text(c, status, in, y + 30 * d, 16 * d, INK, Paint.Align.LEFT, sans, mw);
        text(c, VetelService.freqText(freq), w / 2, y + lh * 0.56f, Math.min(68 * d, w * 0.17f), INK, Paint.Align.CENTER, mono, mw);
        p.setColor(INK);
        float bw = mw / 24;
        int lit = Math.round(level * 24);
        for (int i = 0; i < 24; i++) {
            p.setAlpha(i < lit ? 255 : 40);
            c.drawRect(in + i * bw, y + lh * 0.65f, in + (i + 0.7f) * bw, y + lh * 0.65f + 8 * d, p);
        }
        p.setAlpha(255);
        text(c, who, in, y + lh - 34 * d, 17 * d, INK, Paint.Align.LEFT, sans, mw);
        text(c, people, in, y + lh - 13 * d, 14 * d, INK, Paint.Align.LEFT, sans, mw);
        lcdBottom = y + lh;

        dialY0 = lcdBottom + 18 * d;
        dialY1 = dialY0 + 74 * d;
        p.setColor(EDGE);
        c.drawRect(0, dialY0, w, dialY1, p);
        c.save();
        c.clipRect(0, dialY0, w, dialY1);
        float step = 14 * d;
        for (int i = -40; i <= 40; i++) {
            int f = freq + i;
            if (f < 0 || f > 99) continue;
            float x = w / 2 + i * step + dragAcc;
            p.setColor(TXT); p.setStrokeWidth(2 * d); p.setAlpha(f % 5 == 0 ? 255 : 120);
            c.drawLine(x, dialY0 + 10 * d, x, dialY0 + (f % 5 == 0 ? 34 : 24) * d, p);
            p.setAlpha(255);
            if (f % 5 == 0) text(c, String.format(java.util.Locale.US, ".%02d", f), x, dialY0 + 58 * d, 14 * d, TXT, Paint.Align.CENTER, mono, 60 * d);
        }
        c.restore();
        p.setColor(KEY); p.setStrokeWidth(3 * d);
        c.drawLine(w / 2, dialY0, w / 2, dialY0 + 40 * d, p);

        float space = h - dialY1;
        pttR = Math.min(w * 0.36f, space / 2 - 26 * d);
        pttX = w / 2; pttY = dialY1 + space / 2;
        p.setColor(EDGE);
        c.drawCircle(pttX, pttY, pttR + 10 * d, p);
        p.setColor(!on ? 0xFF6E7A66 : talking ? LIVE : KEY);
        c.drawCircle(pttX, pttY, talking ? pttR - 4 * d : pttR, p);
        int ink = talking ? Color.WHITE : INK;
        text(c, talking ? "Adás" : "Beszéd", pttX, pttY + 4 * d, 32 * d, ink, Paint.Align.CENTER, sans, pttR * 1.7f);
        text(c, talking ? "Engedd el, ha kész" : "Tartsd nyomva", pttX, pttY + 32 * d, 16 * d, ink, Paint.Align.CENTER, sans, pttR * 1.6f);
    }

    @Override public boolean onTouchEvent(MotionEvent e) {
        float x = e.getX(), y = e.getY();
        switch (e.getActionMasked()) {
            case MotionEvent.ACTION_DOWN:
                mode = 0;
                if (Math.hypot(x - pttX, y - pttY) <= pttR + 10 * d) {
                    mode = 1;
                    held = act.press();
                    performHapticFeedback(held ? HapticFeedbackConstants.VIRTUAL_KEY : HapticFeedbackConstants.LONG_PRESS);
                } else if (y >= dialY0 && y <= dialY1) { mode = 2; dragX = x; dragAcc = 0; }
                else if (y < top + 56 * d) mode = x < getWidth() / 2f ? 3 : 4;
                return true;
            case MotionEvent.ACTION_MOVE:
                if (mode == 2) {
                    dragAcc += x - dragX; dragX = x;
                    float s = 14 * d;
                    int old = freq;
                    while (dragAcc > s / 2) { dragAcc -= s; freq--; }
                    while (dragAcc < -s / 2) { dragAcc += s; freq++; }
                    if (freq < 0 || freq > 99) { freq = Math.max(0, Math.min(99, freq)); dragAcc = 0; }
                    if (freq != old) performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK);
                    invalidate();
                }
                return true;
            case MotionEvent.ACTION_UP:
            case MotionEvent.ACTION_CANCEL:
                if (mode == 1) { held = false; act.release(); }
                if (mode == 2) { dragAcc = 0; act.tune(freq); }
                if (e.getActionMasked() == MotionEvent.ACTION_UP && y < top + 56 * d) {
                    if (mode == 3) act.power();
                    if (mode == 4) act.settings();
                }
                mode = 0;
                invalidate();
                return true;
        }
        return true;
    }

    boolean dragging() { return mode == 2; }
}
