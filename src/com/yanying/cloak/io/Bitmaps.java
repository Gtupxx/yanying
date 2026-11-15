package com.yanying.cloak.io;

import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.Canvas;
import android.graphics.LinearGradient;
import android.graphics.Paint;
import android.graphics.RadialGradient;
import android.graphics.Shader;
import android.net.Uri;

import com.yanying.cloak.R;

import java.io.ByteArrayOutputStream;
import java.io.InputStream;

public final class Bitmaps {

    private Bitmaps() {}

    /** 全分辨率解码（隐写必须逐像素精确，不能降采样） */
    public static Bitmap decodeFull(Context c, Uri uri) throws Exception {
        byte[] data = Streams.readAll(c, uri);
        if (data.length == 0) throw new Exception("无法打开图片");
        BitmapFactory.Options o = new BitmapFactory.Options();
        o.inPreferredConfig = Bitmap.Config.ARGB_8888;
        o.inScaled = false;
        Bitmap b = BitmapFactory.decodeByteArray(data, 0, data.length, o);
        if (b == null) throw new Exception("无法解码图片");
        return b;
    }

    /**
     * 限制像素数解码。
     * 注意：这里先把整个文件读成 byte[]，不要对同一个 Uri 打开两次流 ——
     * 相册选择器（Photo Picker）返回的 Uri 第二次 openInputStream 经常拿不到数据，
     * 表现为探测尺寸失败（outWidth = -1），预览区就空了。
     */
    public static Bitmap decodeCapped(Context c, Uri uri, long maxPixels) throws Exception {
        byte[] data = Streams.readAll(c, uri);
        if (data.length == 0) throw new Exception("无法打开图片");

        BitmapFactory.Options probe = new BitmapFactory.Options();
        probe.inJustDecodeBounds = true;
        BitmapFactory.decodeByteArray(data, 0, data.length, probe);
        if (probe.outWidth <= 0 || probe.outHeight <= 0) {
            android.util.Log.w("yanying", "probe failed bytes=" + data.length
                    + " mime=" + probe.outMimeType + " wh=" + probe.outWidth + "x" + probe.outHeight
                    + " head=" + head(data));
            throw new Exception("无法解码图片");
        }
        long px = (long) probe.outWidth * probe.outHeight;

        int sample = 1;
        while (px / ((long) sample * sample) > maxPixels) sample *= 2;

        BitmapFactory.Options o = new BitmapFactory.Options();
        o.inPreferredConfig = Bitmap.Config.ARGB_8888;
        o.inSampleSize = sample;
        o.inScaled = false;
        Bitmap b = BitmapFactory.decodeByteArray(data, 0, data.length, o);
        if (b == null) {
            android.util.Log.w("yanying", "decode null(bytes) bytes=" + data.length
                    + " mime=" + probe.outMimeType + " sample=" + sample);
            // 字节数组解码失败：退回流式解码再试
            b = decodeByStream(c, uri, sample);
            if (b == null && sample != 1) b = decodeByStream(c, uri, 1);
        }
        if (b == null) throw new Exception("无法解码图片");

        long cur = (long) b.getWidth() * b.getHeight();
        if (cur > maxPixels) {
            double s = Math.sqrt(maxPixels / (double) cur);
            int w = Math.max(1, (int) Math.floor(b.getWidth() * s));
            int h = Math.max(1, (int) Math.floor(b.getHeight() * s));
            Bitmap small = Bitmap.createScaledBitmap(b, w, h, true);
            if (small != b) b.recycle();
            b = small;
        }
        return b;
    }

    /** 直接从流解码（不经过 byte[]），给截断/特殊格式兜底 */
    private static Bitmap decodeByStream(Context c, Uri uri, int sample) {
        java.io.InputStream in = null;
        try {
            in = c.getContentResolver().openInputStream(uri);
            if (in == null) return null;
            BitmapFactory.Options o = new BitmapFactory.Options();
            o.inPreferredConfig = Bitmap.Config.ARGB_8888;
            o.inSampleSize = sample;
            o.inScaled = false;
            Bitmap b = BitmapFactory.decodeStream(in, null, o);
            android.util.Log.d("yanying", "decodeByStream sample=" + sample + " -> "
                    + (b == null ? "null" : b.getWidth() + "x" + b.getHeight()));
            return b;
        } catch (Throwable t) {
            android.util.Log.w("yanying", "decodeByStream err " + t);
            return null;
        } finally {
            if (in != null) try { in.close(); } catch (Exception ignored) {}
        }
    }

    public static byte[] encode(Bitmap b, Bitmap.CompressFormat fmt, int quality) {
        ByteArrayOutputStream out = new ByteArrayOutputStream(
                Math.max(64 * 1024, b.getByteCount() / 6));
        b.compress(fmt, quality, out);
        return out.toByteArray();
    }

    /** 内置默认封面（打包在 APK 里） */
    public static Bitmap defaultCover(Context c) {
        BitmapFactory.Options o = new BitmapFactory.Options();
        o.inPreferredConfig = Bitmap.Config.ARGB_8888;
        o.inScaled = false;
        return BitmapFactory.decodeResource(c.getResources(), R.drawable.default_cover, o);
    }

    /** 只读尺寸，不分配像素 */
    public static int[] defaultCoverSize(Context c) {
        BitmapFactory.Options o = new BitmapFactory.Options();
        o.inJustDecodeBounds = true;
        BitmapFactory.decodeResource(c.getResources(), R.drawable.default_cover, o);
        return new int[]{o.outWidth, o.outHeight};
    }

    public static Bitmap decodeBytes(byte[] data, long maxPixels) {
        BitmapFactory.Options probe = new BitmapFactory.Options();
        probe.inJustDecodeBounds = true;
        BitmapFactory.decodeByteArray(data, 0, data.length, probe);
        long px = (long) probe.outWidth * probe.outHeight;
        int sample = 1;
        while (px / ((long) sample * sample) > maxPixels) sample *= 2;
        BitmapFactory.Options o = new BitmapFactory.Options();
        o.inPreferredConfig = Bitmap.Config.ARGB_8888;
        o.inSampleSize = sample;
        o.inScaled = false;
        return BitmapFactory.decodeByteArray(data, 0, data.length, o);
    }

    private static String head(byte[] d) {
        return headN(d, 12);
    }

    private static String headN(byte[] d, int n) {
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < Math.min(n, d.length); i++) {
            sb.append(String.format("%02x", d[i] & 0xFF));
        }
        return sb.toString();
    }

    /** 生成缩略图（保持比例） */
    public static Bitmap thumb(Bitmap src, int maxSide) {
        int w = src.getWidth(), h = src.getHeight();
        int side = Math.max(w, h);
        if (side <= maxSide) return src.copy(Bitmap.Config.ARGB_8888, false);
        float f = maxSide / (float) side;
        return Bitmap.createScaledBitmap(src, Math.max(1, (int) (w * f)),
                Math.max(1, (int) (h * f)), true);
    }

    /** 取视频首帧 */
    public static Bitmap videoFrame(java.io.File f, int maxSide) {
        android.media.MediaMetadataRetriever r = new android.media.MediaMetadataRetriever();
        try {
            r.setDataSource(f.getAbsolutePath());
            Bitmap b = r.getFrameAtTime(0, android.media.MediaMetadataRetriever.OPTION_CLOSEST_SYNC);
            if (b == null) return null;
            return thumb(b, maxSide);
        } catch (Throwable t) {
            return null;
        } finally {
            try { r.release(); } catch (Throwable ignored) {}
        }
    }

    /** 视频时长（毫秒），失败返回 -1 */
    public static long videoDuration(java.io.File f) {
        android.media.MediaMetadataRetriever r = new android.media.MediaMetadataRetriever();
        try {
            r.setDataSource(f.getAbsolutePath());
            String d = r.extractMetadata(android.media.MediaMetadataRetriever.METADATA_KEY_DURATION);
            return d == null ? -1 : Long.parseLong(d);
        } catch (Throwable t) {
            return -1;
        } finally {
            try { r.release(); } catch (Throwable ignored) {}
        }
    }

    /** 自动封面：深色渐变 + 两团光晕 + 细网格，风格与 App 一致 */
    public static Bitmap autoCover(int size) {
        Bitmap b = Bitmap.createBitmap(size, size, Bitmap.Config.ARGB_8888);
        Canvas c = new Canvas(b);
        Paint p = new Paint(Paint.ANTI_ALIAS_FLAG);

        p.setShader(new LinearGradient(0, 0, size, size,
                new int[]{0xFF0B1220, 0xFF122A33, 0xFF101A2E}, null, Shader.TileMode.CLAMP));
        c.drawRect(0, 0, size, size, p);
        p.setShader(null);

        p.setShader(new RadialGradient(size * 0.22f, size * 0.18f, size * 0.75f,
                new int[]{0x5535E0B0, 0x0035E0B0}, null, Shader.TileMode.CLAMP));
        c.drawRect(0, 0, size, size, p);
        p.setShader(new RadialGradient(size * 0.86f, size * 0.82f, size * 0.7f,
                new int[]{0x556C8BFF, 0x006C8BFF}, null, Shader.TileMode.CLAMP));
        c.drawRect(0, 0, size, size, p);
        p.setShader(null);

        // 细网格
        p.setColor(0x0DFFFFFF);
        p.setStrokeWidth(Math.max(1f, size / 400f));
        int step = Math.max(8, size / 12);
        for (int x = step; x < size; x += step) c.drawLine(x, 0, x, size, p);
        for (int y = step; y < size; y += step) c.drawLine(0, y, size, y, p);

        // 中心标记：一个被打散的方块，暗示"内容是乱的"
        float s = size * 0.055f;
        p.setColor(0x66EAF0FA);
        float baseX = size / 2f - s * 2.2f, baseY = size / 2f - s * 2.2f;
        int[][] cells = {{0, 0}, {2, 0}, {1, 1}, {3, 2}, {0, 3}, {2, 3}};
        for (int[] cell : cells) {
            c.drawRoundRect(baseX + cell[0] * s * 1.5f, baseY + cell[1] * s * 1.5f,
                    baseX + cell[0] * s * 1.5f + s, baseY + cell[1] * s * 1.5f + s, s * 0.25f, s * 0.25f, p);
        }
        return b;
    }

    public static String humanSize(long bytes) {
        if (bytes < 1024) return bytes + " B";
        if (bytes < 1024 * 1024) return String.format(java.util.Locale.US, "%.1f KB", bytes / 1024.0);
        return String.format(java.util.Locale.US, "%.2f MB", bytes / 1048576.0);
    }

    /**
     * 从 PNG 流里直接抽缩略图：逐行解码、隔行采样，内存只有一个缩略图那么大。
     * decodeCapped 会把整个文件读进 byte[]，几百 MB 的图直接 OOM，所以预览走这条路。
     */
    public static Bitmap thumbFromPng(Context c, Uri uri, int maxSide) throws Exception {
        java.io.InputStream in = c.getContentResolver().openInputStream(uri);
        if (in == null) throw new java.io.FileNotFoundException("无法打开图片");
        PngReader.Info info;
        try {
            info = PngReader.readInfo(in);
        } finally {
            try { in.close(); } catch (Exception ignored) { }
        }
        if (info == null || !info.supported) return decodeCapped(c, uri, 1_200_000L);

        final int step = Math.max(1, Math.max(info.width, info.height) / Math.max(1, maxSide));
        final int tw = Math.max(1, info.width / step);
        final int th = Math.max(1, info.height / step);
        final int[] px = new int[tw * th];
        final int w = info.width, ch = info.channels;

        java.io.InputStream in2 = c.getContentResolver().openInputStream(uri);
        try {
            PngReader.decode(in2, info, (y, row, off, c2) -> {
                if (y % step != 0) return true;
                int ty = y / step;
                if (ty >= th) return false;
                for (int x = 0; x < tw; x++) {
                    int p = off + (x * step) * ch;
                    int a = ch == 4 ? (row[p + 3] & 0xFF) : 0xFF;
                    px[ty * tw + x] = (a << 24)
                            | ((row[p] & 0xFF) << 16)
                            | ((row[p + 1] & 0xFF) << 8)
                            | (row[p + 2] & 0xFF);
                }
                return true;
            });
        } finally {
            try { in2.close(); } catch (Exception ignored) { }
        }
        Bitmap b = Bitmap.createBitmap(tw, th, Bitmap.Config.ARGB_8888);
        b.setPixels(px, 0, tw, 0, 0, tw, th);
        return b;
    }

    /** 只读文件头拿原始尺寸（不解码像素），用于预览徽标显示真实分辨率 */
    public static int[] pngSize(Context c, Uri uri) {
        java.io.InputStream in = null;
        try {
            in = c.getContentResolver().openInputStream(uri);
            if (in == null) return null;
            PngReader.Info i = PngReader.readInfo(in);
            return (i == null || !i.supported) ? null : new int[]{i.width, i.height};
        } catch (Throwable t) {
            return null;
        } finally {
            try {
                if (in != null) in.close();
            } catch (Exception ignored) {
            }
        }
    }
}