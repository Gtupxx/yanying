package com.yanying.cloak.ui;

import android.animation.Animator;
import android.animation.AnimatorListenerAdapter;
import android.animation.ValueAnimator;
import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Matrix;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.RectF;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewConfiguration;
import android.view.animation.DecelerateInterpolator;

/**
 * 圆角预览框，三种状态：空（虚线提示）/ 图片（居中裁剪）/ 文件（名称+大小）。
 */
public class Preview extends View {

    private static final int EMPTY = 0, IMAGE = 1, FILE = 2;

    private final Paint bmpPaint = new Paint(Paint.FILTER_BITMAP_FLAG | Paint.ANTI_ALIAS_FLAG);
    private final Paint border = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint fill = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint icon = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint t1 = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint t2 = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint badge = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final RectF rect = new RectF();
    private final Path clip = new Path();
    private final Matrix matrix = new Matrix();

    private int mode = EMPTY;
    private Bitmap bitmap;
    private String hint = "点击选择图片";
    private String sub = "JPG · PNG · WebP";
    private String fileName;
    private String fileSize;
    private String corner;
    private boolean autoHeight;

    /** 左右滑动回调：dir = +1 下一张，-1 上一张 */
    public interface SwipeListener {
        void onSwipe(int dir);
    }

    private SwipeListener swipeListener;
    private float downX, downY;
    private long downTime;

    // 手势方向锁：0 未定 / 1 横向(自己处理) / 2 纵向(交给外层滚动)
    private static final int DIR_NONE = 0, DIR_H = 1, DIR_V = 2;
    private int dir = DIR_NONE;

    // 换图滑动动画
    private Bitmap animFrom;
    private int animDir;
    private boolean animating;
    private float animP = 1f;
    private ValueAnimator anim;

    // 跟手分页
    private Bitmap neighborPrev, neighborNext;   // 由宿主持有，这里只引用
    private float dragX;
    private android.view.VelocityTracker vt;
    private ValueAnimator settleAnim;

    public void setSwipeListener(SwipeListener l) {
        swipeListener = l;
    }

    /** 相邻页（由宿主缓存持有，Preview 不回收） */
    public void setNeighbors(Bitmap prev, Bitmap next) {
        if (neighborPrev != prev) neighborPrev = prev;
        if (neighborNext != next) neighborNext = next;
        invalidate();
    }

    @Override
    public boolean onTouchEvent(MotionEvent e) {
        if (!isEnabled()) return false;
        switch (e.getActionMasked()) {
            case MotionEvent.ACTION_DOWN:
                downX = e.getX();
                downY = e.getY();
                downTime = android.os.SystemClock.uptimeMillis();
                dir = DIR_NONE;
                dragX = 0f;
                if (vt == null) vt = android.view.VelocityTracker.obtain(); else vt.clear();
                vt.addMovement(e);
                // 先锁住外层 ScrollView：否则它会在我们判定方向之前就按 touchSlop 把
                // 手势抢走，导致"想横滑却变成上下滚"
                if (getParent() != null) getParent().requestDisallowInterceptTouchEvent(true);
                return true;

            case MotionEvent.ACTION_MOVE: {
                if (vt != null) vt.addMovement(e);
                float dx = e.getX() - downX;
                float dy = e.getY() - downY;
                if (dir == DIR_NONE) {
                    float slop = ViewConfiguration.get(getContext()).getScaledTouchSlop();
                    if (Math.abs(dx) > slop || Math.abs(dy) > slop) {
                        if (Math.abs(dx) >= Math.abs(dy)) {
                            dir = DIR_H;
                        } else {
                            dir = DIR_V;
                            if (getParent() != null) getParent().requestDisallowInterceptTouchEvent(false);
                        }
                    }
                }
                if (dir == DIR_H) {
                    float d = dx;
                    // 没有相邻图的那一侧给阻尼，避免拖出空白
                    if ((d > 0 && neighborPrev == null) || (d < 0 && neighborNext == null)) d *= 0.32f;
                    dragX = d;
                    invalidate();
                }
                return true;
            }

            case MotionEvent.ACTION_UP: {
                if (vt != null) vt.addMovement(e);
                if (dir == DIR_H) {
                    settle();
                } else if (dir == DIR_NONE) {
                    // 自己判长按：onTouchEvent 吃了事件，系统不会给我们长按回调
                    if (android.os.SystemClock.uptimeMillis() - downTime > 550 && hasOnLongClickListeners()) {
                        performLongClick();
                    } else {
                        performClick();
                    }
                }
                dir = DIR_NONE;
                if (getParent() != null) getParent().requestDisallowInterceptTouchEvent(false);
                return true;
            }

            case MotionEvent.ACTION_CANCEL:
                if (dir == DIR_H) settleTo(0f, null);
                dir = DIR_NONE;
                if (getParent() != null) getParent().requestDisallowInterceptTouchEvent(false);
                return true;
        }
        return super.onTouchEvent(e);
    }

    /** 松手：按拖动距离 + 甩动速度决定吸附到哪一页 */
    private void settle() {
        float w = Math.max(getWidth(), 1);
        float vx = 0f;
        if (vt != null) {
            vt.computeCurrentVelocity(1000);
            vx = vt.getXVelocity();
        }
        boolean toNext = dragX < -w * 0.22f || vx < -620f;
        boolean toPrev = dragX > w * 0.22f || vx > 620f;
        if (toNext && neighborNext != null) {
            settleTo(-w, () -> {
                Bitmap nb = neighborNext;
                if (nb != null) {
                    bitmap = nb;
                    neighborNext = null;
                }
                dragX = 0f;
                requestLayout();
                invalidate();
                if (swipeListener != null) swipeListener.onSwipe(1);
            });
            return;
        }
        if (toPrev && neighborPrev != null) {
            settleTo(w, () -> {
                Bitmap nb = neighborPrev;
                if (nb != null) {
                    bitmap = nb;
                    neighborPrev = null;
                }
                dragX = 0f;
                requestLayout();
                invalidate();
                if (swipeListener != null) swipeListener.onSwipe(-1);
            });
            return;
        }
        // 相邻图还没准备好（或坏图），退回原位，由宿主的动画路径接手
        if ((toNext || toPrev) && swipeListener != null && Math.abs(dragX) > w * 0.32f) {
            int d = toNext ? 1 : -1;
            dragX = 0f;
            invalidate();
            swipeListener.onSwipe(d);
            return;
        }
        settleTo(0f, null);
    }

    private void settleTo(float target, final Runnable end) {
        if (settleAnim != null) settleAnim.cancel();
        final float from = dragX;
        final ValueAnimator va = ValueAnimator.ofFloat(0f, 1f);
        va.setDuration(200);
        va.setInterpolator(new DecelerateInterpolator(1.8f));
        va.addUpdateListener(a -> {
            float t = (Float) a.getAnimatedValue();
            dragX = from + (target - from) * t;
            invalidate();
        });
        va.addListener(new AnimatorListenerAdapter() {
            @Override
            public void onAnimationEnd(Animator a) {
                if (settleAnim != va) return;
                settleAnim = null;
                dragX = target;
                if (end != null) end.run();
                else invalidate();
            }
        });
        settleAnim = va;
        va.start();
    }

    @Override
    public boolean performClick() {
        super.performClick();
        return true;
    }

    public Preview(Context c) {
        super(c);
        float d = c.getResources().getDisplayMetrics().scaledDensity;
        t1.setTypeface(Kit.medium());
        t1.setTextSize(14f * d);
        t1.setTextAlign(Paint.Align.CENTER);
        t1.setColor(Kit.TEXT);
        t2.setTextSize(11.5f * d);
        t2.setTextAlign(Paint.Align.CENTER);
        t2.setColor(Kit.TEXT3);
        t2.setTypeface(Kit.regular());
        icon.setStyle(Paint.Style.STROKE);
        border.setStyle(Paint.Style.STROKE);
        border.setStrokeWidth(Kit.dp(c, 1));
        border.setColor(Kit.STROKE);
        badge.setColor(0x99000000);
        setClickable(true);
    }

    public void setEmpty(String hint, String sub) {
        this.mode = EMPTY;
        this.hint = hint;
        this.sub = sub;
        recycleBitmap();
        this.fileName = null;
        requestLayout();
        invalidate();
    }

    /** 清掉引用即可 —— 位图所有权统一归宿主缓存，这里绝不 recycle，避免双重释放 */
    private void recycleBitmap() {
        cancelAnim();
        bitmap = null;
    }

    /** 相册翻页/普通设图统一入口（不接管所有权） */
    public void setPage(Bitmap b, String cornerText) {
        if (bitmap != b) {
            cancelAnim();
            bitmap = null;
            dragX = 0f;
        }
        this.mode = IMAGE;
        this.bitmap = b;
        this.corner = cornerText;
        requestLayout();
        invalidate();
    }

    /** 动画途中被打断：立刻收尾（不回收位图，所有权归宿主） */
    private void cancelAnim() {
        if (anim != null) {
            anim.cancel();
            anim = null;
        }
        animFrom = null;
        animating = false;
        animP = 1f;
    }

    public void setBitmap(Bitmap b, String cornerText) {
        if (bitmap != b) recycleBitmap();
        this.mode = IMAGE;
        this.bitmap = b;
        this.corner = cornerText;
        requestLayout();
        invalidate();
    }

    /**
     * 带滑动动画地换图。
     *
     * @param dir +1 表示切到下一张（新图从右侧滑入），-1 表示上一张
     */
    public void setBitmapAnimated(Bitmap b, String cornerText, int dir) {
        if (dir == 0 || bitmap == null || bitmap == b || b == null) {
            setBitmap(b, cornerText);
            return;
        }
        cancelAnim();
        animFrom = bitmap;          // 暂存旧帧，动画结束后再回收
        animDir = dir;
        animP = 0f;
        animating = true;
        this.mode = IMAGE;
        this.bitmap = b;
        this.corner = cornerText;
        invalidate();

        final ValueAnimator va = ValueAnimator.ofFloat(0f, 1f);
        va.setDuration(240);
        va.setInterpolator(new DecelerateInterpolator(1.6f));
        va.addUpdateListener(new ValueAnimator.AnimatorUpdateListener() {
            @Override
            public void onAnimationUpdate(ValueAnimator a) {
                animP = (Float) a.getAnimatedValue();
                invalidate();
            }
        });
        va.addListener(new AnimatorListenerAdapter() {
            @Override
            public void onAnimationEnd(Animator a) {
                if (anim != va) return;      // 已经被新的动画顶掉了
                animating = false;
                animP = 1f;
                animFrom = null;             // 不回收，所有权归宿主
                anim = null;
                requestLayout();             // 新高宽按新图重新量
                invalidate();
            }
        });
        anim = va;
        va.start();
    }

    /** 高度按图片比例自适应（完整显示，不裁切） */
    public void setAutoHeight(boolean b) {
        autoHeight = b;
        requestLayout();
        invalidate();
    }

    public void setFile(String name, String size, String cornerText) {
        this.mode = FILE;
        this.fileName = name;
        this.fileSize = size;
        this.corner = cornerText;
        recycleBitmap();
        invalidate();
    }

    public Bitmap getBitmap() {
        return bitmap;
    }

    public boolean isEmpty() {
        return mode == EMPTY;
    }

    @Override
    protected void onMeasure(int wSpec, int hSpec) {
        int w = MeasureSpec.getSize(wSpec);
        int h;
        // 动画中沿用旧图尺寸，避免高度在滑动中途突然跳变
        Bitmap ref = (animating && animFrom != null) ? animFrom : bitmap;
        if (autoHeight && mode == IMAGE && ref != null
                && ref.getWidth() > 0 && ref.getHeight() > 0) {
            h = Math.round(w * (float) ref.getHeight() / ref.getWidth());
            h = Math.max(Kit.dp(getContext(), 150), Math.min(Kit.dp(getContext(), 430), h));
        } else {
            h = resolveSize(Kit.dp(getContext(), 172), hSpec);
        }
        setMeasuredDimension(w, h);
    }

    /** 按当前屏幕区域绘制一张图，dx 为额外横向偏移（用于滑动动画） */
    private void drawFit(Canvas canvas, Bitmap b, int w, int h, float dx) {
        if (b == null || b.isRecycled()) return;
        float sc = autoHeight
                ? Math.min(w / (float) b.getWidth(), h / (float) b.getHeight())
                : Math.min(Math.max(w / (float) b.getWidth(), h / (float) b.getHeight()), 3f);
        float dw = b.getWidth() * sc, dh = b.getHeight() * sc;
        matrix.setScale(sc, sc);
        matrix.postTranslate((w - dw) / 2f + dx, (h - dh) / 2f);
        canvas.drawBitmap(b, matrix, bmpPaint);
    }

    @Override
    protected void onDraw(Canvas canvas) {
        final int w = getWidth(), h = getHeight();
        final float rad = Kit.dp(getContext(), 20);
        rect.set(0, 0, w, h);
        clip.reset();
        clip.addRoundRect(rect, rad, rad, Path.Direction.CW);

        if (mode == EMPTY) {
            fill.setColor(0x0AFFFFFF);
            fill.setStyle(Paint.Style.FILL);
            canvas.drawRoundRect(rect, rad, rad, fill);
            // 虚线边框
            border.setPathEffect(new android.graphics.DashPathEffect(
                    new float[]{Kit.dp(getContext(), 6), Kit.dp(getContext(), 5)}, 0));
            border.setColor(0x33FFFFFF);
            canvas.drawRoundRect(inset(rect, Kit.dp(getContext(), 0.8f)), rad, rad, border);
            border.setPathEffect(null);

            float cy = h / 2f - Kit.dp(getContext(), 14);
            drawPhotoIcon(canvas, w / 2f, cy, Kit.dp(getContext(), 40));
            canvas.drawText(hint, w / 2f, h / 2f + Kit.dp(getContext(), 26), t1);
            if (sub != null) canvas.drawText(sub, w / 2f, h / 2f + Kit.dp(getContext(), 46), t2);
        } else if (mode == IMAGE && bitmap != null) {
            fill.setStyle(Paint.Style.FILL);
            fill.setColor(0x14FFFFFF);
            canvas.drawRoundRect(rect, rad, rad, fill);
            canvas.save();
            canvas.clipPath(clip);
            if (dragX != 0f) {
                // 跟手分页：当前图跟手指走，相邻图从两侧露出来
                if (dragX > 0 && neighborPrev != null) drawFit(canvas, neighborPrev, w, h, dragX - w);
                if (dragX < 0 && neighborNext != null) drawFit(canvas, neighborNext, w, h, dragX + w);
                drawFit(canvas, bitmap, w, h, dragX);
            } else if (animating && animFrom != null && animP < 1f) {
                // 相邻图未就绪时的兜底动画
                drawFit(canvas, animFrom, w, h, -animDir * animP * w);
                drawFit(canvas, bitmap, w, h, animDir * (1f - animP) * w);
            } else {
                drawFit(canvas, bitmap, w, h, 0);
            }
            canvas.restore();
            canvas.drawRoundRect(inset(rect, Kit.dp(getContext(), 0.5f)), rad, rad, border);
        } else if (mode == FILE) {
            fill.setColor(0x0CFFFFFF);
            fill.setStyle(Paint.Style.FILL);
            canvas.drawRoundRect(rect, rad, rad, fill);
            canvas.drawRoundRect(inset(rect, Kit.dp(getContext(), 0.8f)), rad, rad, border);
            drawFileIcon(canvas, w / 2f, h / 2f - Kit.dp(getContext(), 22), Kit.dp(getContext(), 36));
            t1.setColor(Kit.TEXT);
            canvas.drawText(ellipsize(fileName, w - Kit.dp(getContext(), 40)), w / 2f,
                    h / 2f + Kit.dp(getContext(), 26), t1);
            if (fileSize != null) {
                canvas.drawText(fileSize, w / 2f, h / 2f + Kit.dp(getContext(), 46), t2);
            }
        }

        // 右下角信息胶囊
        if (corner != null && mode != EMPTY) {
            t2.setColor(0xFFEAF0FA);
            float tw = t2.measureText(corner);
            float padH = Kit.dp(getContext(), 8), padV = Kit.dp(getContext(), 4);
            float by = h - Kit.dp(getContext(), 10);
            RectF b = new RectF(w - tw - padH * 2 - Kit.dp(getContext(), 10), by - t2.getTextSize() - padV,
                    w - Kit.dp(getContext(), 10), by);
            canvas.drawRoundRect(b, b.height() / 2f, b.height() / 2f, badge);
            canvas.drawText(corner, b.centerX(), by - padV - (t2.getFontMetrics().descent), t2);
            t2.setColor(Kit.TEXT3);
        }
    }

    private RectF inset(RectF r, float d) {
        return new RectF(r.left + d, r.top + d, r.right - d, r.bottom - d);
    }

    private String ellipsize(String s, float maxW) {
        if (s == null) return "";
        if (t1.measureText(s) <= maxW) return s;
        String ell = "…";
        int n = s.length();
        while (n > 1 && t1.measureText(s.substring(0, n) + ell) > maxW) n--;
        return s.substring(0, n) + ell;
    }

    private void drawPhotoIcon(Canvas c, float cx, float cy, float size) {
        icon.setColor(0x66FFFFFF);
        icon.setStyle(Paint.Style.STROKE);
        icon.setStrokeWidth(size * 0.07f);
        float h = size * 0.78f;
        RectF r = new RectF(cx - size / 2f, cy - h / 2f, cx + size / 2f, cy + h / 2f);
        float rad = size * 0.16f;
        c.drawRoundRect(r, rad, rad, icon);
        Path p = new Path();
        p.moveTo(r.left + size * 0.12f, r.bottom - size * 0.14f);
        p.lineTo(r.left + size * 0.36f, r.top + size * 0.42f);
        p.lineTo(r.left + size * 0.56f, r.bottom - size * 0.26f);
        p.lineTo(r.left + size * 0.70f, r.top + size * 0.55f);
        p.lineTo(r.right - size * 0.10f, r.bottom - size * 0.14f);
        c.drawPath(p, icon);
        icon.setStyle(Paint.Style.FILL);
        c.drawCircle(r.right - size * 0.24f, r.top + size * 0.24f, size * 0.075f, icon);
    }

    private void drawFileIcon(Canvas c, float cx, float cy, float size) {
        icon.setColor(0x88FFFFFF);
        icon.setStyle(Paint.Style.STROKE);
        icon.setStrokeWidth(size * 0.07f);
        float w = size * 0.74f, h = size;
        RectF r = new RectF(cx - w / 2f, cy - h / 2f, cx + w / 2f, cy + h / 2f);
        float fold = size * 0.26f;
        Path p = new Path();
        p.moveTo(r.left, r.top + fold * 0.6f);
        p.lineTo(r.left + fold * 0.6f, r.top);
        p.lineTo(r.right - fold, r.top);
        p.lineTo(r.right, r.top + fold);
        p.lineTo(r.right, r.bottom);
        p.lineTo(r.left, r.bottom);
        p.close();
        c.drawPath(p, icon);
        Path f = new Path();
        f.moveTo(r.right - fold, r.top);
        f.lineTo(r.right - fold, r.top + fold);
        f.lineTo(r.right, r.top + fold);
        c.drawPath(f, icon);
        icon.setStrokeWidth(size * 0.055f);
        for (int i = 1; i <= 2; i++) {
            float y = r.top + fold + (r.height() - fold) * (0.18f * i + 0.18f);
            c.drawLine(r.left + size * 0.14f, y, r.right - size * 0.14f, y, icon);
        }
    }
}
