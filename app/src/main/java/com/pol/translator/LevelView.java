package com.pol.translator;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.view.View;

import java.util.Arrays;

/** Small live waveform that shows the microphone is hearing the speaker. */
final class LevelView extends View {
    private final float[] h = new float[28];
    private final Paint p = new Paint(Paint.ANTI_ALIAS_FLAG);

    LevelView(Context c, int color) {
        super(c);
        p.setColor(color);
    }

    void setColor(int color) {
        p.setColor(color);
        invalidate();
    }

    void push(float v) {
        System.arraycopy(h, 1, h, 0, h.length - 1);
        h[h.length - 1] = v;
        invalidate();
    }

    void clear() {
        Arrays.fill(h, 0f);
        invalidate();
    }

    @Override
    protected void onDraw(Canvas c) {
        float w = getWidth();
        float ht = getHeight();
        float slot = w / h.length;
        float bw = slot * 0.45f;
        for (int i = 0; i < h.length; i++) {
            float bh = Math.max(ht * 0.12f, ht * h[i]);
            float x = i * slot + (slot - bw) / 2f;
            float top = (ht - bh) / 2f;
            c.drawRoundRect(x, top, x + bw, top + bh, bw / 2f, bw / 2f, p);
        }
    }
}
