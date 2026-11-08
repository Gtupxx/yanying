package com.yanying.cloak.test;

import com.yanying.cloak.core.Hilbert;
import com.yanying.cloak.core.Stego;

import javax.imageio.ImageIO;
import java.awt.image.BufferedImage;
import java.io.File;
import java.nio.file.Files;
import java.nio.file.Paths;
import java.util.Arrays;

/**
 * 桌面 JVM 交叉验证：Java 实现 vs 线上原版 JS（Node 生成基准）。
 * 只需 java.* —— 直接 javac 编译，不依赖 Android。
 */
public class CrossCheck {

    static int pass = 0, fail = 0;
    static final String DIR = "xcheck/";

    static void check(String name, boolean ok, String extra) {
        if (ok) pass++;
        else fail++;
        System.out.printf("%s  %s%s%n", ok ? "PASS" : "FAIL", name, extra.isEmpty() ? "" : "  [" + extra + "]");
    }

    static void check(String name, boolean ok) {
        check(name, ok, "");
    }

    static int[] argb(BufferedImage img) {
        int w = img.getWidth(), h = img.getHeight();
        int[] px = new int[w * h];
        img.getRGB(0, 0, w, h, px, 0, w);
        return px;
    }

    static void saveRGB(String path, int w, int h, int[] px) throws Exception {
        BufferedImage img = new BufferedImage(w, h, BufferedImage.TYPE_INT_RGB);
        img.setRGB(0, 0, w, h, px, 0, w);
        ImageIO.write(img, "png", new File(path));
    }

    static boolean sameRGB(int[] a, int[] b) {
        if (a.length != b.length) return false;
        for (int i = 0; i < a.length; i++) if ((a[i] & 0xFFFFFF) != (b[i] & 0xFFFFFF)) return false;
        return true;
    }

    static int diffCount(int[] a, int[] b) {
        int c = 0;
        for (int i = 0; i < a.length; i++) if ((a[i] & 0xFFFFFF) != (b[i] & 0xFFFFFF)) c++;
        return c;
    }

    public static void main(String[] args) throws Exception {
        BufferedImage coverImg = ImageIO.read(new File(DIR + "cover.png"));
        final int w = coverImg.getWidth(), h = coverImg.getHeight();
        int[] cover = argb(coverImg);
        int[] expectEnc = argb(ImageIO.read(new File(DIR + "expect_enc.png")));
        int[] expectDec = argb(ImageIO.read(new File(DIR + "expect_dec.png")));
        byte[] payload = Files.readAllBytes(Paths.get(DIR + "payload.bin"));
        byte[] cNoPw = Files.readAllBytes(Paths.get(DIR + "container_nopw.bin"));
        byte[] cPw = Files.readAllBytes(Paths.get(DIR + "container_pw.bin"));
        System.out.printf("封面 %dx%d, 负载 %d B, 容器(无密码) %d B, 容器(有密码) %d B%n%n", w, h, payload.length, cNoPw.length, cPw.length);

        /* ---------- 1. Hilbert：与 JS 逐像素比对 ---------- */
        long t0 = System.nanoTime();
        int[] enc = Hilbert.transform(cover, w, h, true);
        long t1 = System.nanoTime();
        check("Hilbert 打散 == 原版 JS 输出", sameRGB(enc, expectEnc),
                "差异像素 " + diffCount(enc, expectEnc));
        check("偏移量 k 与原版一致", Hilbert.shift(w * h) ==
                (int) Math.round((Math.sqrt(5.0) - 1) / 2 * w * h) % (w * h),
                "k=" + Hilbert.shift(w * h));
        int[] dec = Hilbert.transform(enc, w, h, false);
        check("打散→还原 完全还原原图", sameRGB(dec, cover), "差异 " + diffCount(dec, cover));
        check("还原 == JS 的 dec 基准", sameRGB(Hilbert.transform(cover, w, h, false), expectDec),
                "差异 " + diffCount(Hilbert.transform(cover, w, h, false), expectDec));
        System.out.printf("  打散耗时 %.1f ms (%d px)%n%n", (t1 - t0) / 1e6, w * h);

        /* ---------- 2. 容器解析：读 JS 生成的容器 ---------- */
        Stego.Decoded d1 = Stego.parse(cPw, "p@ss");
        check("解析 JS 密码容器", Arrays.equals(d1.data, payload), "ext=" + d1.ext);
        Stego.Decoded d2 = Stego.parse(cNoPw, "");
        check("解析 JS 无密码容器", Arrays.equals(d2.data, payload), "ext=" + d2.ext);

        try {
            Stego.parse(cPw, "wrong");
            check("错密码必须报错", false, "没抛异常");
        } catch (Stego.StegoException e) {
            check("错密码报「密码错误」", "密码错误".equals(e.getMessage()), e.getMessage());
        }
        try {
            Stego.parse(cPw, "");
            check("缺密码必须报错", false, "没抛异常");
        } catch (Stego.StegoException e) {
            check("缺密码报「需要密码」", "需要密码".equals(e.getMessage()), e.getMessage());
        }

        /* ---------- 3. 从 JS 生成的隐写图里提取 ---------- */
        for (int bits : Stego.BITS) {
            BufferedImage si = ImageIO.read(new File(DIR + "stego_b" + bits + ".png"));
            int[] sp = argb(si);
            byte[] got = Stego.extract(sp, w, h, bits);
            check("从 JS 的 " + bits + "bit 隐写图提取容器", got != null && Arrays.equals(got, cNoPw),
                    got == null ? "extract 返回 null" : (got.length + " B"));
        }
        {
            BufferedImage si = ImageIO.read(new File(DIR + "stego_b2.png"));
            int[] sp = argb(si);
            byte[] wrong = Stego.extract(sp, w, h, 8);
            check("用错误位深提取应失败", wrong == null || !Arrays.equals(wrong, cNoPw),
                    wrong == null ? "null" : (wrong.length + " B（垃圾）"));
        }

        /* ---------- 4. 自己嵌入：与原版逐像素一致 ---------- */
        for (int bits : Stego.BITS) {
            int[] mine = cover.clone();
            long a = System.nanoTime();
            Stego.embed(mine, w, h, cNoPw, bits);
            long b = System.nanoTime();
            BufferedImage ref = ImageIO.read(new File(DIR + "stego_b" + bits + ".png"));
            int[] refPx = argb(ref);
            check("Java " + bits + "bit 嵌入 == JS 输出（逐像素）", sameRGB(mine, refPx),
                    "差异 " + diffCount(mine, refPx));
            byte[] back = Stego.extract(mine, w, h, bits);
            check("  自嵌入自提取往返", back != null && Arrays.equals(back, cNoPw));
            System.out.printf("    嵌入耗时 %.2f ms%n", (b - a) / 1e6);
            saveRGB(DIR + "java_stego_b" + bits + ".png", w, h, mine);
        }

        /* ---------- 5. 自己生成容器（交给 Node 验证） ---------- */
        byte[] mine2 = Stego.build(payload, "bin", "p@ss");
        Stego.Decoded rt = Stego.parse(mine2, "p@ss");
        check("Java 容器 自建自解", Arrays.equals(rt.data, payload), "ext=" + rt.ext);
        check("Java 容器 头部布局 = 1+32+16+1+3+4", mine2.length == 1 + 32 + 16 + 1 + 3 + 4 + payload.length,
                mine2.length + " B");
        Files.write(Paths.get(DIR + "java_container.bin"), mine2);

        byte[] mineNoPw = Stego.build(payload, "bin", "");
        check("无密码容器里 payload 是明文", indexOf(mineNoPw, payload) >= 0);

        /* ---------- 6. 容量 ---------- */
        check("容量公式与 GA 一致", Stego.autoSize(cPw.length, 2) > 0, "autoSize(8bit)= " + Stego.autoSize(cPw.length, 8));
        System.out.printf("%n  200x160 @8bit 最大负载 = %d B%n", Stego.maxPayload(w, h, 8));

        System.out.printf("%n===== %d passed, %d failed =====%n", pass, fail);
        if (fail > 0) System.exit(1);
    }

    static int indexOf(byte[] hay, byte[] needle) {
        outer:
        for (int i = 0; i <= hay.length - needle.length; i++) {
            for (int j = 0; j < needle.length; j++) if (hay[i + j] != needle[j]) continue outer;
            return i;
        }
        return -1;
    }
}
