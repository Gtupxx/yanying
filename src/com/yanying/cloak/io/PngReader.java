package com.yanying.cloak.io;

import java.io.EOFException;
import java.io.IOException;
import java.io.InputStream;
import java.util.zip.Inflater;

/**
 * 流式 PNG 解码器：边解压边回调每一行，不产生 Bitmap。
 *
 * 只支持 8 位深、非隔行、RGB(2) / RGBA(6) —— 这正是 canvas.toBlob 和本 App 产出的格式。
 * 其它格式返回 supported=false，调用方回退到 BitmapFactory。
 *
 * 之所以自己写：BitmapFactory 只能给整张 Bitmap（4 字节/像素），
 * 9000² 的图就是 300 MB+；而隐写读取本身就是逐行顺序的，根本不需要整张图。
 */
public final class PngReader {

    public interface RowSink {
        /**
         * @param y     行号
         * @param row   行数据（不含 filter 字节）
         * @param off   起始偏移
         * @param ch    通道数（3 或 4）
         * @return false 表示提前结束解码
         */
        boolean row(int y, byte[] row, int off, int ch) throws IOException;
    }

    public static final class Info {
        public int width, height, bitDepth, colorType, interlace;
        public boolean supported;
        public int channels;

        public String why() {
            if (bitDepth != 8) return "位深 " + bitDepth + " 不支持";
            if (colorType != 2 && colorType != 6) return "颜色类型 " + colorType + " 不支持";
            if (interlace != 0) return "隔行扫描不支持";
            return "";
        }
    }

    private static final byte[] SIG = {(byte) 0x89, 'P', 'N', 'G', 0x0D, 0x0A, 0x1A, 0x0A};

    private PngReader() {
    }

    /** 读文件头，拿到尺寸与格式（不解压像素） */
    public static Info readInfo(InputStream in) throws IOException {
        Info info = new Info();
        byte[] sig = new byte[8];
        readFully(in, sig, 0, 8);
        for (int i = 0; i < 8; i++) {
            if (sig[i] != SIG[i]) throw new IOException("不是 PNG 文件");
        }
        byte[] head = new byte[8];
        readFully(in, head, 0, 8);
        int len = be32(head, 0);
        if (len < 13) throw new IOException("IHDR 损坏");
        byte[] ihdr = new byte[13];
        readFully(in, ihdr, 0, 13);
        info.width = be32(ihdr, 0);
        info.height = be32(ihdr, 4);
        info.bitDepth = ihdr[8] & 0xFF;
        info.colorType = ihdr[9] & 0xFF;
        info.interlace = ihdr[12] & 0xFF;
        info.channels = info.colorType == 6 ? 4 : info.colorType == 2 ? 3 : 0;
        info.supported = info.width > 0 && info.height > 0
                && info.bitDepth == 8 && info.channels > 0 && info.interlace == 0;
        return info;
    }

    /**
     * 解码像素。info 必须是同一个流 readInfo 的结果，调用方需重新打开流并跳过文件头。
     */
    public static void decode(InputStream in, Info info, RowSink sink) throws IOException {
        final int w = info.width, h = info.height, ch = info.channels;
        final int stride = w * ch;

        byte[] prev = new byte[stride];
        byte[] cur = new byte[1 + stride];
        int filled = 0;                  // cur 里已有多少字节
        int y = 0;

        Inflater inf = new Inflater();
        byte[] inBuf = new byte[1 << 16];
        byte[] head = new byte[8];
        try {
            // 跳过签名 + IHDR
            readFully(in, new byte[8], 0, 8);
            readFully(in, head, 0, 8);
            int ihdrLen = be32(head, 0);
            skipFully(in, ihdrLen + 4L);

            while (y < h) {
                int len = -1;
                try {
                    readFully(in, head, 0, 8);
                    len = be32(head, 0);
                } catch (EOFException eof) {
                    break;               // 没有 IEND 也算结束
                }
                byte[] type = {head[4], head[5], head[6], head[7]};
                String t = new String(type, "US-ASCII");
                if ("IEND".equals(t)) break;
                if (!"IDAT".equals(t)) {
                    skipFully(in, len + 4L);
                    continue;
                }
                // 把这段 IDAT 喂进 inflater
                long left = len;
                while (left > 0) {
                    if (inf.needsInput()) {
                        int want = (int) Math.min(inBuf.length, left);
                        readFully(in, inBuf, 0, want);
                        inf.setInput(inBuf, 0, want);
                        left -= want;
                    }
                    while (y < h) {
                        int n;
                        try {
                            n = inf.inflate(cur, filled, cur.length - filled);
                        } catch (java.util.zip.DataFormatException e) {
                            throw new IOException("PNG 数据损坏: " + e);
                        }
                        if (n <= 0) break;
                        filled += n;
                        if (filled == cur.length) {
                            unfilter(cur, prev, ch);
                            if (!sink.row(y, cur, 1, ch)) return;
                            System.arraycopy(cur, 1, prev, 0, stride);
                            filled = 0;
                            y++;
                        }
                    }
                    if (inf.finished()) break;
                }
                skipFully(in, 4L);       // CRC
            }
        } finally {
            inf.end();
        }
    }

    // ---------------------------------------------------------------- 滤波还原

    private static void unfilter(byte[] cur, byte[] prev, int bpp) {
        final int f = cur[0] & 0xFF;
        final int n = cur.length - 1;
        if (f == 0) return;
        for (int i = 0; i < n; i++) {
            int a = i >= bpp ? cur[1 + i - bpp] & 0xFF : 0;
            int b = prev[i] & 0xFF;
            int c = i >= bpp ? prev[i - bpp] & 0xFF : 0;
            int x = cur[1 + i] & 0xFF;
            switch (f) {
                case 1:
                    x += a;
                    break;
                case 2:
                    x += b;
                    break;
                case 3:
                    x += (a + b) >>> 1;
                    break;
                case 4:
                    x += paeth(a, b, c);
                    break;
                default:
                    throw new IllegalStateException("未知滤波类型 " + f);
            }
            cur[1 + i] = (byte) x;
        }
    }

    private static int paeth(int a, int b, int c) {
        int p = a + b - c;
        int pa = Math.abs(p - a), pb = Math.abs(p - b), pc = Math.abs(p - c);
        if (pa <= pb && pa <= pc) return a;
        return pb <= pc ? b : c;
    }

    // ---------------------------------------------------------------- 工具

    private static int be32(byte[] b, int o) {
        return ((b[o] & 0xFF) << 24) | ((b[o + 1] & 0xFF) << 16)
                | ((b[o + 2] & 0xFF) << 8) | (b[o + 3] & 0xFF);
    }

    private static void readFully(InputStream in, byte[] b, int off, int len) throws IOException {
        int done = 0;
        while (done < len) {
            int n = in.read(b, off + done, len - done);
            if (n < 0) throw new EOFException();
            done += n;
        }
    }

    private static void skipFully(InputStream in, long n) throws IOException {
        while (n > 0) {
            long k = in.skip(n);
            if (k <= 0) {
                if (in.read() < 0) return;
                k = 1;
            }
            n -= k;
        }
    }
}
