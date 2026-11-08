package com.yanying.cloak.io;

import android.graphics.Bitmap;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.OutputStream;
import java.nio.ByteBuffer;
import java.util.zip.CRC32;
import java.util.zip.Deflater;

/**
 * 自己写的流式 PNG 编码器。
 *
 * 为什么不直接用 Bitmap.compress：那需要先把整张画布变成一张 Bitmap（4 字节/像素，
 * 大画布下几百 MB 原生内存），再整块压缩成 byte[]。这里直接从像素缓冲边压缩边写，
 * 只需要「一行 + 压缩缓冲」的内存。
 *
 * 数据来源是 Bitmap.copyPixelsToBuffer 得到的原生字节序（R,G,B,A 的先后由 rOff/gOff/bOff 指定）。
 */
public final class Png {

    private static final byte[] SIG = {(byte) 0x89, 'P', 'N', 'G', 0x0D, 0x0A, 0x1A, 0x0A};

    private Png() {
    }

    /**
     * 把像素缓冲写成 PNG（RGBA8888，无隔行）。
     *
     * @param px      像素缓冲，每像素 4 字节
     * @param alphaOff alpha 字节偏移，传 -1 表示强制 255
     */
    public static void encode(ByteBuffer px, int w, int h,
                              int rOff, int gOff, int bOff, int alphaOff,
                              OutputStream os) throws IOException {
        os.write(SIG);

        byte[] ihdr = new byte[13];
        putInt(ihdr, 0, w);
        putInt(ihdr, 4, h);
        ihdr[8] = 8;      // bit depth
        ihdr[9] = 6;      // color type: RGBA
        ihdr[10] = 0;     // deflate
        ihdr[11] = 0;     // filter method 0
        ihdr[12] = 0;     // no interlace
        writeChunk(os, "IHDR", ihdr, 0, ihdr.length);

        // IDAT 长度未知，先压缩到临时缓冲再写块（压缩后通常比原图小很多）
        ByteArrayOutputStream z = new ByteArrayOutputStream(Math.max(1 << 16, w * 3));
        Deflater def = new Deflater(Deflater.DEFAULT_COMPRESSION);
        byte[] row = new byte[1 + w * 4];
        byte[] buf = new byte[1 << 16];
        try {
            for (int y = 0; y < h; y++) {
                row[0] = 0;                       // filter: None
                int base = y * w * 4;
                int o = 1;
                for (int x = 0; x < w; x++) {
                    int p = base + x * 4;
                    row[o++] = px.get(p + rOff);
                    row[o++] = px.get(p + gOff);
                    row[o++] = px.get(p + bOff);
                    row[o++] = alphaOff >= 0 ? px.get(p + alphaOff) : (byte) 0xFF;
                }
                def.setInput(row, 0, row.length);
                while (!def.needsInput()) {
                    int n = def.deflate(buf);
                    if (n > 0) z.write(buf, 0, n);
                }
            }
            def.finish();
            while (!def.finished()) {
                int n = def.deflate(buf);
                if (n > 0) z.write(buf, 0, n);
            }
        } finally {
            def.end();
        }
        writeChunk(os, "IDAT", z.toByteArray(), 0, z.size());
        writeChunk(os, "IEND", new byte[0], 0, 0);
        os.flush();
    }

    /** 直接从像素缓冲抽一张缩略图（不经过大 Bitmap） */
    public static Bitmap thumb(ByteBuffer px, int w, int h,
                               int rOff, int gOff, int bOff, int alphaOff, int max) {
        int step = Math.max(1, Math.max(w, h) / Math.max(1, max));
        int tw = Math.max(1, w / step), th = Math.max(1, h / step);
        int[] out = new int[tw * th];
        for (int y = 0; y < th; y++) {
            int sy = y * step;
            int base = sy * w * 4;
            for (int x = 0; x < tw; x++) {
                int p = base + (x * step) * 4;
                int a = alphaOff >= 0 ? (px.get(p + alphaOff) & 0xFF) : 0xFF;
                int r = px.get(p + rOff) & 0xFF;
                int g = px.get(p + gOff) & 0xFF;
                int b = px.get(p + bOff) & 0xFF;
                out[y * tw + x] = (a << 24) | (r << 16) | (g << 8) | b;
            }
        }
        Bitmap bmp = Bitmap.createBitmap(tw, th, Bitmap.Config.ARGB_8888);
        bmp.setPixels(out, 0, tw, 0, 0, tw, th);
        return bmp;
    }

    // ---------------------------------------------------------------- 块写入

    private static void writeChunk(OutputStream os, String type, byte[] data, int off, int len)
            throws IOException {
        byte[] head = new byte[8];
        putInt(head, 0, len);
        head[4] = (byte) type.charAt(0);
        head[5] = (byte) type.charAt(1);
        head[6] = (byte) type.charAt(2);
        head[7] = (byte) type.charAt(3);
        os.write(head);
        if (len > 0) os.write(data, off, len);

        CRC32 crc = new CRC32();
        crc.update(head, 4, 4);
        if (len > 0) crc.update(data, off, len);
        byte[] tail = new byte[4];
        putInt(tail, 0, (int) crc.getValue());
        os.write(tail);
    }

    private static void putInt(byte[] b, int off, int v) {
        b[off] = (byte) (v >>> 24);
        b[off + 1] = (byte) (v >>> 16);
        b[off + 2] = (byte) (v >>> 8);
        b[off + 3] = (byte) v;
    }
}
