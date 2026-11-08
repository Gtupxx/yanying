package com.yanying.cloak.ui;

import android.animation.ValueAnimator;
import android.content.Context;
import android.graphics.Canvas;
import android.graphics.LinearGradient;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.RectF;
import android.graphics.Shader;
import android.view.MotionEvent;
import android.view.View;
import android.view.animation.DecelerateInterpolator;

/** 渐变主按钮，自带进度态与按压缩放。 */
public class ActionButton extends View {

    public static final int STYLE_PRIMARY = 0;
    public static final int STYLE_SECONDARY = 1;

    private int style = STYLE_PRIMARY;

    private final Paint fill = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint misc = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint text = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint track = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint highlight = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final RectF rect = new RectF();
    private final Path clip = new Path();

    private String label = "开始处理";
    private int progress = -1;          // -1 空闲；0..100 处理中
    private float scale = 1f;
    private boolean down;
    private Shader gradient;
    private Listener listener;
    private Listener disabledListener;

    public interface Listener {
        void onClick();
    }

    public ActionButton(Context c) {
        super(c);
        text.setTypeface(Kit.medium());
        text.setTextAlign(Paint.Align.CENTER);
        text.setColor(Kit.DARK_TEXT);
        text.setTextSize(15.5f * c.getResources().getDisplayMetrics().scaledDensity);
        track.setColor(0x33000000);
        highlight.setColor(0x22FFFFFF);
        setClickable(true);
    }

    public void setListener(Listener l) {
        listener = l;
    }

    /** 禁用状态下被点击时调用，用来给"为什么点不动"一个说法 */
    public void setDisabledListener(Listener l) {
        disabledListener = l;
    }

    public void setLabel(String s) {
        label = s;
        invalidate();
    }

    public String getLabel() {
        return label;
    }

    public void setProgress(int p) {
        progress = p;
        invalidate();
    }

    public boolean isBusy() {
        return progress >= 0;
    }

    @Override
    protected void onMeasure(int wSpec, int hSpec) {
        int w = MeasureSpec.getSize(wSpec);
        setMeasuredDimension(w, resolveSize(Kit.dp(getContext(), 56), hSpec));
    }

    @Override
    protected void onSizeChanged(int w, int h, int ow, int oh) {
        gradient = new LinearGradient(0, 0, w, h,
                new int[]{0xFF3AE7B8, 0xFF48C6DE, 0xFF7C8CFF},
                new float[]{0f, 0.55f, 1f}, Shader.TileMode.CLAMP);
        rect.set(0, 0, w, h);
        float r = Kit.dp(getContext(), 18);
        clip.reset();
        clip.addRoundRect(rect, r, r, Path.Direction.CW);
    }

    @Override
    protected void onDraw(Canvas canvas) {
        final int w = getWidth(), h = getHeight();
        float s = scale;
        canvas.save();
        canvas.scale(s, s, w / 2f, h / 2f);
        canvas.save();
        canvas.clipPath(clip);

        int textColor;
        if (!isEnabled()) {
            misc.setShader(null);
            misc.setStyle(Paint.Style.FILL);
            misc.setColor(0x0EFFFFFF);
            canvas.drawRect(rect, misc);
            misc.setColor(0x1AFFFFFF);
            misc.setStyle(Paint.Style.STROKE);
            misc.setStrokeWidth(Kit.dp(getContext(), 1));
            canvas.drawRoundRect(rect, Kit.dp(getContext(), 18), Kit.dp(getContext(), 18), misc);
            textColor = Kit.TEXT3;
        } else if (style == STYLE_SECONDARY) {
            misc.setShader(null);
            misc.setStyle(Paint.Style.FILL);
            misc.setColor(0x1AFFFFFF);
            canvas.drawRect(rect, misc);
            misc.setColor(0x2EFFFFFF);
            misc.setStyle(Paint.Style.STROKE);
            misc.setStrokeWidth(Kit.dp(getContext(), 1));
            canvas.drawRoundRect(rect, Kit.dp(getContext(), 18), Kit.dp(getContext(), 18), misc);
            textColor = Kit.TEXT;
        } else {
            fill.setShader(gradient);
            fill.setAlpha(255);
            canvas.drawRect(rect, fill);
            fill.setShader(null);
            textColor = Kit.DARK_TEXT;
        }

        // 处理中的进度条
        if (progress >= 0) {
            float p = Kit.clamp(progress / 100f, 0f, 1f);
            float barH = Kit.dp(getContext(), 3);
            canvas.drawRect(0, h - barH, w, h, track);
            canvas.drawRect(0, h - barH, w * p, h, highlight);
        }

        // 顶部高光，做出玻璃感
        if (isEnabled() && style == STYLE_PRIMARY) {
            canvas.drawRect(0, 0, w, Kit.dp(getContext(), 1), highlight);
        }
        canvas.restore();

        String t = progress >= 0 ? (label + " " + progress + "%") : label;
        text.setColor(textColor);
        Paint.FontMetrics fm = text.getFontMetrics();
        float baseline = h / 2f - (fm.ascent + fm.descent) / 2f;
        canvas.drawText(t, w / 2f, baseline, text);
        canvas.restore();
    }

    public void setStyle(int s) {
        style = s;
        invalidate();
    }

    private void animateScale(float target) {
        ValueAnimator a = ValueAnimator.ofFloat(scale, target);
        a.setDuration(120);
        a.setInterpolator(new DecelerateInterpolator());
        a.addUpdateListener(new ValueAnimator.AnimatorUpdateListener() {
            @Override
            public void onAnimationUpdate(ValueAnimator va) {
                scale = (float) va.getAnimatedValue();
                invalidate();
            }
        });
        a.start();
    }

    @Override
    public boolean onTouchEvent(MotionEvent e) {
        if (!isEnabled()) {
            // 关键：禁用时也要消费事件并给出提示，否则用户会以为界面卡死
            if (e.getActionMasked() == MotionEvent.ACTION_UP && disabledListener != null) {
                disabledListener.onClick();
            }
            return true;
        }
        switch (e.getActionMasked()) {
            case MotionEvent.ACTION_DOWN:
                down = true;
                animateScale(0.975f);
                return true;
            case MotionEvent.ACTION_UP:
                animateScale(1f);
                if (down && e.getX() >= 0 && e.getX() <= getWidth()
                        && e.getY() >= 0 && e.getY() <= getHeight()) {
                    down = false;
                    if (listener != null) listener.onClick();
                }
                down = false;
                return true;
            case MotionEvent.ACTION_CANCEL:
                down = false;
                animateScale(1f);
                return true;
        }
        return super.onTouchEvent(e);
    }
}
