package com.pol.translator;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.LinearGradient;
import android.graphics.Matrix;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.RectF;
import android.graphics.Shader;
import android.graphics.drawable.Drawable;
import android.os.SystemClock;
import android.view.View;

/** The talk button: a living disc in the colours of both speakers that moves with the voice. */
final class Orb extends View {
    static final int IDLE = 0, LISTENING = 1, WORKING = 2, SPEAKING = 3;
    private static final int POINTS = 72;

    private final Paint fill = new Paint(Paint.ANTI_ALIAS_FLAG), ring = new Paint(Paint.ANTI_ALIAS_FLAG), mark = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Path path = new Path();
    private final Matrix turn = new Matrix();
    private final RectF r = new RectF();
    private final Drawable mic;
    private Shader shader;
    private int state;
    private float target, level;

    Orb(Context c) {
        super(c);
        mic = c.getDrawable(R.drawable.ic_mic).mutate();
        mic.setTint(Look.INK);
        mark.setColor(Look.INK);
        mark.setStrokeCap(Paint.Cap.ROUND);
        setClickable(true);
        setFocusable(true);
    }

    void state(int s) {
        if (s == state) return;
        state = s;
        target = 0;
        invalidate();
    }

    void level(float v) {
        target = v;
    }

    @Override
    protected void onSizeChanged(int w, int h, int ow, int oh) {
        float s = Math.min(w, h) * 0.32f;
        shader = new LinearGradient(w / 2f - s, 0, w / 2f + s, 0, new int[]{Look.KO, 0xFFE7B6C6, Look.FA}, new float[]{0, 0.5f, 1}, Shader.TileMode.CLAMP);
        fill.setShader(shader);
        ring.setShader(shader);
    }

    private void blob(float cx, float cy, float radius, float wave, double t, int lobes) {
        path.rewind();
        for (int i = 0; i <= POINTS; i++) {
            double a = 2 * Math.PI * i / POINTS;
            double d = radius + wave * (Math.sin(a * lobes + t) * 0.6 + Math.sin(a * (lobes + 2) - t * 1.4) * 0.4);
            float x = cx + (float) (Math.cos(a) * d), y = cy + (float) (Math.sin(a) * d);
            if (i == 0) path.moveTo(x, y);
            else path.lineTo(x, y);
        }
        path.close();
    }

    @Override
    protected void onDraw(Canvas c) {
        float cx = getWidth() / 2f, cy = getHeight() / 2f, base = Math.min(cx, cy) * 0.6f;
        double t = SystemClock.uptimeMillis() % 1000000 / 1000.0;
        if (state == SPEAKING) target = 0.35f + 0.25f * (float) Math.abs(Math.sin(t * 5) * Math.sin(t * 2.3));
        level += (target - level) * (target > level ? 0.35f : 0.1f);
        boolean on = state != IDLE;
        turn.setRotate(on ? (float) (t * 24 % 360) : 0, cx, cy);
        shader.setLocalMatrix(turn);

        float breath = on ? (float) (0.5 + 0.5 * Math.sin(t * 2)) : 0.3f;
        for (int i = 3; i >= 1; i--) {
            ring.setAlpha(on ? 74 - i * 18 : 40 - i * 10);
            blob(cx, cy, base * (1 + i * (0.10f + 0.09f * level) + 0.02f * breath), on ? base * (0.02f + 0.10f * level) : 0, t * (1 + i * 0.3), 3 + i);
            c.drawPath(path, ring);
        }
        blob(cx, cy, base * (1 + 0.04f * level), on ? base * 0.03f * (1 + level) : 0, t * 1.6, 3);
        c.drawPath(path, fill);

        float k = base * 0.34f;
        if (state == IDLE) {
            int m = (int) (base * 0.46f);
            mic.setBounds((int) cx - m, (int) cy - m, (int) cx + m, (int) cy + m);
            mic.draw(c);
        } else if (state == LISTENING) {                       // a stop sign
            r.set(cx - k * 0.8f, cy - k * 0.8f, cx + k * 0.8f, cy + k * 0.8f);
            c.drawRoundRect(r, k * 0.3f, k * 0.3f, mark);
        } else if (state == WORKING) {
            for (int i = -1; i <= 1; i++) {
                float up = (float) Math.max(0, Math.sin(t * 6 - i)) * k * 0.4f;
                c.drawCircle(cx + i * k * 0.85f, cy - up, k * 0.24f, mark);
            }
        } else {
            mark.setStrokeWidth(k * 0.28f);
            for (int i = -2; i <= 2; i++) {
                float h = k * (0.35f + 0.75f * (float) Math.abs(Math.sin(t * 6 + i * 1.3)));
                c.drawLine(cx + i * k * 0.52f, cy - h, cx + i * k * 0.52f, cy + h, mark);
            }
        }
        if (on) postInvalidateOnAnimation();
    }
}
