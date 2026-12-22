package com.pol.translator;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.RadialGradient;
import android.graphics.Shader;
import android.view.View;

/** Two shores of light, amber for Persian and blue for Korean; the side that is speaking brightens. */
final class Glow extends View {
    private final Paint fa = new Paint(), ko = new Paint();
    private float faNow = 0.45f, koNow = 0.45f, faTo = 0.45f, koTo = 0.45f;

    Glow(Context c) {
        super(c);
        setBackgroundColor(Look.INK);
    }

    void set(float persian, float korean) {
        faTo = persian;
        koTo = korean;
        postInvalidateOnAnimation();
    }

    @Override
    protected void onSizeChanged(int w, int h, int ow, int oh) {
        fa.setShader(new RadialGradient(w * 1.05f, h * 0.78f, w * 0.95f, new int[]{0x66FF9A3C, 0x22FF8A3C, 0}, new float[]{0, 0.45f, 1}, Shader.TileMode.CLAMP));
        ko.setShader(new RadialGradient(-w * 0.05f, h * 0.78f, w * 0.95f, new int[]{0x665B8CFF, 0x225B7CFF, 0}, new float[]{0, 0.45f, 1}, Shader.TileMode.CLAMP));
    }

    @Override
    protected void onDraw(Canvas c) {
        faNow += (faTo - faNow) * 0.08f;
        koNow += (koTo - koNow) * 0.08f;
        fa.setAlpha((int) (255 * faNow));
        ko.setAlpha((int) (255 * koNow));
        c.drawRect(0, 0, getWidth(), getHeight(), fa);
        c.drawRect(0, 0, getWidth(), getHeight(), ko);
        if (Math.abs(faTo - faNow) + Math.abs(koTo - koNow) > 0.01f) postInvalidateOnAnimation();
    }
}
