package com.yanying.cloak.ui;

import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Matrix;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.RectF;
import android.view.MotionEvent;
import android.view.ScaleGestureDetector;
import android.view.View;

/** 可双指缩放 / 拖动 / 双击放大的图片查看控件。 */
public class ZoomView extends View {

    private final Paint paint = new Paint(Paint.FILTER_BITMAP_FLAG | Paint.ANTI_ALIAS_FLAG);
    private final Matrix m = new Matrix();
    private final RectF box = new RectF();
    private Bitmap bmp;

    private float baseScale = 1f;
    private float scale = 1f;
    private float tx = 0f, ty = 0f;
    private float lastX, lastY;
    private boolean dragging;

    private ScaleGestureDetector scaleDetector;
    private android.view.GestureDetector tapDetector;

    public ZoomView(Context c) {
        super(c);
        paint.setFilterBitmap(true);
        scaleDetector = new ScaleGestureDetector(c, new ScaleGestureDetector.SimpleOnScaleGestureListener() {
            @Override
            public boolean onScale(ScaleGestureDetector d) {
                float target = Kit.clamp(scale * d.getScaleFactor(), baseScale, baseScale * 8f);
                if (target != scale) {
                    scale = target;
                    clampPan();
                    invalidate();
                }
                return true;
            }
        });
        tapDetector = new android.view.GestureDetector(c,
                new android.view.GestureDetector.SimpleOnGestureListener() {
                    @Override
                    public boolean onDoubleTap(MotionEvent e) {
                        if (scale > baseScale * 1.05f) {
                            scale = baseScale;
                            tx = ty = 0;
                        } else {
                            scale = baseScale * 2.5f;
                        }
                        clampPan();
                        invalidate();
                        return true;
                    }

                    @Override
                    public boolean onSingleTapConfirmed(MotionEvent e) {
                        if (listener != null) listener.onTap();
                        return true;
                    }
                });
    }

    public interface Listener {
        void onTap();
    }

    private Listener listener;

    public void setListener(Listener l) {
        listener = l;
    }

    /** 未放大时左右滑动切换上一张/下一张 */
    public interface SwipeListener {
        void onSwipe(int dir);
    }

    private SwipeListener swipeListener;
    private float downX, downY;

    // 跟手分页
    private Bitmap nbPrev, nbNext;          // 相邻页，宿主缓存持有
    private float pageX;
    private boolean paging;
    private android.view.VelocityTracker vt;
    private android.animation.ValueAnimator settleAnim;

    public void setSwipeListener(SwipeListener l) {
        swipeListener = l;
    }

    public void setNeighbors(Bitmap prev, Bitmap next) {
        nbPrev = prev;
        nbNext = next;
        invalidate();
    }

    public void setBitmap(Bitmap b) {
        bmp = b;
        scale = 1f;
        tx = ty = 0f;
        pageX = 0f;
        requestLayout();
        invalidate();
    }

    @Override
    protected void onSizeChanged(int w, int h, int ow, int oh) {
        super.onSizeChanged(w, h, ow, oh);
        baseScale = 1f;
        scale = 1f;
        tx = ty = 0f;
    }

    private void computeBase() {
        if (bmp == null || getWidth() == 0 || getHeight() == 0) return;
        baseScale = Math.min(getWidth() / (float) bmp.getWidth(), getHeight() / (float) bmp.getHeight());
        if (baseScale <= 0) baseScale = 1f;
    }

    private void clampPan() {
        if (bmp == null) return;
        float dw = bmp.getWidth() * baseScale * scale;
        float dh = bmp.getHeight() * baseScale * scale;
        float maxX = Math.max(0, (dw - getWidth()) / 2f);
        float maxY = Math.max(0, (dh - getHeight()) / 2f);
        tx = Math.max(-maxX, Math.min(maxX, tx));
        ty = Math.max(-maxY, Math.min(maxY, ty));
    }

    @Override
    protected void onDraw(Canvas canvas) {
        if (bmp == null) return;
        if (pageX != 0f) {
            // 跟手分页：相邻页从两侧实时露出
            if (pageX > 0f && nbPrev != null) drawPage(canvas, nbPrev, pageX - getWidth());
            if (pageX < 0f && nbNext != null) drawPage(canvas, nbNext, pageX + getWidth());
            drawPage(canvas, bmp, pageX);
        } else {
            computeBase();
            drawPage(canvas, bmp, 0f);
        }
    }

    /** 画一页（各自按自身比例适配），dx 为分页横向偏移 */
    private void drawPage(Canvas canvas, Bitmap b, float dx) {
        if (b == null || b.isRecycled() || getWidth() == 0 || getHeight() == 0) return;
        float bs = Math.min(getWidth() / (float) b.getWidth(), getHeight() / (float) b.getHeight());
        float s = bs * scale;
        float dw = b.getWidth() * s, dh = b.getHeight() * s;
        m.reset();
        m.postScale(s, s);
        m.postTranslate((getWidth() - dw) / 2f + tx + dx, (getHeight() - dh) / 2f + ty);
        canvas.drawBitmap(b, m, paint);
    }

    @Override
    public boolean onTouchEvent(MotionEvent e) {
        scaleDetector.onTouchEvent(e);
        tapDetector.onTouchEvent(e);
        if (vt == null) vt = android.view.VelocityTracker.obtain();
        switch (e.getActionMasked()) {
            case MotionEvent.ACTION_DOWN:
                downX = e.getX();
                downY = e.getY();
                paging = false;
                pageX = 0f;
                vt.clear();
                vt.addMovement(e);
                if (scale > 1.02f) {
                    dragging = true;
                    lastX = e.getX();
                    lastY = e.getY();
                }
                return true;

            case MotionEvent.ACTION_MOVE:
                vt.addMovement(e);
                if (dragging && !scaleDetector.isInProgress()) {
                    tx += e.getX() - lastX;
                    ty += e.getY() - lastY;
                    lastX = e.getX();
                    lastY = e.getY();
                    clampPan();
                    invalidate();
                } else if (!dragging && !scaleDetector.isInProgress()) {
                    float dx = e.getX() - downX;
                    float dy = e.getY() - downY;
                    if (!paging && Math.abs(dx) > Kit.dp(getContext(), 6)
                            && Math.abs(dx) > Math.abs(dy)) {
                        paging = true;
                    }
                    if (paging) {
                        float d = dx;
                        if ((d > 0 && nbPrev == null) || (d < 0 && nbNext == null)) d *= 0.32f;
                        pageX = d;
                        invalidate();
                    }
                }
                return true;

            case MotionEvent.ACTION_POINTER_DOWN:
                dragging = false;
                if (paging) {
                    paging = false;
                    settleTo(0f, null);
                }
                return true;

            case MotionEvent.ACTION_UP:
                vt.addMovement(e);
                dragging = false;
                if (paging) {
                    paging = false;
                    settlePage();
                }
                return true;

            case MotionEvent.ACTION_CANCEL:
                dragging = false;
                if (paging) {
                    paging = false;
                    settleTo(0f, null);
                }
                return true;
        }
        return super.onTouchEvent(e);
    }

    /** 松手：按距离 + 速度吸附到上一张/下一张 */
    private void settlePage() {
        float w = Math.max(getWidth(), 1);
        float vx = 0f;
        if (vt != null) {
            vt.computeCurrentVelocity(1000);
            vx = vt.getXVelocity();
        }
        boolean toNext = pageX < -w * 0.20f || vx < -650f;
        boolean toPrev = pageX > w * 0.20f || vx > 650f;
        if (toNext && nbNext != null) {
            settleTo(-w, () -> {
                bmp = nbNext;
                nbNext = null;
                pageX = 0f;
                requestLayout();
                invalidate();
                if (swipeListener != null) swipeListener.onSwipe(1);
            });
            return;
        }
        if (toPrev && nbPrev != null) {
            settleTo(w, () -> {
                bmp = nbPrev;
                nbPrev = null;
                pageX = 0f;
                requestLayout();
                invalidate();
                if (swipeListener != null) swipeListener.onSwipe(-1);
            });
            return;
        }
        settleTo(0f, null);
    }

    private void settleTo(float target, final Runnable end) {
        if (settleAnim != null) settleAnim.cancel();
        final float from = pageX;
        final android.animation.ValueAnimator va = android.animation.ValueAnimator.ofFloat(0f, 1f);
        va.setDuration(200);
        va.setInterpolator(new android.view.animation.DecelerateInterpolator(1.8f));
        va.addUpdateListener(a -> {
            float t = (Float) a.getAnimatedValue();
            pageX = from + (target - from) * t;
            invalidate();
        });
        va.addListener(new android.animation.AnimatorListenerAdapter() {
            @Override
            public void onAnimationEnd(android.animation.Animator a) {
                if (settleAnim != va) return;
                settleAnim = null;
                pageX = target;
                if (end != null) end.run();
                else invalidate();
            }
        });
        settleAnim = va;
        va.start();
    }
}
