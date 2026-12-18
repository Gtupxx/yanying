package com.yanying.cloak.core;

import javax.crypto.AEADBadTagException;
import javax.crypto.Cipher;
import javax.crypto.Mac;
import javax.crypto.spec.GCMParameterSpec;
import javax.crypto.spec.SecretKeySpec;
import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.io.SequenceInputStream;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.util.Arrays;

/**
 * 站 3（变电站 APK）的文件加密算法：.vovo 容器 v2（SBF2）。
 *
 * 容器结构（头部整体作为 AAD 参与认证）：
 *   0-3    "SBF2"          魔数
 *   4      版本 = 2
 *   5      标志位           bit1 = 使用自定义口令，bit2 = 口令随文件携带
 *   6-7    保留
 *   8-23   salt (16B)
 *   24-27  PBKDF2 迭代次数 (u32 BE)
 *   28-39  IV (12B)
 *   40-43  文件名长度 (u32 BE)
 *   44-..  文件名 (UTF-8)
 *   ..     原始大小 (u64 BE)
 *   ..     嵌入口令：u16 BE 长度 + UTF-8 字节（仅 EMBED 标志）
 *   尾部   分块 AES-256-GCM 密文，每块 4 MB，尾随 16B tag
 *
 * 密钥：有口令时 PBKDF2-HMAC-SHA256(200000 次)；否则用内置密钥
 * SHA-256(PAGE_SECRET + "|aes-256-gcm")。输出可选再套 16 字节 "VOVO" 头。
 */
public final class Sbf {

    public static final int VER = 2;
    public static final int CHUNK = 4 * 1024 * 1024;
    public static final int TAG = 16;
    public static final int ITER = 200000;

    public static final int FLAG_PASS = 2;
    public static final int FLAG_EMBED = 4;

    public static final int VOVO_HEADER = 16;
    public static final int PART_HEADER = 36;

    public static final int DETECT_PLAIN = 0;
    public static final int DETECT_SBF = 1;
    public static final int DETECT_VOVO = 2;
    public static final int DETECT_PART = 3;

    private static final String PAGE_SECRET = "substation.sbf2.7f3a9c1e4b2d8a60";
    private static final byte[] MAGIC = {0x53, 0x42, 0x46, 0x32};      // SBF2
    private static final byte[] VOVO_MAGIC = {0x56, 0x4f, 0x56, 0x4f}; // VOVO
    private static final byte[] PART_MAGIC = {0x53, 0x42, 0x46, 0x56}; // SBFV
    private static final String KEY_ALPHABET = "ABCDEFGHJKLMNPQRSTUVWXYZ23456789";
    private static final int MAX_NAME_LEN = 8192;
    private static final int MAX_KEY_LEN = 4096;

    private static final SecureRandom RND = new SecureRandom();
    private static final byte[] BUILTIN_KEY = sha256(
            utf8(PAGE_SECRET + "|aes-256-gcm"));

    private Sbf() {}

    public static final class SbfException extends Exception {
        public SbfException(String msg) {
            super(msg);
        }
    }

    public interface Progress {
        void onProgress(long done, long total);
    }

    public static final class Header {
        public int ver;
        public int flags;
        public byte[] salt;
        public int iter;
        public byte[] iv;
        public String name;
        public long size;
        public String embeddedKey;
        public int headerLen;
        public byte[] headerBytes;
    }

    public static final class Result {
        public final String name;
        public final long size;
        public final long totalBytes;
        public final int flags;
        public final String embeddedKey;
        public final String effectiveKey;

        Result(String name, long size, long totalBytes, int flags,
               String embeddedKey, String effectiveKey) {
            this.name = name;
            this.size = size;
            this.totalBytes = totalBytes;
            this.flags = flags;
            this.embeddedKey = embeddedKey;
            this.effectiveKey = effectiveKey;
        }
    }

    // ================================================================ 工具

    /** 0/1/2/3，判定顺序与原页面一致：分卷 → VOVO → SBF2 */
    public static int detect(byte[] head, int len) {
        if (len >= PART_HEADER && matches(PART_MAGIC, head, len)) return DETECT_PART;
        if (len >= VOVO_HEADER && matches(VOVO_MAGIC, head, len)) return DETECT_VOVO;
        if (len >= 4 && matches(MAGIC, head, len)) return DETECT_SBF;
        return DETECT_PLAIN;
    }

    /** 随机口令：去掉 0/O/1/I 这些容易看错的字符，与原页面一致 */
    public static String randomKey(int len) {
        if (len <= 0) len = 20;
        byte[] r = new byte[len];
        RND.nextBytes(r);
        StringBuilder sb = new StringBuilder(len);
        for (int i = 0; i < len; i++) sb.append(KEY_ALPHABET.charAt(r[i] & 31));
        return sb.toString();
    }

    /** 整份密文字节数（不含 VOVO 头）；embeddedKey 传实际写进文件的口令，没有则 null */
    public static long cipherSize(String name, long size, String embeddedKey) {
        int nameLen = utf8(name == null ? "file" : name).length;
        int keyBytes = embeddedKey != null ? 2 + utf8(embeddedKey).length : 0;
        long headerLen = 52L + nameLen + keyBytes;
        long total = chunkCount(size);
        return headerLen + total * TAG + size;
    }

    public static byte[] vovoHeader(long payloadLen) {
        byte[] h = new byte[VOVO_HEADER];
        put(h, 0, VOVO_MAGIC, 4);
        h[4] = 1;
        h[5] = 0;
        putU64(h, 8, payloadLen);
        return h;
    }

    // ================================================================ 加密

    public static Result encrypt(InputStream in, long size, String name, String pass,
                                 boolean embedKey, boolean withVovo, OutputStream out,
                                 Progress cb) throws Exception {
        return encrypt(in, size, name, pass, embedKey, withVovo, out, cb, null, null);
    }

    /**
     * @param salt 仅测试用；null 则随机 16 字节
     * @param iv   仅测试用；null 则随机 12 字节
     */
    public static Result encrypt(InputStream in, long size, String name, String pass,
                                 boolean embedKey, boolean withVovo, OutputStream out,
                                 Progress cb, byte[] salt, byte[] iv) throws Exception {
        if (size < 0) throw new SbfException("文件大小未知");
        String p = pass == null ? "" : pass;
        String embedded = embedKey ? (p.isEmpty() ? randomKey(20) : p) : null;
        String keyText = embedded != null ? embedded : (p.isEmpty() ? null : p);
        boolean usePass = keyText != null;

        if (salt == null) {
            salt = new byte[16];
            RND.nextBytes(salt);
        }
        if (iv == null) {
            iv = new byte[12];
            RND.nextBytes(iv);
        }
        int iter = usePass ? ITER : 0;
        byte[] key = usePass ? pbkdf2(keyText, salt, iter) : BUILTIN_KEY.clone();
        int flags = (usePass ? FLAG_PASS : 0) | (embedKey ? FLAG_EMBED : 0);
        byte[] header = buildHeader(flags, salt, iter, iv, name, size, embedded);
        long total = chunkCount(size);
        long cipherSize = header.length + total * TAG + size;

        if (withVovo) out.write(vovoHeader(cipherSize));
        out.write(header);

        final int bufCap = (int) Math.min(CHUNK, Math.max(1, size));
        byte[] buf = new byte[bufCap];
        long done = 0;
        for (long i = 0; i < total; i++) {
            int len = (int) Math.min((long) CHUNK, size - done);
            if (len > 0) readFully(in, buf, 0, len, "文件读取不完整，可能文件被改动");
            Cipher c = Cipher.getInstance("AES/GCM/NoPadding");
            c.init(Cipher.ENCRYPT_MODE, new SecretKeySpec(key, "AES"),
                    new GCMParameterSpec(128, chunkIv(iv, i)));
            c.updateAAD(chunkAad(header, i, total));
            byte[] ct = c.doFinal(buf, 0, len);
            out.write(ct);
            done += len;
            if (cb != null) cb.onProgress(done, size);
        }
        out.flush();
        long written = (withVovo ? VOVO_HEADER : 0) + cipherSize;
        return new Result(name, size, written, flags, embedded, keyText);
    }

    // ================================================================ 解密

    public static Result decrypt(InputStream in, long streamSize, String pass,
                                 OutputStream out, Progress cb) throws Exception {
        if (streamSize < 0) throw new SbfException("文件大小未知");
        byte[] pre = new byte[PART_HEADER];
        int preLen = readUpTo(in, pre, (int) Math.min(pre.length, streamSize));
        if (streamSize < 52 && !(preLen >= VOVO_HEADER && matches(VOVO_MAGIC, pre, preLen))) {
            throw new SbfException("文件太小，不是加密文件");
        }
        int kind = detect(pre, preLen);
        InputStream payloadIn;
        long payloadSize;
        if (kind == DETECT_VOVO) {
            if (preLen < VOVO_HEADER) throw new SbfException("文件不完整，可能传输时被截断");
            payloadSize = streamSize - VOVO_HEADER;
            payloadIn = preLen > VOVO_HEADER
                    ? new SequenceInputStream(
                            new ByteArrayInputStream(pre, VOVO_HEADER, preLen - VOVO_HEADER), in)
                    : in;
        } else if (kind == DETECT_PART) {
            throw new SbfException("这是分卷文件，请选择完整的 .vovo 单文件");
        } else if (kind == DETECT_SBF) {
            payloadSize = streamSize;
            payloadIn = new SequenceInputStream(new ByteArrayInputStream(pre, 0, preLen), in);
        } else {
            throw new SbfException("不是本工具加密的文件");
        }

        Header h = readHeader(payloadIn, payloadSize);
        if (h.ver != VER) throw new SbfException("版本不支持（v" + h.ver + "）");
        if (h.size < 0) throw new SbfException("文件头损坏");
        boolean embedded = (h.flags & FLAG_EMBED) != 0;
        if (embedded && h.iter <= 0) throw new SbfException("文件头损坏");
        if (!embedded && h.iter > 0 && (pass == null || pass.isEmpty())) {
            throw new SbfException("需要输入加密时使用的密钥");
        }
        String keyText = embedded ? h.embeddedKey : pass;
        byte[] key = h.iter > 0 ? pbkdf2(keyText, h.salt, h.iter) : BUILTIN_KEY.clone();
        long total = chunkCount(h.size);
        long expect = h.headerLen + total * TAG + h.size;
        if (payloadSize != expect) throw new SbfException("文件不完整，可能传输时被截断");

        final int bufCap = (int) Math.min(CHUNK, Math.max(1, h.size));
        byte[] ptBuf = new byte[bufCap];
        byte[] ctBuf = new byte[bufCap + TAG];
        long done = 0;
        for (long i = 0; i < total; i++) {
            int len = (int) Math.min((long) CHUNK, h.size - done);
            int ctLen = len + TAG;
            readFully(payloadIn, ctBuf, 0, ctLen, "文件不完整，可能传输时被截断");
            Cipher c = Cipher.getInstance("AES/GCM/NoPadding");
            c.init(Cipher.DECRYPT_MODE, new SecretKeySpec(key, "AES"),
                    new GCMParameterSpec(128, chunkIv(h.iv, i)));
            c.updateAAD(chunkAad(h.headerBytes, i, total));
            int pLen;
            try {
                pLen = c.doFinal(ctBuf, 0, ctLen, ptBuf, 0);
            } catch (AEADBadTagException e) {
                throw new SbfException(i == 0
                        ? "密钥不对，或文件已损坏"
                        : "文件已损坏（第 " + (i + 1) + " 块校验失败）");
            } catch (javax.crypto.BadPaddingException e) {
                throw new SbfException(i == 0
                        ? "密钥不对，或文件已损坏"
                        : "文件已损坏（第 " + (i + 1) + " 块校验失败）");
            }
            if (pLen > 0) out.write(ptBuf, 0, pLen);
            done += len;
            if (cb != null) cb.onProgress(done, h.size);
        }
        out.flush();
        return new Result(h.name, h.size, streamSize, h.flags,
                embedded ? h.embeddedKey : null, h.iter > 0 ? keyText : null);
    }

    // ================================================================ 头解析

    public static Header readHeader(InputStream in, long payloadSize) throws Exception {
        if (payloadSize < 52) throw new SbfException("文件太小，不是加密文件");
        byte[] fixed = new byte[52];
        readFully(in, fixed, 0, 52, "文件不完整，可能传输时被截断");
        if (!matches(MAGIC, fixed, 52)) throw new SbfException("不是本工具加密的文件");

        int flags = fixed[5] & 0xFF;
        long nameLenL = u32(fixed, 40);
        if (nameLenL > MAX_NAME_LEN) throw new SbfException("文件头损坏");
        int nameLen = (int) nameLenL;
        // 前 52 字节已经包含偏移 44 之后的 min(nameLen, 8) 字节文件名，
        // 头部基本长度是 52 + nameLen，因此还差 nameLen 字节
        byte[] rest = new byte[nameLen];
        readFully(in, rest, 0, rest.length, "文件不完整，可能传输时被截断");

        long baseLen = 52L + nameLen;
        String embeddedKey = "";
        int keyLen = 0;
        byte[] keyBytes = null;
        byte[] keyLenBytes = null;
        if ((flags & FLAG_EMBED) != 0) {
            if (payloadSize < baseLen + 2) throw new SbfException("文件不完整，可能传输时被截断");
            keyLenBytes = new byte[2];
            readFully(in, keyLenBytes, 0, 2, "文件不完整，可能传输时被截断");
            keyLen = u16(keyLenBytes, 0);
            if (keyLen > MAX_KEY_LEN) throw new SbfException("文件头损坏");
            if (payloadSize < baseLen + 2 + keyLen) {
                throw new SbfException("文件不完整，可能传输时被截断");
            }
            keyBytes = new byte[keyLen];
            readFully(in, keyBytes, 0, keyLen, "文件不完整，可能传输时被截断");
            embeddedKey = new String(keyBytes, StandardCharsets.UTF_8);
        }
        long headerLen = baseLen + (keyBytes != null ? 2L + keyLen : 0);
        if (payloadSize < headerLen + TAG) throw new SbfException("文件不完整，可能传输时被截断");

        int hl = (int) headerLen;
        byte[] headerBytes = new byte[hl];
        System.arraycopy(fixed, 0, headerBytes, 0, 52);
        System.arraycopy(rest, 0, headerBytes, 52, rest.length);
        if (keyBytes != null) {
            int off = (int) baseLen;
            headerBytes[off] = keyLenBytes[0];
            headerBytes[off + 1] = keyLenBytes[1];
            System.arraycopy(keyBytes, 0, headerBytes, off + 2, keyLen);
        }

        long iterL = u32(fixed, 24);
        if (iterL > Integer.MAX_VALUE) throw new SbfException("文件头损坏");
        Header h = new Header();
        h.ver = fixed[4] & 0xFF;
        h.flags = flags;
        h.salt = Arrays.copyOfRange(fixed, 8, 24);
        h.iter = (int) iterL;
        h.iv = Arrays.copyOfRange(fixed, 28, 40);
        h.name = new String(headerBytes, 44, nameLen, StandardCharsets.UTF_8);
        h.size = u64(headerBytes, 44 + nameLen);
        h.embeddedKey = embeddedKey;
        h.headerLen = hl;
        h.headerBytes = headerBytes;
        return h;
    }

    // ================================================================ 内部

    static byte[] buildHeader(int flags, byte[] salt, int iter, byte[] iv,
                              String name, long size, String embeddedKey) {
        byte[] nb = utf8(name == null ? "file" : name);
        byte[] kb = embeddedKey != null ? utf8(embeddedKey) : null;
        int len = 52 + nb.length + (kb != null ? 2 + kb.length : 0);
        byte[] h = new byte[len];
        put(h, 0, MAGIC, 4);
        h[4] = (byte) VER;
        h[5] = (byte) flags;
        put(h, 8, salt, 16);
        putU32(h, 24, iter);
        put(h, 28, iv, 12);
        putU32(h, 40, nb.length);
        put(h, 44, nb, nb.length);
        putU64(h, 44 + nb.length, size);
        if (kb != null) {
            putU16(h, 52 + nb.length, kb.length);
            put(h, 54 + nb.length, kb, kb.length);
        }
        return h;
    }

    private static long chunkCount(long size) {
        return size <= 0 ? 1 : (size - 1) / CHUNK + 1;
    }

    private static byte[] chunkIv(byte[] baseIv, long idx) {
        byte[] iv = new byte[12];
        System.arraycopy(baseIv, 0, iv, 0, 8);
        // 后 4 字节是大端 u32 块序号
        iv[8] = (byte) ((idx >>> 24) & 0xFF);
        iv[9] = (byte) ((idx >>> 16) & 0xFF);
        iv[10] = (byte) ((idx >>> 8) & 0xFF);
        iv[11] = (byte) (idx & 0xFF);
        return iv;
    }

    private static byte[] chunkAad(byte[] header, long idx, long total) {
        byte[] aad = new byte[header.length + 16];
        System.arraycopy(header, 0, aad, 0, header.length);
        putU64(aad, header.length, idx);
        putU64(aad, header.length + 8, total);
        return aad;
    }

    private static byte[] pbkdf2(String pass, byte[] salt, int iter) throws Exception {
        if (iter < 1) throw new SbfException("文件头损坏");
        byte[] pw = utf8(pass == null ? "" : pass);
        Mac mac = Mac.getInstance("HmacSHA256");
        mac.init(new SecretKeySpec(pw, "HmacSHA256"));
        byte[] block = new byte[salt.length + 4];
        System.arraycopy(salt, 0, block, 0, salt.length);
        block[block.length - 1] = 1;
        byte[] u = mac.doFinal(block);
        byte[] t = u.clone();
        for (int i = 1; i < iter; i++) {
            u = mac.doFinal(u);
            for (int j = 0; j < t.length; j++) t[j] ^= u[j];
        }
        return t;
    }

    private static byte[] sha256(byte[] data) {
        try {
            return MessageDigest.getInstance("SHA-256").digest(data);
        } catch (Exception e) {
            throw new RuntimeException(e);
        }
    }

    private static byte[] utf8(String s) {
        return s.getBytes(StandardCharsets.UTF_8);
    }

    private static boolean matches(byte[] magic, byte[] buf, int len) {
        if (len < magic.length) return false;
        for (int i = 0; i < magic.length; i++) if (buf[i] != magic[i]) return false;
        return true;
    }

    private static int readUpTo(InputStream in, byte[] buf, int want) throws IOException {
        int n = 0;
        while (n < want) {
            int r = in.read(buf, n, want - n);
            if (r < 0) break;
            if (r == 0) continue;
            n += r;
        }
        return n;
    }

    private static void readFully(InputStream in, byte[] buf, int off, int len, String err)
            throws IOException, SbfException {
        int n = 0;
        while (n < len) {
            int r = in.read(buf, off + n, len - n);
            if (r < 0) throw new SbfException(err);
            if (r == 0) continue;
            n += r;
        }
    }

    private static void put(byte[] dst, int off, byte[] src, int len) {
        System.arraycopy(src, 0, dst, off, len);
    }

    private static void putU16(byte[] b, int off, int v) {
        b[off] = (byte) ((v >>> 8) & 0xFF);
        b[off + 1] = (byte) (v & 0xFF);
    }

    private static void putU32(byte[] b, int off, int v) {
        b[off] = (byte) ((v >>> 24) & 0xFF);
        b[off + 1] = (byte) ((v >>> 16) & 0xFF);
        b[off + 2] = (byte) ((v >>> 8) & 0xFF);
        b[off + 3] = (byte) (v & 0xFF);
    }

    private static void putU64(byte[] b, int off, long v) {
        b[off] = (byte) ((v >>> 56) & 0xFF);
        b[off + 1] = (byte) ((v >>> 48) & 0xFF);
        b[off + 2] = (byte) ((v >>> 40) & 0xFF);
        b[off + 3] = (byte) ((v >>> 32) & 0xFF);
        b[off + 4] = (byte) ((v >>> 24) & 0xFF);
        b[off + 5] = (byte) ((v >>> 16) & 0xFF);
        b[off + 6] = (byte) ((v >>> 8) & 0xFF);
        b[off + 7] = (byte) (v & 0xFF);
    }

    private static int u16(byte[] b, int off) {
        return ((b[off] & 0xFF) << 8) | (b[off + 1] & 0xFF);
    }

    private static long u32(byte[] b, int off) {
        return ((long) (b[off] & 0xFF) << 24)
                | ((long) (b[off + 1] & 0xFF) << 16)
                | ((long) (b[off + 2] & 0xFF) << 8)
                | (long) (b[off + 3] & 0xFF);
    }

    private static long u64(byte[] b, int off) {
        long v = 0;
        for (int i = 0; i < 8; i++) v = (v << 8) | (b[off + i] & 0xFF);
        return v;
    }
}
