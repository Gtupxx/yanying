package com.yanying.cloak.test;

import com.yanying.cloak.core.Stego;
import com.yanying.cloak.io.Png;

import java.io.ByteArrayOutputStream;
import java.io.FileOutputStream;
import java.nio.ByteBuffer;
import java.util.Arrays;
import java.util.Random;

/**
 * 校验「原生内存容器 + 原生像素 + 自写 PNG 编码器」这套新管线：
 * 1. buildNative 与 build 的字节流完全一致
 * 2. embedNative 与 embed(int[]) 的像素结果完全一致
 * 3. Png.encode 产出合法 PNG（再由 Node 解码器二次校验）
 */
public class PngCheck {

    static int pass = 0, fail = 0;

    static void check(String name, boolean ok, String extra) {
        if (ok) pass++;
        else fail++;
        System.out.println((ok ? "PASS" : "FAIL") + "  " + name
                + (extra.isEmpty() ? "" : "  [" + extra + "]"));
    }

    static void check(String name, boolean ok) {
        check(name, ok, "");
    }

    public static void main(String[] args) throws Exception {
        Random rnd = new Random(7);

        // ---- 1. 容器字节流一致 ----
        String[][] cases = {{"txt", ""}, {"mp4", "pw123"}, {"zip", ""}};
        for (String[] c : cases) {
            byte[] payload = new byte[777 + rnd.nextInt(500)];
            rnd.nextBytes(payload);
            ByteBuffer nb = Stego.buildNative(payload, c[0], c[1]);
            byte[] by = Stego.build(payload, c[0], c[1]);

            byte[] nativeBytes = new byte[nb.capacity()];
            nb.position(0);
            nb.get(nativeBytes);

            byte[] expect = new byte[4 + by.length];
            expect[0] = (byte) (by.length >>> 24);
            expect[1] = (byte) (by.length >>> 16);
            expect[2] = (byte) (by.length >>> 8);
            expect[3] = (byte) by.length;
            System.arraycopy(by, 0, expect, 4, by.length);

            boolean same = Arrays.equals(nativeBytes, expect);
            if (!c[1].isEmpty()) same = nb.capacity() == expect.length;   // salt 随机，只比结构
            check("buildNative == build  ext=" + c[0] + " pw=" + (c[1].isEmpty() ? "-" : "yes"), same);
        }

        // ---- 2. 嵌入结果一致 ----
        int w = 96, h = 80;
        int[] base = new int[w * h];
        for (int i = 0; i < base.length; i++) base[i] = 0xFF000000 | (rnd.nextInt() & 0xFFFFFF);

        int[] bitsList = {2, 6, 8};
        for (int bits : bitsList) {
            byte[] payload = new byte[600];
            rnd.nextBytes(payload);
            byte[] body = Stego.build(payload, "bin", "");

            int[] a = base.clone();
            Stego.embed(a, w, h, body, bits);

            ByteBuffer container = Stego.buildNative(payload, "bin", "");
            ByteBuffer px = ByteBuffer.allocateDirect(w * h * 4);
            for (int i = 0; i < base.length; i++) {
                int p = base[i];
                px.put(i * 4, (byte) (p >>> 16));
                px.put(i * 4 + 1, (byte) (p >>> 8));
                px.put(i * 4 + 2, (byte) p);
                px.put(i * 4 + 3, (byte) (p >>> 24));
            }
            Stego.embedNative(container, px, w, h, bits, 0, 1, 2);

            boolean ok = true;
            for (int i = 0; i < base.length; i++) {
                int p = a[i];
                if ((px.get(i * 4) & 0xFF) != ((p >>> 16) & 0xFF)
                        || (px.get(i * 4 + 1) & 0xFF) != ((p >>> 8) & 0xFF)
                        || (px.get(i * 4 + 2) & 0xFF) != (p & 0xFF)) {
                    ok = false;
                    break;
                }
            }
            check("embedNative == embed  bits=" + bits, ok);

            byte[] back = Stego.extractBuf(px, w, h, bits, 0, 1, 2);
            check("extractBuf round-trip  bits=" + bits, back != null && Arrays.equals(back, body));
        }

        // ---- 3. PNG 编码 ----
        int pw = 37, ph = 23;
        ByteBuffer img = ByteBuffer.allocateDirect(pw * ph * 4);
        for (int i = 0; i < pw * ph; i++) {
            img.put(i * 4, (byte) (i * 7 & 0xFF));
            img.put(i * 4 + 1, (byte) (i * 13 & 0xFF));
            img.put(i * 4 + 2, (byte) (i * 29 & 0xFF));
            img.put(i * 4 + 3, (byte) 0xFF);
        }
        ByteArrayOutputStream bos = new ByteArrayOutputStream();
        Png.encode(img, pw, ph, 0, 1, 2, 3, bos);
        byte[] png = bos.toByteArray();
        System.out.println("png bytes=" + png.length);
        try (FileOutputStream out = new FileOutputStream("build\\test_png.png")) {
            out.write(png);
        }
        check("PNG signature+IEND", png.length > 8
                && (png[0] & 0xFF) == 0x89 && png[1] == 'P'
                && (png[png.length - 12] & 0xFF) == 0x00
                && png[png.length - 8] == 'I' && png[png.length - 4] == (byte) 0xAE);

        // 流式写文件版本
        java.io.File fout = new java.io.File("build\\test_png_file.png");
        Png.encodeToFile(img, pw, ph, 0, 1, 2, 3, fout);
        check("encodeToFile 产出非空", fout.length() > 100, fout.length() + " bytes");

        System.out.println("pass=" + pass + " fail=" + fail);
        if (fail > 0) System.exit(1);
    }
}
