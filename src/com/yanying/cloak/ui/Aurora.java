package com.yanying.cloak.ui;

import android.animation.ValueAnimator;
import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.RadialGradient;
import android.graphics.Shader;
import android.view.View;
import android.view.animation.LinearInterpolator;

/** 缓慢流动的极光背景：三团径向光晕，纯 Canvas 绘制，开销极小。 */
public class Aurora extends View {

    private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Shader[] shaders = new Shader[3];
    private final float[] radius = new float[3];
    private float t = 0f;
    private ValueAnimator anim;

    private static final int[][] BLOBS = {
            // {颜色, 基准x比例, 基准y比例, 半径比例, x振幅, y振幅}
            {0x3035E0B0, 18, 8, 62, 6, 4},
            {0x2E6C8BFF, 96, 26, 58, 5, 5},
            {0x1EFF9F6E, 55, 64, 66, 7, 4},
    };

    public Aurora(Context c) {
        super(c);
        setLayerType(LAYER_TYPE_NONE, null);
    }

    @Override
    protected void onSizeChanged(int w, int h, int ow, int oh) {
        super.onSizeChanged(w, h, ow, oh);
        for (int i = 0; i < 3; i++) {
            radius[i] = Math.max(w, h) * BLOBS[i][3] / 100f;
            int color = BLOBS[i][0];
            shaders[i] = new RadialGradient(0, 0, radius[i],
                    new int[]{color, (color & 0x00FFFFFF)},
                    new float[]{0f, 1f}, Shader.TileMode.CLAMP);
        }
    }

    @Override
    protected void onDraw(Canvas canvas) {
        final int w = getWidth(), h = getHeight();
        if (w == 0 || h == 0) return;
        double a = t * Math.PI * 2;
        for (int i = 0; i < 3; i++) {
            if (shaders[i] == null) continue;
            float cx = w * BLOBS[i][1] / 100f + (float) Math.sin(a + i * 1.7) * w * BLOBS[i][4] / 100f;
            float cy = h * BLOBS[i][2] / 100f + (float) Math.cos(a * 0.8 + i) * h * BLOBS[i][5] / 100f;
            canvas.save();
            canvas.translate(cx, cy);
            paint.setShader(shaders[i]);
            canvas.drawCircle(0, 0, radius[i], paint);
            canvas.restore();
        }
        paint.setShader(null);
    }

    private void startAnim() {
        if (anim != null) return;
        anim = ValueAnimator.ofFloat(0f, 1f);
        anim.setDuration(34000);
        anim.setRepeatCount(ValueAnimator.INFINITE);
        anim.setInterpolator(new LinearInterpolator());
        anim.addUpdateListener(new ValueAnimator.AnimatorUpdateListener() {
            @Override
            public void onAnimationUpdate(ValueAnimator va) {
                float f = va.getAnimatedFraction();
                // 极光是缓慢漂移，不需要 60fps；限制到约 7fps，省 GPU/耗电
                if (Math.abs(f - t) < 0.004f) return;
                t = f;
                invalidate();
            }
        });
        anim.start();
    }

    @Override
    protected void onAttachedToWindow() {
        super.onAttachedToWindow();
        startAnim();
    }

    @Override
    protected void onDetachedFromWindow() {
        super.onDetachedFromWindow();
        if (anim != null) {
            anim.cancel();
            anim = null;
        }
    }

    @Override
    protected void onWindowVisibilityChanged(int visibility) {
        super.onWindowVisibilityChanged(visibility);
        if (anim != null) {
            if (visibility == VISIBLE) anim.resume();
            else anim.pause();
        }
    }
}
