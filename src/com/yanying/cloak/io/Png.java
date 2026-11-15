package com.yanying.cloak.io;

import android.graphics.Bitmap;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.OutputStream;
import java.io.RandomAccessFile;
import java.nio.ByteBuffer;
import java.util.zip.CRC32;
import java.util.zip.Deflater;

/**
 * 自己写的 PNG 编码器。
 *
 * 不用 Bitmap.compress 的原因：那需要先把整张画布变成 Bitmap（4 字节/像素），
 * 大画布下几百 MB；而且压缩结果是一个 byte[]，噪声图能到两三百 MB，还要再复制一份。
 *
 * encodeToFile 采用「先占位写 IDAT 长度、边压缩边落盘、最后回填长度」的方式，
 * 整条链路只有一行像素 + 64 KB 压缩缓冲的内存。
 */
public final class Png {

    private static final byte[] SIG = {(byte) 0x89, 'P', 'N', 'G', 0x0D, 0x0A, 0x1A, 0x0A};

    private Png() {
    }

    /** 写到文件：全程流式，内存占用与图片大小无关 */
    public static void encodeToFile(ByteBuffer px, int w, int h,
                                    int rOff, int gOff, int bOff, int alphaOff,
                                    java.io.File out) throws IOException {
        RandomAccessFile raf = new RandomAccessFile(out, "rw");
        try {
            raf.setLength(0);
            raf.write(SIG);

            byte[] ihdr = new byte[13];
            putInt(ihdr, 0, w);
            putInt(ihdr, 4, h);
            ihdr[8] = 8;
            ihdr[9] = 6;
            ihdr[10] = 0;
            ihdr[11] = 0;
            ihdr[12] = 0;
            writeChunk(raf, "IHDR", ihdr, 0, ihdr.length);

            // IDAT：先占 4 字节长度，最后回填
            long lenPos = raf.getFilePointer();
            raf.write(new byte[4]);
            byte[] type = {'I', 'D', 'A', 'T'};
            raf.write(type);

            CRC32 crc = new CRC32();
            crc.update(type);
            long dataStart = raf.getFilePointer();

            Deflater def = new Deflater(Deflater.DEFAULT_COMPRESSION);
            byte[] row = new byte[1 + w * 4];
            byte[] buf = new byte[1 << 16];
            try {
                for (int y = 0; y < h; y++) {
                    row[0] = 0;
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
                        if (n > 0) {
                            raf.write(buf, 0, n);
                            crc.update(buf, 0, n);
                        }
                    }
                }
                def.finish();
                while (!def.finished()) {
                    int n = def.deflate(buf);
                    if (n > 0) {
                        raf.write(buf, 0, n);
                        crc.update(buf, 0, n);
                    }
                }
            } finally {
                def.end();
            }

            long dataLen = raf.getFilePointer() - dataStart;
            byte[] tail = new byte[4];
            putInt(tail, 0, (int) crc.getValue());
            raf.write(tail);

            long end = raf.getFilePointer();
            raf.seek(lenPos);
            byte[] lenBytes = new byte[4];
            putInt(lenBytes, 0, (int) dataLen);
            raf.write(lenBytes);
            raf.seek(end);

            writeChunk(raf, "IEND", new byte[0], 0, 0);
        } finally {
            try {
                raf.close();
            } catch (Exception ignored) {
            }
        }
    }

    /** 行数据来源：把第 y 行的 RGBA 填进 buf（长度 w*4） */
    public interface RowSource {
        void row(int y, byte[] rgba) throws IOException;
    }

    /**
     * 从「行来源」流式写 PNG：调用方逐行生成像素，这里只做滤波和压缩，全程不持有整张图。
     */
    public static void encodeRows(int w, int h, RowSource src, java.io.File out) throws IOException {
        RandomAccessFile raf = new RandomAccessFile(out, "rw");
        try {
            raf.setLength(0);
            raf.write(SIG);

            byte[] ihdr = new byte[13];
            putInt(ihdr, 0, w);
            putInt(ihdr, 4, h);
            ihdr[8] = 8;
            ihdr[9] = 6;
            writeChunk(raf, "IHDR", ihdr, 0, ihdr.length);

            long lenPos = raf.getFilePointer();
            raf.write(new byte[4]);
            byte[] type = {'I', 'D', 'A', 'T'};
            raf.write(type);
            CRC32 crc = new CRC32();
            crc.update(type);
            long dataStart = raf.getFilePointer();

            Deflater def = new Deflater(Deflater.DEFAULT_COMPRESSION);
            byte[] rgba = new byte[w * 4];
            byte[] row = new byte[1 + w * 4];
            byte[] buf = new byte[1 << 16];
            try {
                for (int y = 0; y < h; y++) {
                    src.row(y, rgba);
                    row[0] = 0;
                    System.arraycopy(rgba, 0, row, 1, rgba.length);
                    def.setInput(row, 0, row.length);
                    while (!def.needsInput()) {
                        int n = def.deflate(buf);
                        if (n > 0) {
                            raf.write(buf, 0, n);
                            crc.update(buf, 0, n);
                        }
                    }
                }
                def.finish();
                while (!def.finished()) {
                    int n = def.deflate(buf);
                    if (n > 0) {
                        raf.write(buf, 0, n);
                        crc.update(buf, 0, n);
                    }
                }
            } finally {
                def.end();
            }

            long dataLen = raf.getFilePointer() - dataStart;
            byte[] tail = new byte[4];
            putInt(tail, 0, (int) crc.getValue());
            raf.write(tail);
            long end = raf.getFilePointer();
            raf.seek(lenPos);
            byte[] lenBytes = new byte[4];
            putInt(lenBytes, 0, (int) dataLen);
            raf.write(lenBytes);
            raf.seek(end);
            writeChunk(raf, "IEND", new byte[0], 0, 0);
        } finally {
            try { raf.close(); } catch (Exception ignored) {}
        }
    }
    /** 小图用：编码到内存流（测试用） */
    public static void encode(ByteBuffer px, int w, int h,
                              int rOff, int gOff, int bOff, int alphaOff,
                              OutputStream os) throws IOException {
        os.write(SIG);
        byte[] ihdr = new byte[13];
        putInt(ihdr, 0, w);
        putInt(ihdr, 4, h);
        ihdr[8] = 8;
        ihdr[9] = 6;
        ihdr[10] = 0;
        ihdr[11] = 0;
        ihdr[12] = 0;
        writeChunk(os, "IHDR", ihdr, 0, ihdr.length);

        ByteArrayOutputStream z = new ByteArrayOutputStream(Math.max(1 << 16, w * 4));
        Deflater def = new Deflater(Deflater.DEFAULT_COMPRESSION);
        byte[] row = new byte[1 + w * 4];
        byte[] buf = new byte[1 << 16];
        try {
            for (int y = 0; y < h; y++) {
                row[0] = 0;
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

    private static void writeChunk(RandomAccessFile raf, String type, byte[] data, int off, int len)
            throws IOException {
        byte[] head = new byte[8];
        putInt(head, 0, len);
        head[4] = (byte) type.charAt(0);
        head[5] = (byte) type.charAt(1);
        head[6] = (byte) type.charAt(2);
        head[7] = (byte) type.charAt(3);
        raf.write(head);
        if (len > 0) raf.write(data, off, len);

        CRC32 crc = new CRC32();
        crc.update(head, 4, 4);
        if (len > 0) crc.update(data, off, len);
        byte[] tail = new byte[4];
        putInt(tail, 0, (int) crc.getValue());
        raf.write(tail);
    }

    private static void putInt(byte[] b, int off, int v) {
        b[off] = (byte) (v >>> 24);
        b[off + 1] = (byte) (v >>> 16);
        b[off + 2] = (byte) (v >>> 8);
        b[off + 3] = (byte) v;
    }
}
