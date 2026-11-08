package com.yanying.cloak.test;

import com.yanying.cloak.core.Stego;

import java.nio.ByteBuffer;
import java.util.Arrays;
import java.util.Random;

/**
 * 校验直接内存版本（embedBuf / extractBuf）与传统 int[] 版本逐字节一致。
 * 只在 JVM 跑，不依赖 Android。
 */
public class BufEquiv {

    public static void main(String[] args) throws Exception {
        Random rnd = new Random(42);
        int pass = 0, fail = 0;
        int[][] sizes = {{64, 64}, {97, 131}, {256, 200}, {301, 157}, {17, 300}};

        for (int[] sz : sizes) {
            int w = sz[0], h = sz[1], n = w * h;
            int[] base = new int[n];
            for (int i = 0; i < n; i++) base[i] = 0xFF000000 | (rnd.nextInt() & 0xFFFFFF);

            for (int bits : new int[]{2, 6, 8}) {
                long cap = Stego.maxPayload(w, h, bits);
                byte[] body = new byte[(int) Math.min(cap, 4000)];
                rnd.nextBytes(body);

                int[] a = base.clone();
                Stego.embed(a, w, h, body, bits);

                ByteBuffer buf = ByteBuffer.allocateDirect(n * 4);
                pack(buf, base);

                Stego.embedBuf(buf, w, h, body, bits, 0, 1, 2);

                boolean ok = true;
                for (int i = 0; i < n; i++) {
                    int p = a[i];
                    if ((buf.get(i * 4) & 0xFF) != ((p >>> 16) & 0xFF)
                            || (buf.get(i * 4 + 1) & 0xFF) != ((p >>> 8) & 0xFF)
                            || (buf.get(i * 4 + 2) & 0xFF) != (p & 0xFF)) {
                        ok = false;
                        break;
                    }
                }
                pass += ok ? 1 : 0;
                fail += ok ? 0 : 1;
                System.out.println((ok ? "PASS" : "FAIL") + "  embedBuf == embed      "
                        + w + "x" + h + "  bits=" + bits + "  body=" + body.length);

                byte[] e1 = Stego.extract(a, w, h, bits);
                byte[] e2 = Stego.extractBuf(buf, w, h, bits, 0, 1, 2);
                boolean ok2 = e1 != null && Arrays.equals(e1, e2)
                        && Arrays.equals(e1, body);
                pass += ok2 ? 1 : 0;
                fail += ok2 ? 0 : 1;
                System.out.println((ok2 ? "PASS" : "FAIL") + "  extractBuf == extract  "
                        + w + "x" + h + "  bits=" + bits);
            }
        }

        System.out.println("pass=" + pass + " fail=" + fail);
        if (fail > 0) System.exit(1);
    }

    /** 按 Android 的 ARGB_8888 内存布局（R,G,B,A）打包 */
    static void pack(ByteBuffer buf, int[] px) {
        for (int i = 0; i < px.length; i++) {
            int p = px[i];
            buf.put(i * 4, (byte) (p >>> 16));
            buf.put(i * 4 + 1, (byte) (p >>> 8));
            buf.put(i * 4 + 2, (byte) p);
            buf.put(i * 4 + 3, (byte) (p >>> 24));
        }
    }
}
