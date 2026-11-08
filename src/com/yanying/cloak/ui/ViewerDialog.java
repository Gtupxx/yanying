package com.yanying.cloak.ui;

import android.app.Dialog;
import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.Color;
import android.graphics.drawable.ColorDrawable;
import android.os.Handler;
import android.os.Looper;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.view.Window;
import android.view.WindowManager;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.TextView;

/**
 * 全屏看图：双指缩放 / 双击放大 / 点击关闭；
 * 未放大时左右滑动可切换上一张、下一张。
 */
public class ViewerDialog extends Dialog {

    /** 一页一页的图片来源；load() 会在后台线程被调用 */
    public interface Pager {
        int count();

        String caption(int index);

        Bitmap load(int index);
    }

    public interface Sink {
        void onSave(int index);

        void onShare(int index);
    }

    public interface Loader {
        void execute(Runnable r);
    }

    private final Pager pager;
    private final Sink sink;
    private final Loader loader;
    private final Handler ui = new Handler(Looper.getMainLooper());
    private final TextView cap;

    private ZoomView zoom;
    private int index = 0;
    private int gen = 0;
    private int skips = 0;
    private Bitmap current;
    /** 当前页 ±1 的位图缓存（环形），所有权归这里 */
    private final java.util.HashMap<Integer, Bitmap> cache = new java.util.HashMap<>();
    private final java.util.HashSet<Integer> prefetching = new java.util.HashSet<>();

    public ViewerDialog(Context c, Pager pager, int start, Sink sink, Loader loader) {
        super(c, android.R.style.Theme_Black_NoTitleBar_Fullscreen);
        this.pager = pager;
        this.sink = sink;
        this.loader = loader;
        requestWindowFeature(Window.FEATURE_NO_TITLE);

        FrameLayout root = new FrameLayout(c);
        root.setBackgroundColor(0xFF000000);

        zoom = new ZoomView(c);
        zoom.setListener(new ZoomView.Listener() {
            @Override
            public void onTap() {
                dismiss();
            }
        });
        zoom.setSwipeListener(new ZoomView.SwipeListener() {
            @Override
            public void onSwipe(int dir) {
                if (pager.count() > 1) showPage(index + dir, dir);
            }
        });
        root.addView(zoom, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));

        TextView close = Kit.title(c, "✕", 17f, Kit.TEXT);
        close.setGravity(Gravity.CENTER);
        close.setBackground(Kit.round(c, 0x66000000, 20));
        FrameLayout.LayoutParams cp = new FrameLayout.LayoutParams(
                Kit.dp(c, 40), Kit.dp(c, 40));
        cp.gravity = Gravity.TOP | Gravity.END;
        cp.topMargin = Kit.dp(c, 34);
        cp.rightMargin = Kit.dp(c, 18);
        close.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                dismiss();
            }
        });
        root.addView(close, cp);

        LinearLayout bottom = Kit.col(c);
        bottom.setPadding(Kit.dp(c, 20), Kit.dp(c, 12), Kit.dp(c, 20), Kit.dp(c, 22));
        bottom.setBackground(Kit.verticalGradient(c, 0x00000000, 0xCC000000, 0));

        cap = Kit.text(c, "", 12.5f, 0xB3EAF0FA);
        cap.setGravity(Gravity.CENTER);
        bottom.addView(cap);

        if (sink != null) {
            LinearLayout row = Kit.row(c);
            TextView save = pill(c, "保存", true);
            TextView share = pill(c, "分享", false);
            save.setOnClickListener(new View.OnClickListener() {
                @Override
                public void onClick(View v) {
                    final int i = index;
                    dismiss();
                    sink.onSave(i);
                }
            });
            share.setOnClickListener(new View.OnClickListener() {
                @Override
                public void onClick(View v) {
                    final int i = index;
                    dismiss();
                    sink.onShare(i);
                }
            });
            LinearLayout.LayoutParams a = new LinearLayout.LayoutParams(0,
                    ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
            LinearLayout.LayoutParams b = new LinearLayout.LayoutParams(0,
                    ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
            b.leftMargin = Kit.dp(c, 10);
            row.addView(save, a);
            row.addView(share, b);
            LinearLayout.LayoutParams rp = new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            rp.topMargin = Kit.dp(c, 12);
            bottom.addView(row, rp);
        }

        FrameLayout.LayoutParams bp = new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        bp.gravity = Gravity.BOTTOM;
        root.addView(bottom, bp);

        setContentView(root);
        showPage(start);
    }

    private void showPage(int i) {
        showPage(i, 0);
    }

    private void showPage(int i, final int slideDir) {
        final int n = Math.max(1, pager.count());
        index = ((i % n) + n) % n;
        final int g = ++gen;
        String text = pager.caption(index);
        cap.setText(text == null ? "" : text);

        // 已在缓存：同步换页，跟手吸附后不再二次动
        Bitmap cached = cache.get(index);
        if (cached != null && !cached.isRecycled()) {
            applyPage(cached, 0);
            prefetchNeighbors();
            return;
        }

        loader.execute(new Runnable() {
            @Override
            public void run() {
                final Bitmap b = pager.load(index);
                ui.post(new Runnable() {
                    @Override
                    public void run() {
                        if (g != gen) {
                            if (b != null && !b.isRecycled()) b.recycle();
                            return;
                        }
                        if (b == null) {
                            // 坏图跳过，避免停在一张黑屏上
                            if (n > 1 && skips < n - 1) {
                                skips++;
                                showPage(index + 1, slideDir);
                            }
                            return;
                        }
                        skips = 0;
                        cachePut(index, b);
                        applyPage(b, slideDir);
                        prefetchNeighbors();
                    }
                });
            }
        });
    }

    private void applyPage(Bitmap b, int slideDir) {
        if (b == null || b.isRecycled()) return;
        current = b;
        zoom.setBitmap(b);
        zoom.setNeighbors(cacheGet(index - 1), cacheGet(index + 1));
        if (slideDir != 0) {
            // 相邻图未就绪时的兜底：从滑动方向轻推进来
            int w = Math.max(zoom.getWidth(), 1);
            zoom.setTranslationX(slideDir * w * 0.14f);
            zoom.setAlpha(0.35f);
            zoom.animate().translationX(0f).alpha(1f).setDuration(210).start();
        }
    }

    /** 环形取缓存；越界自动回绕 */
    private Bitmap cacheGet(int i) {
        int n = Math.max(1, pager.count());
        if (n <= 1) return null;
        int k = ((i % n) + n) % n;
        Bitmap b = cache.get(k);
        return (b != null && !b.isRecycled()) ? b : null;
    }

    /** 缓存当前页 ±1（环形），其余回收 */
    private void cachePut(int idx, Bitmap b) {
        Bitmap old = cache.put(idx, b);
        if (old != null && old != b && !old.isRecycled()) old.recycle();
        int n = Math.max(1, pager.count());
        java.util.Iterator<java.util.Map.Entry<Integer, Bitmap>> it = cache.entrySet().iterator();
        while (it.hasNext()) {
            java.util.Map.Entry<Integer, Bitmap> e = it.next();
            int d = Math.abs(e.getKey() - index);
            d = Math.min(d, n - d);
            if (d > 1) {
                it.remove();
                if (e.getValue() != b && !e.getValue().isRecycled()) e.getValue().recycle();
            }
        }
    }

    private void prefetchNeighbors() {
        final int n = Math.max(1, pager.count());
        if (n <= 1) return;
        for (int off = -1; off <= 1; off += 2) {
            final int k = ((index + off) % n + n) % n;
            if (k == index) continue;
            Bitmap have = cache.get(k);
            if (have != null && !have.isRecycled()) continue;
            if (!prefetching.add(k)) continue;
            loader.execute(new Runnable() {
                @Override
                public void run() {
                    Bitmap b = null;
                    try {
                        b = pager.load(k);
                    } catch (Throwable ignored) {
                    }
                    final Bitmap bmp = b;
                    ui.post(new Runnable() {
                        @Override
                        public void run() {
                            prefetching.remove(k);
                            if (bmp == null) return;
                            cachePut(k, bmp);
                            int d = Math.abs(k - index);
                            d = Math.min(d, n - d);
                            if (d == 1) zoom.setNeighbors(cacheGet(index - 1), cacheGet(index + 1));
                        }
                    });
                }
            });
        }
        zoom.setNeighbors(cacheGet(index - 1), cacheGet(index + 1));
    }

    private TextView pill(Context c, String text, boolean primary) {
        TextView t = Kit.title(c, text, 14f, primary ? Kit.DARK_TEXT : Kit.TEXT);
        t.setGravity(Gravity.CENTER);
        t.setPadding(0, Kit.dp(c, 13), 0, Kit.dp(c, 13));
        t.setBackground(primary
                ? Kit.gradient(c, Kit.ACCENT_GRADIENT, 16)
                : Kit.stroke(c, 0x22FFFFFF, 0x33FFFFFF, 16));
        t.setClickable(true);
        return t;
    }

    @Override
    public void show() {
        super.show();
        Window w = getWindow();
        if (w != null) {
            w.setBackgroundDrawable(new ColorDrawable(Color.BLACK));
            w.setLayout(WindowManager.LayoutParams.MATCH_PARENT,
                    WindowManager.LayoutParams.MATCH_PARENT);
        }
    }
}
