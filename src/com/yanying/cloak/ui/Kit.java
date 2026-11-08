package com.yanying.cloak.ui;

import android.content.Context;
import android.graphics.Color;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.util.TypedValue;
import android.view.View;
import android.view.ViewGroup;
import android.widget.LinearLayout;
import android.widget.TextView;

/** 一整套手写的视觉系统：尺寸、颜色、圆角、字体。 */
public final class Kit {

    private Kit() {}

    // ---------------------------------------------------------------- 颜色
    public static final int TEXT = 0xFFEAF0FA;
    public static final int TEXT2 = 0xFF8E9BB5;
    public static final int TEXT3 = 0xFF5D6883;
    public static final int ACCENT = 0xFF35E0B0;
    public static final int ACCENT2 = 0xFF6C8BFF;
    public static final int INDIGO = 0xFF7C8CFF;
    public static final int WARN = 0xFFFFB648;
    public static final int DANGER = 0xFFFF6E6E;
    public static final int CARD = 0x12FFFFFF;
    public static final int STROKE = 0x1FFFFFFF;
    public static final int FIELD = 0x0DFFFFFF;
    public static final int DARK_TEXT = 0xFF06120E;

    public static final int[] ACCENT_GRADIENT = {0xFF3AE7B8, 0xFF4FB6E8, 0xFF7C8CFF};

    // ---------------------------------------------------------------- 字体
    private static Typeface sMedium, sRegular, sLight;

    public static Typeface medium() {
        if (sMedium == null) sMedium = Typeface.create("sans-serif-medium", Typeface.NORMAL);
        return sMedium;
    }

    public static Typeface regular() {
        if (sRegular == null) sRegular = Typeface.create("sans-serif", Typeface.NORMAL);
        return sRegular;
    }

    public static Typeface light() {
        if (sLight == null) sLight = Typeface.create("sans-serif-light", Typeface.NORMAL);
        return sLight;
    }

    // ---------------------------------------------------------------- 尺寸
    public static float density(Context c) {
        return c.getResources().getDisplayMetrics().density;
    }

    public static int dp(Context c, float v) {
        return Math.round(v * density(c));
    }

    public static float sp(Context c, float v) {
        return TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_SP, v,
                c.getResources().getDisplayMetrics());
    }

    // ---------------------------------------------------------------- 背景
    public static GradientDrawable round(Context c, int fill, float radiusDp) {
        GradientDrawable d = new GradientDrawable();
        d.setShape(GradientDrawable.RECTANGLE);
        d.setColor(fill);
        d.setCornerRadius(dp(c, radiusDp));
        return d;
    }

    public static GradientDrawable card(Context c) {
        GradientDrawable d = round(c, CARD, 24);
        d.setStroke(dp(c, 1), STROKE);
        return d;
    }

    public static GradientDrawable stroke(Context c, int fill, int color, float radiusDp) {
        GradientDrawable d = round(c, fill, radiusDp);
        d.setStroke(dp(c, 1), color);
        return d;
    }

    public static GradientDrawable dashed(Context c, int fill, int color, float radiusDp) {
        GradientDrawable d = round(c, fill, radiusDp);
        d.setStroke(dp(c, 1.4f), color, dp(c, 6), dp(c, 5));
        return d;
    }

    public static GradientDrawable gradient(Context c, int[] colors, float radiusDp) {
        GradientDrawable d = new GradientDrawable(GradientDrawable.Orientation.LEFT_RIGHT, colors);
        d.setShape(GradientDrawable.RECTANGLE);
        d.setCornerRadius(dp(c, radiusDp));
        return d;
    }

    public static GradientDrawable verticalGradient(Context c, int top, int bottom, float radiusDp) {
        GradientDrawable d = new GradientDrawable(
                GradientDrawable.Orientation.TOP_BOTTOM, new int[]{top, bottom});
        d.setShape(GradientDrawable.RECTANGLE);
        d.setCornerRadius(dp(c, radiusDp));
        return d;
    }

    // ---------------------------------------------------------------- 组件
    public static TextView text(Context c, CharSequence s, float sizeSp, int color) {
        TextView t = new TextView(c);
        t.setText(s);
        t.setTextSize(sizeSp);
        t.setTextColor(color);
        t.setTypeface(regular());
        t.setIncludeFontPadding(false);
        return t;
    }

    public static TextView title(Context c, CharSequence s, float sizeSp, int color) {
        TextView t = text(c, s, sizeSp, color);
        t.setTypeface(medium());
        return t;
    }

    /** 小号全大写风格的说明标签 */
    public static TextView label(Context c, CharSequence s) {
        TextView t = text(c, s, 11.5f, TEXT3);
        t.setTypeface(medium());
        t.setLetterSpacing(0.14f);
        return t;
    }

    public static LinearLayout col(Context c) {
        LinearLayout l = new LinearLayout(c);
        l.setOrientation(LinearLayout.VERTICAL);
        return l;
    }

    public static LinearLayout row(Context c) {
        LinearLayout l = new LinearLayout(c);
        l.setOrientation(LinearLayout.HORIZONTAL);
        l.setGravity(android.view.Gravity.CENTER_VERTICAL);
        return l;
    }

    public static LinearLayout.LayoutParams lp(int w, int h) {
        return new LinearLayout.LayoutParams(w, h);
    }

    public static LinearLayout.LayoutParams mpx(int h) {
        return new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, h);
    }

    public static LinearLayout.LayoutParams mpxTop(Context c, int h, float topDp) {
        LinearLayout.LayoutParams p = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, h);
        p.topMargin = dp(c, topDp);
        return p;
    }

    public static LinearLayout.LayoutParams wrap() {
        return new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT,
                ViewGroup.LayoutParams.WRAP_CONTENT);
    }

    public static void margin(View v, Context c, float l, float t, float r, float b) {
        ViewGroup.LayoutParams p = v.getLayoutParams();
        if (p instanceof ViewGroup.MarginLayoutParams) {
            ViewGroup.MarginLayoutParams m = (ViewGroup.MarginLayoutParams) p;
            m.leftMargin = dp(c, l);
            m.topMargin = dp(c, t);
            m.rightMargin = dp(c, r);
            m.bottomMargin = dp(c, b);
            v.setLayoutParams(m);
        }
    }

    /** 带内边距的卡片容器 */
    public static LinearLayout cardBox(Context c, float padDp) {
        LinearLayout l = col(c);
        l.setBackground(card(c));
        int p = dp(c, padDp);
        l.setPadding(p, p, p, p);
        return l;
    }

    public static int alpha(int color, float a) {
        return Color.argb(Math.round(255 * a), Color.red(color), Color.green(color), Color.blue(color));
    }

    public static float clamp(float v, float lo, float hi) {
        return v < lo ? lo : (v > hi ? hi : v);
    }
}
