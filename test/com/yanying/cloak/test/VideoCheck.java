package com.yanying.cloak.test;

import com.yanying.cloak.core.StegoPipe;
import com.yanying.cloak.io.Png;
import com.yanying.cloak.io.PngReader;

import java.io.*;
import java.util.Arrays;
import java.util.Random;

/** 视频包装全链路：内层 PNG(RGB=视频) -> 藏入(mp4.binpng) -> 取出 -> 拆壳 -> 还原 */
public class VideoCheck {
    static int pass = 0, fail = 0;

    static void check(String n, boolean ok, String extra) {
        if (ok) pass++; else fail++;
        System.out.println((ok ? "PASS  " : "FAIL  ") + n + (extra.isEmpty() ? "" : "  [" + extra + "]"));
    }

    /** 把字节包装成 PNG：RGB 逐像素，alpha=255 */
    static File wrap(byte[] data, File out) throws Exception {
        int px = (data.length + 2) / 3;
        int w = (int) Math.ceil(Math.sqrt(px));
        int h = (int) Math.ceil((double) px / w);
        final int W = w, H = h;
        Png.encodeRows(W, H, (y, rgba) -> {
            for (int x = 0; x < W; x++) {
                long idx = (long) y * W + x;
                int q = x * 4;
                long b0 = idx * 3;
                rgba[q] = b0 < data.length ? data[(int) b0] : 0;
                rgba[q + 1] = b0 + 1 < data.length ? data[(int) b0 + 1] : 0;
                rgba[q + 2] = b0 + 2 < data.length ? data[(int) b0 + 2] : 0;
                rgba[q + 3] = (byte) 0xFF;
            }
        }, out);
        return out;
    }

    /** 拆壳：内层 PNG 的 RGB 连成字节，去尾部补零 */
    static byte[] unwrap(File png) throws Exception {
        InputStream i1 = new FileInputStream(png);
        PngReader.Info info = PngReader.readInfo(i1);
        i1.close();
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        InputStream i2 = new FileInputStream(png);
        PngReader.decode(i2, info, (y, row, off, ch) -> {
            for (int x = 0; x < info.width; x++) {
                int q = off + x * ch;
                out.write(row[q]);
                out.write(row[q + 1]);
                out.write(row[q + 2]);
            }
            return true;
        });
        i2.close();
        byte[] b = out.toByteArray();
        int end = b.length - 1;
        while (end >= 0 && b[end] == 0) end--;
        return Arrays.copyOf(b, end + 1);
    }

    public static void main(String[] a) throws Exception {
        Random rnd = new Random(20261115);
        // 模拟视频：400KB 随机，末字节非零（否则会被截尾吃掉）
        byte[] video = new byte[400_000];
        rnd.nextBytes(video);
        video[video.length - 1] = 0x5A;

        File inner = wrap(video, new File("build\\inner.png"));
        byte[] innerBytes = java.nio.file.Files.readAllBytes(inner.toPath());
        check("内层包装 PNG 生成", inner.length() > 1000, inner.length() + "B");
        byte[] back = unwrap(inner);
        check("内层拆包还原视频", Arrays.equals(back, video), back.length + " / " + video.length);

        int[] bitsList = {2, 6, 8};
        String[] pwList = {"", "666"};
        for (int bits : bitsList) {
            for (String pw : pwList) {
                String tag = "bits=" + bits + " pw=" + (pw.isEmpty() ? "无" : pw);
                boolean enc = !pw.isEmpty();

                // 藏：把内层 PNG 当成 mp4.binpng 载荷
                byte[][] saltBox = new byte[1][];
                byte[] hdr = StegoPipe.buildHeader("mp4.binpng", innerBytes.length, pw, saltBox);
                int W = 1000, H = 1000;
                StegoPipe.Writer w = new StegoPipe.Writer(W, H, bits, 0, 1, 2,
                        hdr, innerBytes.length, new ByteArrayInputStream(innerBytes),
                        enc ? pw : null, enc ? saltBox[0] : null);
                File stego = new File("build\\video_" + bits + "_" + (enc ? "pw" : "np") + ".png");
                Png.encodeRows(W, H, (y, rgba) -> {
                    for (int x = 0; x < 1000; x++) {
                        int q = x * 4;
                        rgba[q] = (byte) (x * 3);
                        rgba[q + 1] = (byte) (y * 5);
                        rgba[q + 2] = (byte) 120;
                        rgba[q + 3] = (byte) 0xFF;
                    }
                    w.fillRow(y, rgba, 4);
                }, stego);
                check(tag + " 藏入产物", stego.length() > 1000, stego.length() + "B");

                // 取：自动探测位深
                InputStream s1 = new FileInputStream(stego);
                PngReader.Info info = PngReader.readInfo(s1);
                s1.close();
                int found = -1;
                byte[] gotPayload = null;
                for (int b = 1; b <= 8 && found < 0; b++) {
                    ByteArrayOutputStream o = new ByteArrayOutputStream();
                    StegoPipe.Reader r = new StegoPipe.Reader(info.width, info.height, b, 0, 1, 2, pw, o);
                    InputStream s2 = new FileInputStream(stego);
                    PngReader.decode(s2, info, (y, row, off, c) -> r.feedRow(y, row, off, c) && !r.finished());
                    s2.close();
                    if (r.header() != null && r.finished()) {
                        found = b;
                        gotPayload = o.toByteArray();
                        check(tag + " 头部 ext", "mp4.binpng".equals(r.header().ext), r.header().ext);
                    }
                }
                check(tag + " 位深识别", found == bits, "识别为 " + found);
                check(tag + " 载荷字节一致", Arrays.equals(gotPayload, innerBytes),
                        (gotPayload == null ? "null" : gotPayload.length) + " / " + innerBytes.length);

                // 拆壳
                File gotInner = new File("build\\got_" + bits + "_" + (enc ? "pw" : "np") + ".png");
                try (FileOutputStream fo = new FileOutputStream(gotInner)) {
                    if (gotPayload != null) fo.write(gotPayload);
                }
                byte[] v2 = gotInner.length() > 0 ? unwrap(gotInner) : new byte[0];
                check(tag + " 视频还原", Arrays.equals(v2, video), v2.length + " / " + video.length);

                stego.delete();
                gotInner.delete();
            }
        }
        // 错误密码必须拒绝
        for (int bits : bitsList) {
            File stego = new File("build\\video_" + bits + "_pw.png");
            if (!stego.exists()) continue;
            InputStream s1 = new FileInputStream(stego);
            PngReader.Info info = PngReader.readInfo(s1);
            s1.close();
            String msg = null;
            for (int b = 1; b <= 8 && msg == null; b++) {
                StegoPipe.Reader r = new StegoPipe.Reader(info.width, info.height, b, 0, 1, 2, "wrong", new ByteArrayOutputStream());
                InputStream s2 = new FileInputStream(stego);
                PngReader.decode(s2, info, (y, row, off, c) -> r.feedRow(y, row, off, c) && !r.finished());
                s2.close();
                if (r.fail() != null && r.fail().contains("密码")) msg = r.fail();
            }
            check("bits=" + bits + " 错误密码被拒", "密码错误".equals(msg), String.valueOf(msg));
        }
        System.out.println("pass=" + pass + " fail=" + fail);
        if (fail > 0) System.exit(1);
    }
}