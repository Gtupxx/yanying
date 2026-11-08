package com.yanying.cloak.io;

import android.content.ContentValues;
import android.content.Context;
import android.database.Cursor;
import android.net.Uri;
import android.os.Build;
import android.os.Environment;
import android.provider.MediaStore;
import android.provider.OpenableColumns;

import java.io.ByteArrayOutputStream;
import java.io.FileNotFoundException;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;

public final class Streams {

    private Streams() {}

    public static final String DIR_NAME = "掩影";

    /**
     * 像浏览器那样保存：图片进相册、视频进相册、其它进下载目录。
     * 走系统媒体库插入，不需要任何权限（Android 10+）。
     *
     * @return 给用户看的落地位置描述
     */
    public static String saveToPublic(Context c, byte[] data, String name, String mime)
            throws Exception {
        java.io.ByteArrayInputStream in = new java.io.ByteArrayInputStream(data);
        try {
            return saveToPublic(c, in, name, mime);
        } finally {
            try {
                in.close();
            } catch (Exception ignored) {
            }
        }
    }

    /** 从缓存文件保存（大结果不再整块读进 Java 堆） */
    public static String saveToPublicFromFile(Context c, java.io.File f, String name, String mime)
            throws Exception {
        java.io.FileInputStream in = new java.io.FileInputStream(f);
        try {
            return saveToPublic(c, in, name, mime);
        } finally {
            try {
                in.close();
            } catch (Exception ignored) {
            }
        }
    }

    private static String saveToPublic(Context c, InputStream data, String name, String mime)
            throws Exception {
        if (Build.VERSION.SDK_INT < 29) throw new UnsupportedOperationException("需要 Android 10+");

        String safeMime = (mime == null || mime.isEmpty()) ? "application/octet-stream" : mime;
        Uri collection;
        String relative;
        String label;
        if (safeMime.startsWith("image/")) {
            collection = MediaStore.Images.Media.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY);
            relative = Environment.DIRECTORY_PICTURES + "/" + DIR_NAME;
            label = "相册";
        } else if (safeMime.startsWith("video/")) {
            collection = MediaStore.Video.Media.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY);
            relative = Environment.DIRECTORY_DCIM + "/" + DIR_NAME;
            label = "相册";
        } else {
            collection = MediaStore.Downloads.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY);
            relative = Environment.DIRECTORY_DOWNLOADS;
            label = "下载目录";
        }

        ContentValues v = new ContentValues();
        v.put(MediaStore.MediaColumns.DISPLAY_NAME, name);
        v.put(MediaStore.MediaColumns.MIME_TYPE, safeMime);
        v.put(MediaStore.MediaColumns.RELATIVE_PATH, relative);
        v.put(MediaStore.MediaColumns.IS_PENDING, 1);

        Uri uri = c.getContentResolver().insert(collection, v);
        if (uri == null) throw new IOException("无法在" + label + "创建文件");

        OutputStream os = null;
        try {
            os = c.getContentResolver().openOutputStream(uri);
            if (os == null) throw new IOException("无法写入" + label);
            byte[] buf = new byte[1 << 16];
            int n;
            while ((n = data.read(buf)) > 0) os.write(buf, 0, n);
            os.flush();
        } catch (Throwable t) {
            try {
                c.getContentResolver().delete(uri, null, null);
            } catch (Exception ignored) {
            }
            throw t;
        } finally {
            if (os != null) try {
                os.close();
            } catch (Exception ignored) {
            }
        }

        ContentValues done = new ContentValues();
        done.put(MediaStore.MediaColumns.IS_PENDING, 0);
        c.getContentResolver().update(uri, done, null, null);
        return label;
    }

    /** 把文件流式读进直接内存缓冲（不经过 Java byte[]） */
    public static long copyInto(Context c, Uri uri, java.nio.ByteBuffer dst, int offset)
            throws Exception {
        InputStream in = c.getContentResolver().openInputStream(uri);
        if (in == null) throw new FileNotFoundException("无法打开文件");
        try {
            byte[] buf = new byte[1 << 16];
            long total = 0;
            int zeroRun = 0;
            while (true) {
                int n = in.read(buf);
                if (n < 0) break;
                if (n == 0) {
                    if (++zeroRun > 8) break;
                    continue;
                }
                zeroRun = 0;
                long at = offset + total;
                if (at + n > dst.capacity()) throw new IOException("文件比预期大");
                for (int i = 0; i < n; i++) dst.put((int) at + i, buf[i]);
                total += n;
            }
            return total;
        } finally {
            try {
                in.close();
            } catch (Exception ignored) {
            }
        }
    }
    /** provider 声明的文件长度，拿不到返回 -1 */
    public static long declaredSize(Context c, Uri uri) {
        android.content.res.AssetFileDescriptor afd = null;
        try {
            afd = c.getContentResolver().openAssetFileDescriptor(uri, "r");
            return afd == null ? -1 : afd.getLength();
        } catch (Throwable t) {
            return -1;
        } finally {
            if (afd != null) try { afd.close(); } catch (Exception ignored) {}
        }
    }

    public static byte[] readAll(Context c, Uri uri) throws Exception {
        // 长度已知就一次分配到位：大文件下 ByteArrayOutputStream 反复翻倍 + toByteArray
        // 再复制一遍，会白白多占一倍内存
        long declared = declaredSize(c, uri);
        InputStream in = c.getContentResolver().openInputStream(uri);
        if (in == null) throw new FileNotFoundException("无法打开文件");
        try {
            if (declared > 0 && declared <= (512L << 20)) {
                byte[] buf = new byte[(int) declared];
                int off = 0;
                while (off < buf.length) {
                    int n = in.read(buf, off, buf.length - off);
                    if (n < 0) break;
                    if (n == 0) continue;
                    off += n;
                }
                if (off == buf.length) return buf;
                if (off == 0) throw new FileNotFoundException("无法读取文件");
                return java.util.Arrays.copyOf(buf, off);
            }
            // 有的 provider（比如相册选择器的 FUSE 流）read() 会返回 0，
            // 简单写 while ((n = in.read(buf)) > 0) 会提前退出，拿到截断的数据。
            ByteArrayOutputStream out = new ByteArrayOutputStream(1 << 16);
            byte[] buf = new byte[1 << 16];
            int zeroRun = 0;
            while (true) {
                int n = in.read(buf);
                if (n < 0) break;
                if (n == 0) {
                    if (++zeroRun > 8) break;   // 连续多次读到 0，认为读完了
                    continue;
                }
                zeroRun = 0;
                out.write(buf, 0, n);
            }
            return out.toByteArray();
        } finally {
            try { in.close(); } catch (Exception ignored) {}
        }
    }

    public static void writeAll(Context c, Uri uri, byte[] data) throws Exception {
        OutputStream out = c.getContentResolver().openOutputStream(uri, "w");
        if (out == null) throw new FileNotFoundException("无法写入");
        try {
            out.write(data);
            out.flush();
        } finally {
            try { out.close(); } catch (Exception ignored) {}
        }
    }

    public static String displayName(Context c, Uri uri) {
        Cursor cur = null;
        try {
            cur = c.getContentResolver().query(uri, null, null, null, null);
            if (cur != null && cur.moveToFirst()) {
                int i = cur.getColumnIndex(OpenableColumns.DISPLAY_NAME);
                if (i >= 0) {
                    String s = cur.getString(i);
                    if (s != null) return s;
                }
            }
        } catch (Exception ignored) {
        } finally {
            if (cur != null) try { cur.close(); } catch (Exception ignored) {}
        }
        String last = uri.getLastPathSegment();
        return last != null ? last : "file";
    }

    public static long size(Context c, Uri uri) {
        Cursor cur = null;
        try {
            cur = c.getContentResolver().query(uri, null, null, null, null);
            if (cur != null && cur.moveToFirst()) {
                int i = cur.getColumnIndex(OpenableColumns.SIZE);
                if (i >= 0 && !cur.isNull(i)) return cur.getLong(i);
            }
        } catch (Exception ignored) {
        } finally {
            if (cur != null) try { cur.close(); } catch (Exception ignored) {}
        }
        return -1;
    }

    public static String ext(String name) {
        if (name == null) return "bin";
        int dot = name.lastIndexOf('.');
        if (dot < 0 || dot == name.length() - 1) return "bin";
        String e = name.substring(dot + 1).toLowerCase();
        return e.length() > 12 ? "bin" : e;
    }

    public static String mimeOf(String ext) {
        if (ext == null) return "application/octet-stream";
        String e = ext.toLowerCase();
        if (e.equals("png")) return "image/png";
        if (e.equals("jpg") || e.equals("jpeg")) return "image/jpeg";
        if (e.equals("webp")) return "image/webp";
        if (e.equals("gif")) return "image/gif";
        if (e.equals("mp4")) return "video/mp4";
        if (e.equals("webm")) return "video/webm";
        if (e.equals("mov")) return "video/quicktime";
        if (e.equals("txt") || e.equals("md") || e.equals("csv")) return "text/plain";
        if (e.equals("pdf")) return "application/pdf";
        if (e.equals("zip")) return "application/zip";
        if (e.equals("mp3")) return "audio/mpeg";
        return "application/octet-stream";
    }
}
