package com.pol.translator;

import android.content.Context;
import android.content.res.ColorStateList;
import android.graphics.Typeface;
import android.graphics.drawable.Drawable;
import android.graphics.drawable.GradientDrawable;
import android.graphics.drawable.RippleDrawable;
import android.view.Gravity;
import android.view.View;
import android.widget.EditText;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.TextView;

/** Colours, type and the small building blocks of every screen. */
final class Look {
    static final int INK = 0xFF0C1318, RAISED = 0xFF172229, LINE = 0x1FF4EFE6, TEXT = 0xFFF4EFE6, MUTED = 0xFF9BA8AE,
            FA = 0xFFFFB45C, KO = 0xFF7FA6FF, FA_BG = 0xFF2B2119, KO_BG = 0xFF19243B, WARN = 0xFFFF8D7A;

    private static Typeface regular, medium, bold;

    static Typeface bold(Context c) {
        load(c);
        return bold;
    }

    private static void load(Context c) {
        if (regular != null) return;
        regular = c.getResources().getFont(R.font.vazirmatn_regular);
        medium = c.getResources().getFont(R.font.vazirmatn_medium);
        bold = c.getResources().getFont(R.font.vazirmatn_bold);
    }

    final Context c;

    Look(Context c) {
        this.c = c;
        load(c);
    }

    int dp(float v) {
        return Math.round(v * c.getResources().getDisplayMetrics().density);
    }

    LinearLayout column() {
        LinearLayout l = new LinearLayout(c);
        l.setOrientation(LinearLayout.VERTICAL);
        return l;
    }

    LinearLayout row() {
        LinearLayout l = new LinearLayout(c);
        l.setGravity(Gravity.CENTER_VERTICAL);
        return l;
    }

    LinearLayout.LayoutParams size(float w, float h) {
        return new LinearLayout.LayoutParams(w < 0 ? (int) w : dp(w), h < 0 ? (int) h : dp(h));
    }

    LinearLayout.LayoutParams grow(float h) {
        return new LinearLayout.LayoutParams(0, h < 0 ? (int) h : dp(h), 1);
    }

    LinearLayout.LayoutParams full(float top) {
        LinearLayout.LayoutParams p = new LinearLayout.LayoutParams(-1, -2);
        p.topMargin = dp(top);
        return p;
    }

    TextView text(String s, float sp, int color) {
        TextView t = new TextView(c);
        t.setText(s);
        t.setTextSize(sp);
        t.setTextColor(color);
        t.setTypeface(regular);
        t.setTextDirection(View.TEXT_DIRECTION_FIRST_STRONG);
        t.setLineSpacing(0, 1.1f);
        return t;
    }

    TextView strong(String s, float sp, int color) {
        TextView t = text(s, sp, color);
        t.setTypeface(medium);
        return t;
    }

    TextView title(String s, float sp) {
        TextView t = text(s, sp, TEXT);
        t.setTypeface(bold);
        return t;
    }

    ImageView icon(int res, int color, float size) {
        ImageView v = new ImageView(c);
        v.setImageResource(res);
        v.setImageTintList(ColorStateList.valueOf(color));
        int pad = dp((size - 22) / 2);
        v.setPadding(pad, pad, pad, pad);
        return v;
    }

    ImageView iconButton(int res, int color, float size, String label, Runnable tap) {
        ImageView v = icon(res, color, size);
        v.setContentDescription(label);
        v.setBackground(ripple(round(0, size / 2, 0)));
        v.setOnClickListener(x -> tap.run());
        return v;
    }

    TextView primary(String s, Runnable tap) {
        TextView t = title(s, 16);
        t.setTextColor(INK);
        t.setGravity(Gravity.CENTER);
        GradientDrawable g = new GradientDrawable(GradientDrawable.Orientation.LEFT_RIGHT, new int[]{KO, 0xFFE7B6C6, FA});
        g.setCornerRadius(dp(26));
        t.setBackground(ripple(g));
        t.setOnClickListener(v -> tap.run());
        return t;
    }

    EditText field(String hint, String value) {
        EditText e = new EditText(c);
        e.setHint(hint);
        e.setText(value);
        e.setTextSize(16);
        e.setTypeface(regular);
        e.setTextColor(TEXT);
        e.setHintTextColor(0xFF6E7C83);
        e.setPadding(dp(16), dp(13), dp(16), dp(13));
        e.setBackground(round(INK, 16, LINE));
        return e;
    }

    GradientDrawable round(int fill, float radius, int stroke) {
        GradientDrawable g = new GradientDrawable();
        g.setColor(fill);
        g.setCornerRadius(dp(radius));
        if (stroke != 0) g.setStroke(Math.max(1, dp(1)), stroke);
        return g;
    }

    /** A speech bubble: one corner points to its speaker. */
    GradientDrawable bubble(boolean persian) {
        GradientDrawable g = round(persian ? FA_BG : KO_BG, 24, persian ? 0x40FFB45C : 0x407FA6FF);
        float r = dp(24), s = dp(7);
        g.setCornerRadii(persian ? new float[]{r, r, r, r, s, s, r, r} : new float[]{r, r, r, r, r, r, s, s});
        return g;
    }

    static Drawable ripple(Drawable d) {
        return new RippleDrawable(ColorStateList.valueOf(0x2EFFFFFF), d, d);
    }

    /** Android breaks Korean lines inside words; invisible joiners keep each word together. */
    static String words(String s) {
        return s.replaceAll("(?<=[\\uAC00-\\uD7A3])(?=[\\uAC00-\\uD7A3.?!,])", "\u2060");
    }
}
