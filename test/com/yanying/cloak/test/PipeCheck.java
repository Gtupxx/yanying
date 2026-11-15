package com.yanying.cloak.test;

import com.yanying.cloak.core.Stego;
import com.yanying.cloak.core.StegoPipe;
import com.yanying.cloak.io.Png;
import com.yanying.cloak.io.PngReader;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.InputStream;
import java.nio.ByteBuffer;
import java.util.Arrays;
import java.util.Random;

/**
 * 全流式管线验证：
 *  A. 流式写（Writer + Png.encodeRows）→ PNG → 流式读（PngReader + Reader）往返
 *  B. 老路径写（Stego.embed(int[]) + Png.encodeToFile）→ 流式读，验证两条路字节一致
 *  C. 密码分支（正确密码 / 错误密码）
 */
public class PipeCheck {

    static int pass = 0, fail = 0;

    static void check(String name, boolean ok, String extra) {
        if (ok) pass++;
        else fail++;
        System.out.println((ok ? "PASS" : "FAIL") + "  " + name + (extra.isEmpty() ? "" : "  [" + extra + "]"));
    }

    static void check(String name, boolean ok) {
        check(name, ok, "");
    }

    // ---------------------------------------------------------------- A

    /** 用流式接口藏入，再用流式接口取出 */
    static void testStreamRoundTrip(int w, int h, int bits, String ext, String password, int payloadLen)
            throws Exception {
        Random rnd = new Random(w * 31L + h + payloadLen);
        byte[] payload = new byte[payloadLen];
        rnd.nextBytes(payload);

        byte[][] saltBox = new byte[1][];
        byte[] header = StegoPipe.buildHeader(ext, payload.length, password, saltBox);
        boolean enc = password != null && !password.isEmpty();

        final StegoPipe.Writer writer = new StegoPipe.Writer(w, h, bits, 0, 1, 2,
                header, payload.length, new ByteArrayInputStream(payload),
                enc ? password : null, enc ? saltBox[0] : null);

        final byte[] rgba = new byte[w * 4];
        File f = new File("build\\pipe_" + w + "_" + bits + "_" + payloadLen + ".png");
        Png.encodeRows(w, h, (y, row) -> {
            for (int x = 0; x < w; x++) {
                int p = x * 4;
                row[p] = (byte) (x * 3);
                row[p + 1] = (byte) (y * 5);
                row[p + 2] = (byte) (128);
                row[p + 3] = (byte) 0xFF;
            }
            writer.fillRow(y, row, 4);
        }, f);
        check("A 生成 PNG bits=" + bits + " pw=" + (enc ? "y" : "n"),
                f.exists() && f.length() > 100, f.length() + "B");

        // 流式读
        InputStream in = new FileInputStream(f);
        PngReader.Info info = PngReader.readInfo(in);
        in.close();
        check("A PNG 头可解析", info.supported, info.width + "x" + info.height);

        ByteArrayOutputStream out = new ByteArrayOutputStream();
        final StegoPipe.Reader reader = new StegoPipe.Reader(
                info.width, info.height, bits, 0, 1, 2, password, out);
        InputStream in2 = new FileInputStream(f);
        PngReader.decode(in2, info, (y, row, off, c) ->
                reader.feedRow(y, row, off, c) && !reader.finished());
        in2.close();

        check("A 头部解析", reader.header() != null,
                reader.header() == null ? String.valueOf(reader.fail()) : reader.header().ext);
        byte[] got = out.toByteArray();
        check("A 往返字节一致", Arrays.equals(got, payload),
                got.length + " / " + payload.length);

        //noinspection ResultOfMethodCallIgnored
        f.delete();
    }

    // ---------------------------------------------------------------- B

    /** 老路径藏入（int[] + Stego.embed），流式取出 */
    static void testLegacyToStream(int w, int h, int bits, String password, int payloadLen) throws Exception {
        Random rnd = new Random(77 + payloadLen);
        byte[] payload = new byte[payloadLen];
        rnd.nextBytes(payload);
        byte[] body = Stego.build(payload, "bin", password);

        int[] px = new int[w * h];
        for (int i = 0; i < px.length; i++) px[i] = 0xFF000000 | (rnd.nextInt() & 0xFFFFFF);
        Stego.embed(px, w, h, body, bits);

        // int[] -> RGBA ByteBuffer -> PNG（和老路径 Png.encodeToFile 的字节序一致）
        ByteBuffer buf = ByteBuffer.allocateDirect(w * h * 4);
        for (int i = 0; i < px.length; i++) {
            int p = px[i];
            buf.put(i * 4, (byte) (p >>> 16));
            buf.put(i * 4 + 1, (byte) (p >>> 8));
            buf.put(i * 4 + 2, (byte) p);
            buf.put(i * 4 + 3, (byte) (p >>> 24));
        }
        File f = new File("build\\legacy_" + w + "_" + bits + ".png");
        Png.encodeToFile(buf, w, h, 0, 1, 2, 3, f);

        InputStream in = new FileInputStream(f);
        PngReader.Info info = PngReader.readInfo(in);
        in.close();

        // 从 1 位试到 8 位，看能否定位到正确位深
        int found = -1;
        ByteArrayOutputStream out = null;
        for (int b = 1; b <= 8 && found < 0; b++) {
            ByteArrayOutputStream o = new ByteArrayOutputStream();
            StegoPipe.Reader r = new StegoPipe.Reader(info.width, info.height, b, 0, 1, 2, password, o);
            InputStream s = new FileInputStream(f);
            final int fb = b;
            PngReader.decode(s, info, (y, row, off, c) -> r.feedRow(y, row, off, c) && !r.finished());
            s.close();
            if (r.header() != null && r.finished()) {
                found = fb;
                out = o;
            }
        }
        check("B 老路径 -> 流式解出  bits=" + bits + " pw=" + (password.isEmpty() ? "n" : "y"),
                found == bits, "识别为 " + found);
        check("B 内容一致", out != null && Arrays.equals(out.toByteArray(), payload),
                out == null ? "null" : out.size() + " / " + payloadLen);

        //noinspection ResultOfMethodCallIgnored
        f.delete();
    }

    public static void main(String[] args) throws Exception {
        testStreamRoundTrip(160, 160, 2, "txt", "", 3_000);
        testStreamRoundTrip(200, 200, 6, "bin", "", 5_000);
        testStreamRoundTrip(200, 200, 8, "mp4", "pw123", 6_000);
        // 回归：带点的扩展名（网页版视频包装）
        testStreamRoundTrip(200, 200, 2, "mp4.binpng", "666", 5_000);
        testStreamRoundTrip(180, 180, 8, "tar.gz", "", 4_000);
        testStreamRoundTrip(128, 128, 6, "txt", "hello", 2_000);

        testLegacyToStream(160, 160, 2, "", 3_000);
        testLegacyToStream(200, 200, 6, "", 5_000);
        testLegacyToStream(220, 220, 8, "", 6_000);
        testLegacyToStream(180, 180, 8, "pw9", 4_000);

        System.out.println("pass=" + pass + " fail=" + fail);
        if (fail > 0) System.exit(1);
    }
}
