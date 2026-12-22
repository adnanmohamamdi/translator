package com.pol.translator;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.LinearGradient;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.PathMeasure;
import android.graphics.Shader;
import android.os.SystemClock;
import android.view.View;

/** Empty screen: words crossing a bridge between 한국어 and فارسی. */
final class Bridge extends View {
    private final Paint line = new Paint(Paint.ANTI_ALIAS_FLAG), thin = new Paint(Paint.ANTI_ALIAS_FLAG), dot = new Paint(Paint.ANTI_ALIAS_FLAG), word = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Path arc = new Path();
    private PathMeasure measure;
    private final float[] at = new float[2];

    Bridge(Context c) {
        super(c);
        line.setStyle(Paint.Style.STROKE);
        line.setStrokeCap(Paint.Cap.ROUND);
        thin.setColor(0x26F4EFE6);
        word.setTypeface(Look.bold(c));
        word.setTextAlign(Paint.Align.CENTER);
    }

    @Override
    protected void onSizeChanged(int w, int h, int ow, int oh) {
        float l = w * 0.2f, r = w * 0.8f, y = h * 0.66f;
        arc.reset();
        arc.moveTo(l, y);
        arc.cubicTo(w * 0.32f, h * 0.02f, w * 0.68f, h * 0.02f, r, y);
        measure = new PathMeasure(arc, false);
        line.setShader(new LinearGradient(l, 0, r, 0, new int[]{Look.KO, 0xFFE7B6C6, Look.FA}, null, Shader.TileMode.CLAMP));
        line.setStrokeWidth(h * 0.028f);
        thin.setStrokeWidth(h * 0.012f);
        word.setTextSize(h * 0.115f);
    }

    @Override
    protected void onDraw(Canvas c) {
        int w = getWidth(), h = getHeight();
        float y = h * 0.66f;
        for (int i = 1; i < 10; i++) {
            measure.getPosTan(measure.getLength() * i / 10f, at, null);
            c.drawLine(at[0], at[1], at[0], y, thin);
        }
        c.drawLine(w * 0.13f, y, w * 0.87f, y, thin);
        c.drawPath(arc, line);
        double t = SystemClock.uptimeMillis() % 1000000 / 1000.0;
        for (int i = 0; i < 2; i++) {
            float p = (float) ((t * 0.16 + i * 0.5) % 1);
            measure.getPosTan(measure.getLength() * (i == 0 ? p : 1 - p), at, null);
            dot.setColor(i == 0 ? Look.KO : Look.FA);
            dot.setAlpha(70);
            c.drawCircle(at[0], at[1], h * 0.055f, dot);
            dot.setAlpha(255);
            c.drawCircle(at[0], at[1], h * 0.028f, dot);
        }
        word.setColor(Look.KO);
        c.drawText("한국어", w * 0.2f, h * 0.86f, word);
        word.setColor(Look.FA);
        c.drawText("فارسی", w * 0.8f, h * 0.86f, word);
        if (isShown()) postInvalidateOnAnimation();
    }
}
