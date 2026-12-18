package com.yanying.cloak.core;

/**
 * 站 3（变电站页面）算法：带密钥的像素置换 + RGB 异或密钥流。
 *
 * 密钥经 FNV-1a 哈希得到种子，再用 mulberry32 生成 Fisher-Yates 置换与异或流：
 * 打散时把第 i 个像素异或后放到 order[i]，解混淆按相反方向取回。
 * 密钥留空时使用默认密钥。
 */
public final class KeyedScramble {

    public static final String DEFAULT_KEY = "default-key-v1";

    private static final String SEED_PREFIX = "img-obf::v1::";
    private static final int XOR_SEED = 0x9e3779b9;

    private KeyedScramble() {}

    /** 密钥留空（含纯空白）时回落到默认密钥，与原页面行为一致 */
    public static String resolveKey(String raw) {
        String k = raw == null ? "" : raw.trim();
        return k.isEmpty() ? DEFAULT_KEY : k;
    }

    /** 未填自定义密钥 */
    public static boolean isDefaultKey(String raw) {
        return raw == null || raw.trim().isEmpty();
    }

    /** FNV-1a 32 位哈希（按 UTF-16 code unit，和 JS charCodeAt 一致） */
    public static int hashString(String str) {
        int h = 0x811C9DC5;
        for (int i = 0; i < str.length(); i++) {
            h ^= str.charAt(i);
            h *= 16777619;
        }
        return h;
    }

    /** mulberry32 可复现伪随机，返回 [0, 1) */
    private static final class Rand {
        private int a;

        Rand(int seed) {
            a = seed;
        }

        double next() {
            a += 0x6D2B79F5;
            int t = a;
            t = (t ^ (t >>> 15)) * (t | 1);
            t ^= t + (t ^ (t >>> 7)) * (t | 61);
            return ((t ^ (t >>> 14)) & 0xFFFFFFFFL) / 4294967296.0;
        }
    }

    /** Fisher-Yates 置换：order[i] 是第 i 个元素被放到的位置 */
    static int[] order(int n, int seed) {
        int[] order = new int[n];
        for (int i = 0; i < n; i++) order[i] = i;
        Rand rnd = new Rand(seed);
        for (int i = n - 1; i > 0; i--) {
            int j = (int) Math.floor(rnd.next() * (i + 1));
            int tmp = order[i];
            order[i] = order[j];
            order[j] = tmp;
        }
        return order;
    }

    /**
     * @param px      ARGB 像素（长度 = w*h），不会被修改
     * @param encrypt true = 混淆，false = 解混淆
     * @param key     自定义密钥；留空使用 {@link #DEFAULT_KEY}
     * @return 新数组
     */
    public static int[] transform(int[] px, int w, int h, boolean encrypt, String key) {
        final int n = w * h;
        final int seed = hashString(SEED_PREFIX + resolveKey(key));
        final int[] order = order(n, seed);
        final Rand streams = new Rand(seed ^ XOR_SEED);
        final int[] out = new int[n];
        for (int i = 0; i < n; i++) {
            int kr = (int) (streams.next() * 256);
            int kg = (int) (streams.next() * 256);
            int kb = (int) (streams.next() * 256);
            int src = encrypt ? px[i] : px[order[i]];
            int r = ((src >>> 16) & 0xFF) ^ kr;
            int g = ((src >>> 8) & 0xFF) ^ kg;
            int b = (src & 0xFF) ^ kb;
            int dst = (src & 0xFF000000) | (r << 16) | (g << 8) | b;
            out[encrypt ? order[i] : i] = dst;
        }
        return out;
    }
}
