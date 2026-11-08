package com.yanying.cloak.ui;

import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Matrix;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.RectF;
import android.view.View;

/** 相册里的一格：圆角缩略图 + 左下角说明。 */
public class AlbumCell extends View {

    private final Paint bmpPaint = new Paint(Paint.FILTER_BITMAP_FLAG | Paint.ANTI_ALIAS_FLAG);
    private final Paint scrim = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint border = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint text = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final RectF rect = new RectF();
    private final Path clip = new Path();
    private final Matrix matrix = new Matrix();

    private Bitmap bmp;
    private String caption;

    public AlbumCell(Context c) {
        super(c);
        setClickable(true);
        float d = c.getResources().getDisplayMetrics().scaledDensity;
        text.setTypeface(Kit.medium());
        text.setTextSize(10f * d);
        text.setColor(0xFFEAF0FA);
        border.setStyle(Paint.Style.STROKE);
        border.setStrokeWidth(Kit.dp(c, 1));
        border.setColor(Kit.STROKE);
    }

    public void setBitmap(Bitmap b) {
        bmp = b;
        invalidate();
    }

    public void setCaption(String s) {
        caption = s;
        invalidate();
    }

    @Override
    protected void onMeasure(int wSpec, int hSpec) {
        int w = MeasureSpec.getSize(wSpec);
        setMeasuredDimension(w, w);
    }

    @Override
    protected void onDraw(Canvas canvas) {
        final int w = getWidth();
        final float rad = Kit.dp(getContext(), 14);
        rect.set(0, 0, w, w);
        clip.reset();
        clip.addRoundRect(rect, rad, rad, Path.Direction.CW);

        if (bmp == null) {
            scrim.setColor(0x14FFFFFF);
            canvas.drawRoundRect(rect, rad, rad, scrim);
            return;
        }

        canvas.save();
        canvas.clipPath(clip);
        float sc = Math.max(w / (float) bmp.getWidth(), w / (float) bmp.getHeight());
        float dw = bmp.getWidth() * sc, dh = bmp.getHeight() * sc;
        matrix.setScale(sc, sc);
        matrix.postTranslate((w - dw) / 2f, (w - dh) / 2f);
        canvas.drawBitmap(bmp, matrix, bmpPaint);

        if (caption != null) {
            scrim.setShader(new android.graphics.LinearGradient(0, w * 0.62f, 0, w,
                    new int[]{0x00000000, 0xB3000000}, null, android.graphics.Shader.TileMode.CLAMP));
            canvas.drawRect(0, w * 0.62f, w, w, scrim);
            scrim.setShader(null);
            canvas.drawText(caption, Kit.dp(getContext(), 8), w - Kit.dp(getContext(), 8), text);
        }
        canvas.restore();
        canvas.drawRoundRect(rect.left + 0.5f, rect.top + 0.5f, rect.right - 0.5f, rect.bottom - 0.5f,
                rad, rad, border);
    }
}
