package com.yanying.cloak.ui;

import android.app.Dialog;
import android.content.Context;
import android.graphics.Color;
import android.graphics.drawable.ColorDrawable;
import android.media.MediaPlayer;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.view.Window;
import android.view.WindowManager;
import android.widget.FrameLayout;
import android.widget.MediaController;
import android.widget.TextView;
import android.widget.VideoView;

import java.io.File;

/** 全屏播放提取出来的视频。 */
public class VideoDialog extends Dialog {

    private VideoView video;

    public VideoDialog(Context c, File file) {
        super(c, android.R.style.Theme_Black_NoTitleBar_Fullscreen);
        requestWindowFeature(Window.FEATURE_NO_TITLE);

        FrameLayout root = new FrameLayout(c);
        root.setBackgroundColor(0xFF000000);

        video = new VideoView(c);
        MediaController mc = new MediaController(c);
        mc.setAnchorView(video);
        video.setMediaController(mc);
        video.setOnPreparedListener(new MediaPlayer.OnPreparedListener() {
            @Override
            public void onPrepared(MediaPlayer mp) {
                mp.setLooping(false);
                video.start();
            }
        });
        video.setVideoPath(file.getAbsolutePath());

        FrameLayout.LayoutParams vp = new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        vp.gravity = Gravity.CENTER;
        root.addView(video, vp);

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

        setContentView(root);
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

    @Override
    protected void onStop() {
        super.onStop();
        if (video != null) video.stopPlayback();
    }
}
