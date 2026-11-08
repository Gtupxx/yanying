package com.yanying.cloak.ui;

import android.animation.ValueAnimator;
import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.RectF;
import android.graphics.Typeface;
import android.view.MotionEvent;
import android.view.View;
import android.view.animation.DecelerateInterpolator;

/**
 * 手写分段选择器 / 标签片。
 * PILL：带滑动指示器的分段控件；CHIP：小尺寸单选片。
 */
public class Chips extends View {

    public interface OnPick {
        void onPick(int index);
    }

    public static final int PILL = 0;
    public static final int CHIP = 1;

    private final String[] items;
    private final int style;
    private final Paint bg = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint sel = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint tp = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint tpSel = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint ripple = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final RectF box = new RectF();
    private final RectF cell = new RectF();
    private final RectF indicator = new RectF();
    private final Path clip = new Path();

    private int selected = 0;
    private float pos = 0f;          // 指示器浮点位置
    private boolean dragging;
    private int downIndex = -1;
    private ValueAnimator anim;
    private OnPick listener;

    public Chips(Context c, String[] items, int style) {
        super(c);
        this.items = items;
        this.style = style;
        float d = Kit.density(c);
        tp.setTypeface(Kit.medium());
        tp.setTextSize(13.5f * c.getResources().getDisplayMetrics().scaledDensity);
        tp.setColor(Kit.TEXT2);
        tp.setTextAlign(Paint.Align.CENTER);
        tpSel.setTypeface(Kit.medium());
        tpSel.setTextSize(13.5f * c.getResources().getDisplayMetrics().scaledDensity);
        tpSel.setColor(Kit.DARK_TEXT);
        tpSel.setTextAlign(Paint.Align.CENTER);
        ripple.setColor(0x18FFFFFF);
        setClickable(true);
    }

    public void setOnPick(OnPick l) {
        listener = l;
    }

    public int getSelected() {
        return selected;
    }

    public void setSelected(int i, boolean notify) {
        if (i < 0 || i >= items.length || i == selected) return;
        selected = i;
        animateTo(i);
        if (notify && listener != null) listener.onPick(i);
    }

    public void setSelectedQuiet(int i) {
        if (i < 0 || i >= items.length) return;
        selected = i;
        pos = i;
        invalidate();
    }

    private void animateTo(int target) {
        if (anim != null) anim.cancel();
        anim = ValueAnimator.ofFloat(pos, target);
        anim.setDuration(260);
        anim.setInterpolator(new DecelerateInterpolator(1.6f));
        anim.addUpdateListener(new ValueAnimator.AnimatorUpdateListener() {
            @Override
            public void onAnimationUpdate(ValueAnimator va) {
                pos = (float) va.getAnimatedValue();
                invalidate();
            }
        });
        anim.start();
    }

    @Override
    protected void onMeasure(int wSpec, int hSpec) {
        int w = MeasureSpec.getSize(wSpec);
        int h = Kit.dp(getContext(), style == PILL ? 54 : 38);
        setMeasuredDimension(w, resolveSize(h, hSpec));
    }

    private float inset() {
        return Kit.dp(getContext(), style == PILL ? 5 : 2);
    }

    @Override
    protected void onDraw(Canvas canvas) {
        final int w = getWidth(), h = getHeight();
        final float pad = inset();
        final float radius = style == PILL ? h / 2f : Kit.dp(getContext(), 13);

        box.set(0, 0, w, h);
        bg.setColor(style == PILL ? 0x0DFFFFFF : 0x0BFFFFFF);
        bg.setStyle(Paint.Style.FILL);
        clip.reset();
        clip.addRoundRect(box, radius, radius, Path.Direction.CW);
        canvas.save();
        canvas.clipPath(clip);

        canvas.drawRoundRect(box, radius, radius, bg);

        final float cellW = (w - pad * 2) / items.length;
        indicator.set(pad + pos * cellW + (style == PILL ? 0 : 0), pad,
                pad + pos * cellW + cellW, h - pad);

        // 选中指示器
        sel.setShader(new android.graphics.LinearGradient(
                indicator.left, 0, indicator.right, 0,
                new int[]{Kit.ACCENT, Kit.ACCENT2}, null, android.graphics.Shader.TileMode.CLAMP));
        sel.setStyle(Paint.Style.FILL);
        canvas.drawRoundRect(indicator, radius - pad * 0.4f, radius - pad * 0.4f, sel);
        sel.setShader(null);

        // 文字
        Paint.FontMetrics fm = tp.getFontMetrics();
        float baseline = h / 2f - (fm.ascent + fm.descent) / 2f;
        for (int i = 0; i < items.length; i++) {
            float cx = pad + cellW * i + cellW / 2f;
            boolean isSel = Math.abs(pos - i) < 0.5f;
            canvas.drawText(items[i], cx, baseline, isSel ? tpSel : tp);
        }

        // 按下反馈
        if (dragging && downIndex >= 0) {
            cell.set(pad + cellW * downIndex, pad, pad + cellW * downIndex + cellW, h - pad);
            canvas.drawRoundRect(cell, radius - pad * 0.4f, radius - pad * 0.4f, ripple);
        }
        canvas.restore();
    }

    private int indexAt(float x) {
        float pad = inset();
        float cellW = (getWidth() - pad * 2) / items.length;
        int i = (int) ((x - pad) / cellW);
        return Math.max(0, Math.min(items.length - 1, i));
    }

    @Override
    public boolean onTouchEvent(MotionEvent e) {
        switch (e.getActionMasked()) {
            case MotionEvent.ACTION_DOWN:
                dragging = true;
                downIndex = indexAt(e.getX());
                invalidate();
                return true;
            case MotionEvent.ACTION_MOVE:
                int i = indexAt(e.getX());
                if (i != downIndex) {
                    downIndex = i;
                    invalidate();
                }
                return true;
            case MotionEvent.ACTION_UP:
                dragging = false;
                int up = indexAt(e.getX());
                invalidate();
                if (up != selected) {
                    selected = up;
                    animateTo(up);
                    if (listener != null) listener.onPick(up);
                }
                return true;
            case MotionEvent.ACTION_CANCEL:
                dragging = false;
                downIndex = -1;
                invalidate();
                return true;
        }
        return super.onTouchEvent(e);
    }
}
