package com.yanying.cloak.ui;

import android.content.Context;
import android.graphics.drawable.GradientDrawable;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.view.animation.DecelerateInterpolator;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.TextView;

/** 底部浮动提示，滑入淡出。 */
public final class Snack {

    private Snack() {}

    public static void show(ViewGroup root, String msg, boolean error) {
        final Context c = root.getContext();
        TextView tv = Kit.text(c, msg, 13.5f, Kit.TEXT);
        tv.setTypeface(Kit.medium());
        tv.setGravity(Gravity.CENTER);
        int padH = Kit.dp(c, 18), padV = Kit.dp(c, 13);
        tv.setPadding(padH, padV, padH, padV);
        GradientDrawable bg = Kit.round(c, error ? 0xFF3A1E22 : 0xFF1B2430,
                Kit.dp(c, 26) / Kit.density(c));
        bg.setStroke(Kit.dp(c, 1), error ? 0x66FF6E6E : 0x33FFFFFF);
        tv.setBackground(bg);
        tv.setElevation(Kit.dp(c, 8));

        FrameLayout.LayoutParams lp = new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        lp.gravity = Gravity.BOTTOM | Gravity.CENTER_HORIZONTAL;
        lp.bottomMargin = Kit.dp(c, 34);
        lp.leftMargin = lp.rightMargin = Kit.dp(c, 24);
        tv.setTranslationY(Kit.dp(c, 40));
        tv.setAlpha(0f);
        root.addView(tv, lp);

        tv.animate().alpha(1f).translationY(0f).setDuration(220)
                .setInterpolator(new DecelerateInterpolator()).start();
        tv.postDelayed(new Runnable() {
            @Override
            public void run() {
                tv.animate().alpha(0f).translationY(Kit.dp(c, 30)).setDuration(200)
                        .withEndAction(new Runnable() {
                            @Override
                            public void run() {
                                if (tv.getParent() != null) root.removeView(tv);
                            }
                        }).start();
            }
        }, 2300);
    }
}
