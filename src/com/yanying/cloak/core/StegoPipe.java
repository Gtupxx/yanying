package com.yanying.cloak.core;

import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.security.MessageDigest;
import java.util.Arrays;

/**
 * 流式隐写引擎：像素按行喂进来，容器字节按顺序流出去（或反过来）。
 *
 * 关键性质：隐写读取本身就是严格光栅顺序（逐行、逐像素、跳过左上保留区），
 * 所以「容器字节流 ⇄ 像素低位」可以完全流式转换，不需要整块像素缓冲。
 *
 * 头部一旦解析出来就立刻校验（含密码 verifier），密码错了不用解完整张图。
 */
public final class StegoPipe {

    /** 头部最多这么多字节（flag 1 + verifier 32 + salt 16 + extLen 1 + ext 255 + len 4） */
    public static final int MAX_HDR = 320;

    private static final java.security.SecureRandom RNG = new java.security.SecureRandom();

    private StegoPipe() {
    }

    // ---------------------------------------------------------------- 头部

    public static final class Header {
        public final boolean enc;
        public final byte[] verifier;   // enc 时非 null
        public final byte[] salt;
        public final String ext;
        public final int payloadLen;
        public final int headerSize;    // 不含前 4 字节长度前缀

        Header(boolean enc, byte[] verifier, byte[] salt, String ext, int payloadLen) {
            this.enc = enc;
            this.verifier = verifier;
            this.salt = salt;
            this.ext = ext;
            this.payloadLen = payloadLen;
            this.headerSize = 1 + (enc ? 48 : 0) + 1 + utf8(ext).length + 4;
        }

        public int containerLen() {
            return 4 + headerSize + payloadLen;
        }
    }

    /** 生成头部字节（不含长度前缀），salt 随机 */
    public static byte[] buildHeader(String ext, int payloadLen, String password,
                                     byte[][] outSalt) throws Exception {
        byte[] extB = utf8(ext);
        if (extB.length > 255) throw new Stego.StegoException("扩展名过长");
        boolean enc = password != null && !password.isEmpty();

        byte[] salt = null, verifier = null;
        if (enc) {
            salt = new byte[16];
            RNG.nextBytes(salt);
            verifier = Stego.sha256(utf8(password + Stego.hex(salt)));
        }
        int size = 1 + (enc ? 48 : 0) + 1 + extB.length + 4;
        byte[] h = new byte[size];
        int p = 0;
        h[p++] = (byte) (enc ? 1 : 0);
        if (enc) {
            System.arraycopy(verifier, 0, h, p, 32);
            p += 32;
            System.arraycopy(salt, 0, h, p, 16);
            p += 16;
        }
        h[p++] = (byte) extB.length;
        System.arraycopy(extB, 0, h, p, extB.length);
        p += extB.length;
        h[p++] = (byte) (payloadLen >>> 24);
        h[p++] = (byte) (payloadLen >>> 16);
        h[p++] = (byte) (payloadLen >>> 8);
        h[p] = (byte) payloadLen;

        if (outSalt != null && outSalt.length > 0) outSalt[0] = salt;
        return h;
    }

    // ---------------------------------------------------------------- CTR 密钥流

    /** SHA-256 当 CTR 用：第 i 字节只依赖第 i/32 块，天然可流式 */
    static final class Ctr {
        private final MessageDigest md;
        private final byte[] prefix;
        private final byte[] block = new byte[32];
        private long counter;
        private int pos = 32;

        Ctr(String password, byte[] salt) throws Exception {
            this.md = MessageDigest.getInstance("SHA-256");
            this.prefix = utf8(password + Stego.hex(salt));
            this.counter = 0;
            this.pos = 32;
        }

        byte next() {
            if (pos == 32) {
                md.reset();
                md.update(prefix);
                md.update(Long.toString(counter++).getBytes(java.nio.charset.StandardCharsets.US_ASCII));
                try {
                    md.digest(block, 0, 32);
                } catch (java.security.DigestException e) {
                    throw new IllegalStateException(e);
                }
                pos = 0;
            }
            return block[pos++];
        }
    }

    // ---------------------------------------------------------------- 取出

    /**
     * 逐行喂像素，内部把低位攒成容器字节流：
     * 前 4 字节是总长度，然后解析头部并校验，之后把明文写到 out。
     */
    public static final class Reader {
        private final int w, h, bits, rOff, gOff, bOff, resW, resH;
        private final String password;
        private final OutputStream out;

        private long acc = 0;
        private int cnt = 0;

        private long total = -1;          // 容器总字节数
        private int produced = 0;         // 已产出字节数（含前 4 字节）
        private final byte[] hdrBuf = new byte[MAX_HDR];
        private int hdrFill = 0;
        private Header header;
        private Ctr ctr;
        private long payloadWritten = 0;
        private long payloadLen = -1;
        private boolean finished;
        private String fail;

        private final int bitSel, mask;

        public Reader(int w, int h, int bits, int rOff, int gOff, int bOff,
                      String password, OutputStream out) {
            if (bits < 1 || bits > 8) throw new IllegalArgumentException("bits");
            this.w = w;
            this.h = h;
            this.bits = bits;
            this.rOff = rOff;
            this.gOff = gOff;
            this.bOff = bOff;
            this.resW = (int) (w * Stego.RES_W);
            this.resH = (int) (h * Stego.RES_H);
            this.password = password;
            this.out = out;
            this.bitSel = (1 << bits) - 1;
            this.mask = ~bitSel;
        }

        /** 已经解析并校验通过的头部；null 表示还没读够 */
        public Header header() {
            return header;
        }

        /** 失败原因（头部校验不通过时非 null） */
        public String fail() {
            return fail;
        }

        public boolean finished() {
            return finished;
        }

        public long payloadWritten() {
            return payloadWritten;
        }

        /** @return false 表示可以停止解码了 */
        public boolean feedRow(int y, byte[] row, int off, int stride) throws IOException {
            if (finished) return false;
            if (y < resH) {
                // 这一行左侧有保留区
                for (int x = 0; x < w; x++) {
                    if (x < resW) continue;
                    if (!feedPixel(row, off + x * stride)) return false;
                }
            } else {
                for (int x = 0; x < w; x++) {
                    if (!feedPixel(row, off + x * stride)) return false;
                }
            }
            return true;
        }

        private boolean feedPixel(byte[] row, int p) throws IOException {
            for (int c = 0; c < 3; c++) {
                int o = p + (c == 0 ? rOff : c == 1 ? gOff : bOff);
                int v = row[o] & bitSel;
                acc = (acc << bits) | v;
                cnt += bits;
                while (cnt >= 8) {
                    int b = (int) ((acc >>> (cnt - 8)) & 0xFF);
                    cnt -= 8;
                    acc &= cnt == 0 ? 0L : (1L << cnt) - 1;
                    emit(b);
                    if (finished) return false;
                }
            }
            return true;
        }

        private void emit(int b) throws IOException {
            if (total < 0) {
                hdrBuf[produced] = (byte) b;
                produced++;
                if (produced == 4) {
                    long v = ((hdrBuf[0] & 0xFFL) << 24) | ((hdrBuf[1] & 0xFFL) << 16)
                            | ((hdrBuf[2] & 0xFFL) << 8) | (hdrBuf[3] & 0xFFL);
                    long cap = Stego.capacityPixels(w, h) * 3L * bits / 8;
                    if (v <= 0 || v > cap || v > Stego.MAX_PAYLOAD + 4096L) {
                        fail = "长度无效";
                        finished = true;
                        return;
                    }
                    total = v;
                    produced = 0;          // 之后重新从头部开始计数
                }
                return;
            }

            if (header == null) {
                if (hdrFill >= hdrBuf.length) {
                    fail = "头部过长";
                    finished = true;
                    return;
                }
                hdrBuf[hdrFill++] = (byte) b;
                tryParseHeader();
                return;
            }

            // 负载阶段
            int v = b;
            if (ctr != null) v ^= (ctr.next() & 0xFF);
            out.write(v);
            payloadWritten++;
            if (payloadWritten >= payloadLen) finished = true;
        }

        private void tryParseHeader() throws IOException {
            if (hdrFill < 1) return;
            int p = 0;
            boolean enc = hdrBuf[p++] == 1;
            if (enc) {
                if (hdrFill < 49) return;
                p = 49;
            }
            if (hdrFill < p + 1) return;
            int extLen = hdrBuf[p++] & 0xFF;
            if (extLen > 200) {
                fail = "扩展名异常";
                finished = true;
                return;
            }
            if (hdrFill < p + extLen + 4) return;

            byte[] verifier = null, salt = null;
            if (enc) {
                verifier = Arrays.copyOfRange(hdrBuf, 1, 33);
                salt = Arrays.copyOfRange(hdrBuf, 33, 49);
            }
            String ext = new String(hdrBuf, p, extLen, java.nio.charset.StandardCharsets.UTF_8);
            p += extLen;
            long len = ((hdrBuf[p] & 0xFFL) << 24) | ((hdrBuf[p + 1] & 0xFFL) << 16)
                    | ((hdrBuf[p + 2] & 0xFFL) << 8) | (hdrBuf[p + 3] & 0xFFL);
            p += 4;

            int hdrSize = p;
            // 决定性校验：总长度 == 头部 + 负载
            if (len < 0 || hdrSize + len != total) {
                fail = "结构不自洽";
                finished = true;
                return;
            }
            if (len > Stego.MAX_PAYLOAD + 4096L) {
                fail = "长度超限";
                finished = true;
                return;
            }
            // 允许 . _ - 等常见字符：原站的视频包装用的是 mp4.binpng 这种带点的扩展名
            for (int i = 0; i < extLen; i++) {
                char c = ext.charAt(i);
                boolean ok = (c >= 'a' && c <= 'z') || (c >= 'A' && c <= 'Z')
                        || (c >= '0' && c <= '9') || c == '.' || c == '_' || c == '-';
                if (!ok) {
                    fail = "扩展名异常";
                    finished = true;
                    return;
                }
            }

            if (enc) {
                if (password == null || password.isEmpty()) {
                    fail = "需要密码";
                    finished = true;
                    return;
                }
                byte[] v;
                try {
                    v = Stego.sha256(utf8(password + Stego.hex(salt)));
                } catch (Exception e) {
                    fail = "校验失败";
                    finished = true;
                    return;
                }
                if (!MessageDigest.isEqual(v, verifier)) {
                    fail = "密码错误";
                    finished = true;
                    return;
                }
                try {
                    ctr = new Ctr(password, salt);
                } catch (Exception e) {
                    fail = "密钥初始化失败";
                    finished = true;
                    return;
                }
            }
            header = new Header(enc, verifier, salt, ext, (int) len);
            payloadLen = len;
            if (len == 0) finished = true;
        }
    }

    // ---------------------------------------------------------------- 藏入

    /**
     * 把「长度前缀 + 头部 + 负载」的字节流按 bits 位写进每行像素的低位。
     * 调用方负责先把该行的封面颜色填好，这里只改低位。
     */
    public static final class Writer {
        private final int w, bits, rOff, gOff, bOff, resW, resH;
        private final int bitSel, mask;
        private final byte[] hdr;
        private final int payloadLen;
        private final InputStream payload;
        private final String password;
        private byte[] salt;

        private long remaining;      // 还要写多少字节（含 4 字节长度 + 头部 + 负载）
        private int state;           // 0=长度 1=头部 2=负载
        private int idx;             // 当前段内偏移
        private long acc = 0;          // 位累加器
        private int curBits;         // 累加器里还剩多少位
        private Ctr ctr;
        private boolean eof;

        public Writer(int w, int h, int bits, int rOff, int gOff, int bOff,
                      byte[] header, int payloadLen, InputStream payload, String password,
                      byte[] salt) throws Exception {
            this.w = w;
            this.bits = bits;
            this.rOff = rOff;
            this.gOff = gOff;
            this.bOff = bOff;
            this.resW = (int) (w * Stego.RES_W);
            this.resH = (int) (h * Stego.RES_H);
            this.bitSel = (1 << bits) - 1;
            this.mask = ~bitSel;
            this.hdr = header;
            this.payloadLen = payloadLen;
            this.payload = payload;
            this.password = password;
            this.salt = salt;
            this.remaining = 4L + header.length + payloadLen;
            if (salt != null) this.ctr = new Ctr(password, salt);
        }

        /** 本行还剩多少字节要写（用来判断是否需要继续解码/生成行） */
        public boolean done() {
            return bitsLeft() <= 0;
        }

        /** 往这一行的低位写数据；row 的 RGB 必须已填好 */
        public void fillRow(int y, byte[] row, int stride) throws IOException {
            if (y < resH) {
                for (int x = 0; x < w; x++) {
                    if (x < resW) continue;
                    writePixel(row, x * stride);
                }
            } else {
                for (int x = 0; x < w; x++) {
                    writePixel(row, x * stride);
                }
            }
        }

        /** 还有多少「比特」没被放进通道；注意最后一个字节的低位也必须写出去 */
        private long bitsLeft() {
            return remaining * 8L + curBits;
        }

        private void writePixel(byte[] row, int p) throws IOException {
            for (int c = 0; c < 3; c++) {
                if (bitsLeft() <= 0) return;
                int v = takeBits();
                int o = p + (c == 0 ? rOff : c == 1 ? gOff : bOff);
                row[o] = (byte) ((row[o] & mask) | v);
            }
        }

        /** 取 bits 位（MSB 优先，跨字节连续，和 embedNative 的位序一致） */
        private int takeBits() throws IOException {
            while (curBits < bits) {
                int nb = nextByte();
                acc = (acc << 8) | nb;
                curBits += 8;
            }
            int v = (int) ((acc >>> (curBits - bits)) & bitSel);
            curBits -= bits;
            acc &= curBits == 0 ? 0L : (1L << curBits) - 1;
            return v;
        }

        private int nextByte() throws IOException {
            if (remaining <= 0) return 0;
            remaining--;
            if (state == 0) {
                // 4 字节总长度
                int bodyLen = hdr.length + payloadLen;
                int shift = (3 - idx) * 8;
                idx++;
                if (idx == 4) {
                    state = 1;
                    idx = 0;
                }
                return (bodyLen >>> shift) & 0xFF;
            }
            if (state == 1) {
                int b = hdr[idx++] & 0xFF;
                if (idx >= hdr.length) {
                    state = 2;
                    idx = 0;
                }
                return b;
            }
            int b = payload.read();
            if (b < 0) {
                b = 0;              // 源文件比预期短：补零，长度校验会兜住
            }
            if (ctr != null) b ^= (ctr.next() & 0xFF);
            return b;
        }
    }

    static byte[] utf8(String s) {
        return s.getBytes(java.nio.charset.StandardCharsets.UTF_8);
    }
}
