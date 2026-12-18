package com.yanying.cloak.test;

import com.yanying.cloak.core.KeyedScramble;

/**
 * 桌面 JVM 验证：密钥混淆算法与 HTML 页面里的 JS 逐像素一致。
 * 基准向量由页面原版 JS 直接算出后硬编码在这里，不依赖外部文件。
 */
public class KeyedCheck {

    static int pass = 0, fail = 0;

    static void check(String name, boolean ok, String extra) {
        if (ok) pass++;
        else fail++;
        System.out.printf("%s  %s%s%n", ok ? "PASS" : "FAIL", name,
                extra.isEmpty() ? "" : "  [" + extra + "]");
    }

    static void check(String name, boolean ok) {
        check(name, ok, "");
    }

    static int[] pixels() {
        int n = 4 * 3;
        int[] px = new int[n];
        for (int i = 0; i < n; i++) {
            int r = (i * 37 + 11) & 255;
            int g = (i * 91 + 5) & 255;
            int b = (i * 53 + 200) & 255;
            int a = i == 5 ? 128 : 255;
            px[i] = (a << 24) | (r << 16) | (g << 8) | b;
        }
        return px;
    }

    static int[] parseHexArgb(String rgbs) {
        int[] px = new int[rgbs.length() / 8];
        for (int i = 0; i < px.length; i++) {
            int o = i * 8;
            int r = Integer.parseInt(rgbs.substring(o, o + 2), 16);
            int g = Integer.parseInt(rgbs.substring(o + 2, o + 4), 16);
            int b = Integer.parseInt(rgbs.substring(o + 4, o + 6), 16);
            int a = Integer.parseInt(rgbs.substring(o + 6, o + 8), 16);
            px[i] = (a << 24) | (r << 16) | (g << 8) | b;
        }
        return px;
    }

    public static void main(String[] args) {
        final int W = 4, H = 3;
        final int[] src = pixels();

        String[] keys = {"", "spell key", "自定义🔑"};
        long[] hashes = {1878572410L, 2753211982L, 1742705874L};
        String[] encHex = {
                "cd0d66ffb801fdffbea902ffe192ffff6fc2e9ff01d2d680f9c299ff977115ff423373ff9b36c6ffb77c31ff92fe58ff",
                "5001bcffd6ec1cff7c504f80b3ca1bff685673fff6592cff413629ff8e0fbcff69ffdbff366377fffdb67fffb4d87dff",
                "fee5f0ffc4306eff8e6cfaffc52652ffc2c874ff2aeca5ff60d27effd1d75bffc08f26ff37133580d9cc47ff1c556eff"
        };

        for (int i = 0; i < keys.length; i++) {
            String k = keys[i];
            long h = KeyedScramble.hashString("img-obf::v1::" + KeyedScramble.resolveKey(k)) & 0xFFFFFFFFL;
            check("hash key=\"" + k + "\"", h == hashes[i], h + " != " + hashes[i]);

            int[] enc = KeyedScramble.transform(src, W, H, true, k);
            int[] expectEnc = parseHexArgb(encHex[i]);
            check("混淆结果与 JS 逐像素一致 key=\"" + k + "\"", java.util.Arrays.equals(enc, expectEnc));

            int[] dec = KeyedScramble.transform(enc, W, H, false, k);
            check("  解混淆还原原图（含 alpha） key=\"" + k + "\"", java.util.Arrays.equals(dec, src));
        }

        check("空密钥 == 默认密钥", java.util.Arrays.equals(
                KeyedScramble.transform(src, W, H, true, ""),
                KeyedScramble.transform(src, W, H, true, KeyedScramble.DEFAULT_KEY)));
        check("空白密钥按空处理", java.util.Arrays.equals(
                KeyedScramble.transform(src, W, H, true, "   "),
                KeyedScramble.transform(src, W, H, true, "")));
        check("密钥首尾空白被裁掉", java.util.Arrays.equals(
                KeyedScramble.transform(src, W, H, true, "  abc  "),
                KeyedScramble.transform(src, W, H, true, "abc")));
        check("不同密钥结果不同", !java.util.Arrays.equals(
                KeyedScramble.transform(src, W, H, true, "a"),
                KeyedScramble.transform(src, W, H, true, "b")));

        int[] wrong = KeyedScramble.transform(
                KeyedScramble.transform(src, W, H, true, "a"), W, H, false, "b");
        check("错误密钥无法还原", !java.util.Arrays.equals(wrong, src));

        int[][] sizes = {{1, 1}, {1, 9}, {7, 3}, {64, 48}, {200, 160}};
        for (int[] s : sizes) {
            int w = s[0], h = s[1], n = w * h;
            int[] px = new int[n];
            for (int i = 0; i < n; i++) px[i] = 0xFF000000 | (int) ((i * 2654435761L) & 0xFFFFFF);
            int[] e = KeyedScramble.transform(px, w, h, true, "roundtrip");
            int[] d = KeyedScramble.transform(e, w, h, false, "roundtrip");
            check("往返 " + w + "x" + h, java.util.Arrays.equals(d, px));
        }

        System.out.printf("%n===== %d passed, %d failed =====%n", pass, fail);
        if (fail > 0) System.exit(1);
    }
}
