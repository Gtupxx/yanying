package com.yanying.cloak.core;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.util.Arrays;

/**
 * 站 2（鸭鸭图）算法：文件容器 + SHA-256 流密码 + LSB 隐写。
 *
 * 与线上版本字节级兼容，因此本 App 生成的图能在原网站解开，反之亦然。
 */
public final class Stego {

    private Stego() {}

    /** 可选隐写深度，与原站一致 */
    public static final int[] BITS = {2, 6, 8};

    static final double RES_W = 0.4;   // 左上角保留区宽（比例）
    static final double RES_H = 0.08;  // 左上角保留区高（比例）

    public static final int MAX_PAYLOAD = 1536 * 1024 * 1024;   // 1.5 GB，受 PNG 单块 2GB 与画布边长约束

    private static final SecureRandom RNG = new SecureRandom();

    /** 容器解析结果 */
    public static final class Decoded {
        /** 容器数组；负载已平移到下标 0（零拷贝，避免再复制一份几百 MB） */
        public final byte[] data;
        /** 负载真实长度，data 可能比它长 */
        public final int len;
        public final String ext;

        Decoded(byte[] data, int len, String ext) {
            this.data = data;
            this.len = len;
            this.ext = ext;
        }
    }

    /** 带中文提示的失败原因 */
    public static final class StegoException extends Exception {
        public StegoException(String m) {
            super(m);
        }
    }

    // ---------------------------------------------------------------- SHA-256

    static byte[] sha256(byte[] in) throws Exception {
        return MessageDigest.getInstance("SHA-256").digest(in);
    }

    static String hex(byte[] b) {
        char[] map = "0123456789abcdef".toCharArray();
        char[] out = new char[b.length * 2];
        for (int i = 0; i < b.length; i++) {
            int v = b[i] & 0xFF;
            out[i * 2] = map[v >>> 4];
            out[i * 2 + 1] = map[v & 0xF];
        }
        return new String(out);
    }

    static byte[] utf8(String s) {
        return s.getBytes(StandardCharsets.UTF_8);
    }

    /**
     * 密钥流：SHA256(pw ‖ hex(salt) ‖ 十进制计数器) 逐块拼接 —— 即把哈希当 CTR 用。
     * 与原站 q0() 完全一致。
     */
    static byte[] keystream(String password, byte[] salt, int len) throws Exception {
        byte[] prefix = utf8(password + hex(salt));
        byte[] out = new byte[len];
        MessageDigest md = MessageDigest.getInstance("SHA-256");
        byte[] block = new byte[32];
        int done = 0;
        int counter = 0;
        while (done < len) {
            md.reset();
            md.update(prefix);
            md.update(Integer.toString(counter).getBytes(StandardCharsets.US_ASCII));
            md.digest(block, 0, 32);
            int take = Math.min(32, len - done);
            System.arraycopy(block, 0, out, done, take);
            done += take;
            counter++;
        }
        return out;
    }

    // ---------------------------------------------------------------- 容器

    /**
     * 生成容器：flag(1) + [verifier(32) + salt(16)] + extLen(1) + ext + len(4,BE) + payload
     * 与原站 LA() 一致（视频的 .binpng 包装在 IO 层单独处理）。
     */
    public static byte[] build(byte[] payload, String ext, String password) throws Exception {
        byte[] extB = utf8(ext);
        if (extB.length > 255) throw new StegoException("扩展名过长");
        boolean enc = password != null && !password.isEmpty();

        byte[] salt = null, verifier = null, key = null;
        if (enc) {
            salt = new byte[16];
            RNG.nextBytes(salt);
            verifier = sha256(utf8(password + hex(salt)));
            key = keystream(password, salt, payload.length);
        }

        int total = 1 + (enc ? 48 : 0) + 1 + extB.length + 4 + payload.length;
        byte[] out = new byte[total];
        int p = 0;
        out[p++] = (byte) (enc ? 1 : 0);
        if (enc) {
            System.arraycopy(verifier, 0, out, p, 32);
            p += 32;
            System.arraycopy(salt, 0, out, p, 16);
            p += 16;
        }
        out[p++] = (byte) extB.length;
        System.arraycopy(extB, 0, out, p, extB.length);
        p += extB.length;
        putU32(out, p, payload.length);
        p += 4;
        if (enc) {
            for (int i = 0; i < payload.length; i++) out[p + i] = (byte) (payload[i] ^ key[i]);
        } else {
            System.arraycopy(payload, 0, out, p, payload.length);
        }
        return out;
    }

    public static Decoded parse(byte[] c, String password) throws StegoException, Exception {
        int p = 0;
        if (c.length < 1) throw new StegoException("文件头损坏");
        boolean enc = c[p++] == 1;

        byte[] verifier = null, salt = null;
        if (enc) {
            if (c.length < p + 48) throw new StegoException("文件头损坏");
            verifier = Arrays.copyOfRange(c, p, p + 32);
            p += 32;
            salt = Arrays.copyOfRange(c, p, p + 16);
            p += 16;
        }
        if (c.length < p + 1) throw new StegoException("文件头损坏");
        int extLen = c[p++] & 0xFF;
        if (c.length < p + extLen + 4) throw new StegoException("文件头损坏");
        String ext = new String(c, p, extLen, StandardCharsets.UTF_8);
        p += extLen;
        long len = getU32(c, p);
        p += 4;

        // 负载长度可以等于 MAX_PAYLOAD，所以这里用 4096 的余量判断
        if (len <= 0 || len > MAX_PAYLOAD + 4096L || p + len > c.length) {
            throw new StegoException("有效载荷损坏或长度无效");
        }
        int n = (int) len;
        // 原地平移到数组开头：几百 MB 的负载不能再复制一份
        if (p > 0) System.arraycopy(c, p, c, 0, n);

        if (enc) {
            if (password == null || password.isEmpty()) throw new StegoException("需要密码");
            byte[] v = sha256(utf8(password + hex(salt)));
            if (!MessageDigest.isEqual(v, verifier)) throw new StegoException("密码错误");
            byte[] key = keystream(password, salt, n);
            for (int i = 0; i < n; i++) c[i] ^= key[i];
        }
        return new Decoded(c, n, ext);
    }

    // ---------------------------------------------------------------- 容量

    /** 可写像素数（扣掉左上保留区） */
    public static long capacityPixels(int w, int h) {
        return (long) w * h - (long) ((int) (w * RES_W)) * ((int) (h * RES_H));
    }

    /** 给定画布与位深，最多能装多少字节负载 */
    public static long maxPayload(int w, int h, int bits) {
        long bitsAvail = capacityPixels(w, h) * 3L * bits;
        return bitsAvail / 8 - 4;     // 减 4 字节长度头
    }

    /** 自动封面尺寸（正方形，最小 64），与原站 GA() 一致 */
    public static int autoSize(int containerLen, int bits) {
        long need = 32L + (long) containerLen * 8;
        long px = (need + 3L * bits - 1) / (3L * bits);
        double usable = 1 - RES_W * RES_H;
        int side = (int) Math.ceil(Math.sqrt(px / usable));
        return Math.max(side, 64);
    }

    /** 负载在容器里的起始偏移（长度头 4 + flag/verifier/salt/extLen/ext/len） */
    public static int payloadOffset(String ext, boolean enc) {
        return 4 + 1 + (enc ? 48 : 0) + 1 + utf8(ext).length + 4;
    }

    /** 先按负载长度把容器分配好（直接内存），负载由调用方流式写入 */
    public static java.nio.ByteBuffer allocContainer(int payloadLen, String ext, boolean enc) {
        byte[] extB = utf8(ext);
        int bodyLen = 1 + (enc ? 48 : 0) + 1 + extB.length + 4 + payloadLen;
        java.nio.ByteBuffer buf = java.nio.ByteBuffer.allocateDirect(4 + bodyLen);
        buf.order(java.nio.ByteOrder.BIG_ENDIAN);
        buf.putInt(0, bodyLen);
        return buf;
    }

    /**
     * 负载已经写进容器后调用：补齐头部，并在需要时就地异或。
     * 这样整个流程只需要一份原生缓冲，Java 堆里不再留整份文件。
     */
    public static void seal(java.nio.ByteBuffer buf, int payloadLen, String ext, String password)
            throws Exception {
        byte[] extB = utf8(ext);
        if (extB.length > 255) throw new StegoException("扩展名过长");
        boolean enc = password != null && !password.isEmpty();

        byte[] salt = null, verifier = null;
        if (enc) {
            salt = new byte[16];
            RNG.nextBytes(salt);
            verifier = sha256(utf8(password + hex(salt)));
        }

        int p = 4;
        buf.put(p++, (byte) (enc ? 1 : 0));
        if (enc) {
            for (int i = 0; i < 32; i++) buf.put(p++, verifier[i]);
            for (int i = 0; i < 16; i++) buf.put(p++, salt[i]);
        }
        buf.put(p++, (byte) extB.length);
        for (byte b : extB) buf.put(p++, b);
        buf.putInt(p, payloadLen);
        p += 4;

        if (enc) {
            MessageDigest md = MessageDigest.getInstance("SHA-256");
            byte[] prefix = utf8(password + hex(salt));
            int done = 0, counter = 0;
            while (done < payloadLen) {
                md.reset();
                md.update(prefix);
                md.update(Integer.toString(counter).getBytes(StandardCharsets.US_ASCII));
                byte[] block = md.digest();
                int take = Math.min(32, payloadLen - done);
                for (int i = 0; i < take; i++) {
                    int q = p + done + i;
                    buf.put(q, (byte) (buf.get(q) ^ block[i]));
                }
                done += take;
                counter++;
            }
        }
    }

    /**
     * 直接在直接内存里生成容器：[4 字节长度][flag|verifier|salt|extLen|ext|len|payload]。
     * 大文件时避免在 Java 堆里多留一份容器副本。
     */
    public static java.nio.ByteBuffer buildNative(byte[] payload, String ext, String password)
            throws Exception {
        byte[] extB = utf8(ext);
        if (extB.length > 255) throw new StegoException("扩展名过长");
        boolean enc = password != null && !password.isEmpty();

        byte[] salt = null, verifier = null;
        if (enc) {
            salt = new byte[16];
            RNG.nextBytes(salt);
            verifier = sha256(utf8(password + hex(salt)));
        }

        int bodyLen = 1 + (enc ? 48 : 0) + 1 + extB.length + 4 + payload.length;
        java.nio.ByteBuffer buf = java.nio.ByteBuffer.allocateDirect(4 + bodyLen);
        buf.order(java.nio.ByteOrder.BIG_ENDIAN);
        buf.putInt(0, bodyLen);

        int p = 4;
        buf.put(p++, (byte) (enc ? 1 : 0));
        if (enc) {
            for (int i = 0; i < 32; i++) buf.put(p++, verifier[i]);
            for (int i = 0; i < 16; i++) buf.put(p++, salt[i]);
        }
        buf.put(p++, (byte) extB.length);
        for (byte b : extB) buf.put(p++, b);
        buf.putInt(p, payload.length);
        p += 4;

        if (enc) {
            // 分块生成密钥流并就地异或，避免再开一份整个负载大小的数组
            MessageDigest md = MessageDigest.getInstance("SHA-256");
            byte[] prefix = utf8(password + hex(salt));
            int done = 0, counter = 0;
            while (done < payload.length) {
                md.reset();
                md.update(prefix);
                md.update(Integer.toString(counter).getBytes(StandardCharsets.US_ASCII));
                byte[] block = md.digest();
                int take = Math.min(32, payload.length - done);
                for (int i = 0; i < take; i++) {
                    buf.put(p + done + i, (byte) (payload[done + i] ^ block[i]));
                }
                done += take;
                counter++;
            }
        } else {
            for (int i = 0; i < payload.length; i++) buf.put(p + i, payload[i]);
        }
        return buf;
    }

    /**
     * 从直接内存容器写比特到直接内存像素缓冲。
     * 容器第 0..3 字节是大端长度，随后是 body —— 和 embed(byte[]) 的比特流完全一致。
     */
    public static void embedNative(java.nio.ByteBuffer c, java.nio.ByteBuffer px,
                                   int w, int h, int bits,
                                   int rOff, int gOff, int bOff) {
        final int capacity = c.capacity();
        // 注意：256 MB 容器 × 8 = 2.1 Gbit，int 会溢出成负数，必须用 long
        final long total = (long) capacity * 8;
        final int bitSel = (1 << bits) - 1;
        final int mask = ~bitSel;
        final int resW = (int) (w * RES_W);
        final int resH = (int) (h * RES_H);

        long acc = 0;
        int cnt = 0, srcPos = 0;
        long written = 0;
        final int n = w * h;

        outer:
        for (int i = 0; i < n; i++) {
            int x = i % w;
            if (x < resW && (i / w) < resH) continue;
            int base = i * 4;
            for (int ch = 0; ch < 3; ch++) {
                while (cnt < bits) {
                    int bv = srcPos < capacity ? (c.get(srcPos) & 0xFF) : 0;
                    srcPos++;
                    acc = (acc << 8) | bv;
                    cnt += 8;
                }
                int v = (int) ((acc >>> (cnt - bits)) & bitSel);
                cnt -= bits;
                acc &= cnt == 0 ? 0L : (1L << cnt) - 1;

                int off = ch == 0 ? rOff : ch == 1 ? gOff : bOff;
                int q = base + off;
                int old = px.get(q) & 0xFF;
                px.put(q, (byte) ((old & mask) | v));

                written += bits;
                if (written >= total) break outer;
            }
        }
    }

    // ---------------------------------------------------------------- LSB 写入

    /**
     * 把容器逐比特写进每个像素 R/G/B 的最低 bits 位（MSB 优先，跳过左上保留区）。
     * 直接原地修改 px。
     */
    public static void embed(int[] px, int w, int h, byte[] body, int bits) {
        // 大负载时 int 会溢出，用 long
        final long total = 32L + (long) body.length * 8;
        final int mask = ~((1 << bits) - 1);
        final int resW = (int) (w * RES_W);
        final int resH = (int) (h * RES_H);
        final int limit = 4 + body.length;
        final int bodyLen = body.length;
        final int bitSel = (1 << bits) - 1;

        long acc = 0;
        int cnt = 0;
        int srcPos = 0;
        long written = 0;

        final int n = w * h;
        outer:
        for (int i = 0; i < n; i++) {
            int x = i % w;
            if (x < resW && (i / w) < resH) continue;

            int p0 = px[i];
            int r = (p0 >>> 16) & 0xFF, g = (p0 >>> 8) & 0xFF, b = p0 & 0xFF;

            for (int ch = 0; ch < 3; ch++) {
                // 取 bits 位（不足则补 0）
                while (cnt < bits) {
                    int bv;
                    if (srcPos < limit) {
                        int q = srcPos++;
                        bv = q < 4 ? (bodyLen >>> (24 - (q << 3))) & 0xFF : body[q - 4] & 0xFF;
                    } else {
                        bv = 0;
                    }
                    acc = (acc << 8) | bv;
                    cnt += 8;
                }
                int v = (int) ((acc >>> (cnt - bits)) & bitSel);
                cnt -= bits;
                acc &= cnt == 0 ? 0L : (1L << cnt) - 1;

                int nv = 0;
                if (ch == 0) nv = (r & mask) | v;
                else if (ch == 1) nv = (g & mask) | v;
                else nv = (b & mask) | v;

                if (ch == 0) r = nv;
                else if (ch == 1) g = nv;
                else b = nv;

                written += bits;
                if (written >= total) {
                    px[i] = (p0 & 0xFF000000) | (r << 16) | (g << 8) | b;
                    break outer;
                }
            }
            px[i] = (p0 & 0xFF000000) | (r << 16) | (g << 8) | b;
        }
    }

    // ---------------------------------------------------------------- LSB 读取

    /**
     * 按 bits 位深读回容器字节；结构不合法返回 null（调用方据此换下一个位深）。
     */
    public static byte[] extract(int[] px, int w, int h, int bits) {
        final int resW = (int) (w * RES_W);
        final int resH = (int) (h * RES_H);
        final int bitSel = (1 << bits) - 1;

        long acc = 0;
        int cnt = 0;
        int header = 0;          // 已读的位数
        int len = -1;
        byte[] out = null;
        int outPos = 0;

        final int n = w * h;
        for (int i = 0; i < n; i++) {
            int x = i % w;
            if (x < resW && (i / w) < resH) continue;

            int p = px[i];
            for (int ch = 0; ch < 3; ch++) {
                int v = ch == 0 ? (p >>> 16) & 0xFF : ch == 1 ? (p >>> 8) & 0xFF : p & 0xFF;
                v &= bitSel;
                acc = (acc << bits) | v;
                cnt += bits;

                if (len < 0) {
                    if (cnt >= 32) {
                        len = (int) ((acc >>> (cnt - 32)) & 0xFFFFFFFFL);
                        cnt -= 32;
                        acc &= cnt == 0 ? 0L : (1L << cnt) - 1;
                        // len 是「容器长度」= 负载 + 头部（约 54~309 字节），
                        // 不能直接拿 MAX_PAYLOAD 卡，否则满载文件会被误判为无效
                        long cap = capacityPixels(w, h) * 3L * bits / 8;
                        if (len <= 0 || len > MAX_PAYLOAD + 4096L || len > cap) return null;
                        out = new byte[len];
                    }
                }
                while (len > 0 && cnt >= 8) {
                    out[outPos++] = (byte) ((acc >>> (cnt - 8)) & 0xFF);
                    cnt -= 8;
                    acc &= cnt == 0 ? 0L : (1L << cnt) - 1;
                    if (outPos == len) return out;
                }
            }
        }
        return null;
    }

    // ---------------------------------------------------------------- 直接内存版本
    // 大画布时 int[] 会吃掉 Java 堆（4 字节/像素），这里改成在直接内存里按字节操作，
    // 像素缓冲就完全不占 Java 堆了，能隐写的文件大了好几倍。
    // rOff/gOff/bOff 是 R/G/B 在一个像素 4 字节里的偏移，由调用方探测后传入。

    public static void embedBuf(java.nio.ByteBuffer buf, int w, int h, byte[] body, int bits,
                                int rOff, int gOff, int bOff) {
        final int total = 32 + body.length * 8;
        final int bitSel = (1 << bits) - 1;
        final int mask = ~bitSel;
        final int resW = (int) (w * RES_W);
        final int resH = (int) (h * RES_H);
        final int limit = 4 + body.length;
        final int bodyLen = body.length;

        long acc = 0;
        int cnt = 0;
        int srcPos = 0;
        int written = 0;

        final int n = w * h;
        outer:
        for (int i = 0; i < n; i++) {
            int x = i % w;
            if (x < resW && (i / w) < resH) continue;
            int base = i * 4;

            for (int ch = 0; ch < 3; ch++) {
                while (cnt < bits) {
                    int bv;
                    if (srcPos < limit) {
                        int q = srcPos++;
                        bv = q < 4 ? (bodyLen >>> (24 - (q << 3))) & 0xFF : body[q - 4] & 0xFF;
                    } else {
                        bv = 0;
                    }
                    acc = (acc << 8) | bv;
                    cnt += 8;
                }
                int v = (int) ((acc >>> (cnt - bits)) & bitSel);
                cnt -= bits;
                acc &= cnt == 0 ? 0L : (1L << cnt) - 1;

                int off = ch == 0 ? rOff : ch == 1 ? gOff : bOff;
                int p = base + off;
                int old = buf.get(p) & 0xFF;
                buf.put(p, (byte) ((old & mask) | v));

                written += bits;
                if (written >= total) break outer;
            }
        }
    }

    public static byte[] extractBuf(java.nio.ByteBuffer buf, int w, int h, int bits,
                                    int rOff, int gOff, int bOff) {
        final int resW = (int) (w * RES_W);
        final int resH = (int) (h * RES_H);
        final int bitSel = (1 << bits) - 1;

        long acc = 0;
        int cnt = 0;
        int len = -1;
        byte[] out = null;
        int outPos = 0;

        final int n = w * h;
        for (int i = 0; i < n; i++) {
            int x = i % w;
            if (x < resW && (i / w) < resH) continue;
            int base = i * 4;

            for (int ch = 0; ch < 3; ch++) {
                int off = ch == 0 ? rOff : ch == 1 ? gOff : bOff;
                int v = buf.get(base + off) & bitSel;
                acc = (acc << bits) | v;
                cnt += bits;

                if (len < 0) {
                    if (cnt >= 32) {
                        len = (int) ((acc >>> (cnt - 32)) & 0xFFFFFFFFL);
                        cnt -= 32;
                        acc &= cnt == 0 ? 0L : (1L << cnt) - 1;
                        // len 是「容器长度」= 负载 + 头部（约 54~309 字节），
                        // 不能直接拿 MAX_PAYLOAD 卡，否则满载文件会被误判为无效
                        long cap = capacityPixels(w, h) * 3L * bits / 8;
                        if (len <= 0 || len > MAX_PAYLOAD + 4096L || len > cap) return null;
                        out = new byte[len];
                    }
                }
                while (len > 0 && cnt >= 8) {
                    out[outPos++] = (byte) ((acc >>> (cnt - 8)) & 0xFF);
                    cnt -= 8;
                    acc &= cnt == 0 ? 0L : (1L << cnt) - 1;
                    if (outPos == len) return out;
                }
            }
        }
        return null;
    }

    // ---------------------------------------------------------------- 小工具

    static void putU32(byte[] b, int off, int v) {
        b[off] = (byte) (v >>> 24);
        b[off + 1] = (byte) (v >>> 16);
        b[off + 2] = (byte) (v >>> 8);
        b[off + 3] = (byte) v;
    }

    static long getU32(byte[] b, int off) {
        return ((long) (b[off] & 0xFF) << 24) | ((b[off + 1] & 0xFF) << 16)
                | ((b[off + 2] & 0xFF) << 8) | (b[off + 3] & 0xFF);
    }
}
