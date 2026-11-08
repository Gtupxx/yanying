package com.yanying.cloak.core;

/**
 * 站 1（小番茄）算法：广义 Hilbert 曲线 + 黄金分割整体位移。
 *
 * 曲线把 w×h 的每个像素恰好走一遍，得到序列 S。加密即把 S 循环左移 k 位，
 * 解密右移回来 —— 纯置换，无密钥。
 */
public final class Hilbert {

    private Hilbert() {}

    /** 曲线坐标生成器（移植自 Jakob Červený 的 gilbert2d 参考实现） */
    private static final class Builder {
        final int[] out;
        final int w;
        int p;

        Builder(int[] out, int w) {
            this.out = out;
            this.w = w;
        }

        void gen(int x, int y, int ax, int ay, int bx, int by) {
            final int aw = Math.abs(ax + ay);
            final int bh = Math.abs(bx + by);

            final int dax = Integer.signum(ax), day = Integer.signum(ay);
            final int dbx = Integer.signum(bx), dby = Integer.signum(by);

            if (bh == 1) {
                for (int i = 0; i < aw; i++) {
                    out[p++] = y * w + x;
                    x += dax;
                    y += day;
                }
                return;
            }
            if (aw == 1) {
                for (int i = 0; i < bh; i++) {
                    out[p++] = y * w + x;
                    x += dbx;
                    y += dby;
                }
                return;
            }

            // 注意：JS 用 Math.floor(a/2)，负数时必须用 >>1 才能得到同样的结果
            int ax2 = ax >> 1, ay2 = ay >> 1;
            int bx2 = bx >> 1, by2 = by >> 1;

            final int w2 = Math.abs(ax2 + ay2);
            final int h2 = Math.abs(bx2 + by2);

            if (2 * aw > 3 * bh) {
                if ((w2 & 1) != 0 && aw > 2) {
                    ax2 += dax;
                    ay2 += day;
                }
                gen(x, y, ax2, ay2, bx, by);
                gen(x + ax2, y + ay2, ax - ax2, ay - ay2, bx, by);
            } else {
                if ((h2 & 1) != 0 && bh > 2) {
                    bx2 += dbx;
                    by2 += dby;
                }
                gen(x, y, bx2, by2, ax2, ay2);
                gen(x + bx2, y + by2, ax, ay, bx - bx2, by - by2);
                gen(x + (ax - dax) + (bx2 - dbx),
                        y + (ay - day) + (by2 - dby),
                        -bx2, -by2, -(ax - ax2), -(ay - ay2));
            }
        }
    }

    /** curve[i] = 曲线上第 i 个像素的线性下标 */
    public static void curve(int w, int h, int[] out) {
        Builder b = new Builder(out, w);
        if (w >= h) b.gen(0, 0, w, 0, 0, h);
        else b.gen(0, 0, 0, h, w, 0);
    }

    /** k = round(0.618… × N)，上限 N-1 */
    public static int shift(int n) {
        int k = (int) Math.round((Math.sqrt(5.0) - 1) / 2 * n);
        k %= n;
        return k < 0 ? k + n : k;
    }

    /**
     * @param px      ARGB 像素（长度 = w*h），不会被修改
     * @param encrypt true = 打散，false = 还原
     * @return 新数组
     */
    public static int[] transform(int[] px, int w, int h, boolean encrypt) {
        final int n = w * h;
        final int[] idx = new int[n];
        curve(w, h, idx);
        final int k = shift(n);
        final int[] out = new int[n];

        if (encrypt) {
            // dst[P(j)] = src[P((j-k) mod n)]
            for (int j = 0; j < n; j++) {
                int s = j - k;
                if (s < 0) s += n;
                out[idx[j]] = px[idx[s]];
            }
        } else {
            // dst[P(j)] = src[P((j+k) mod n)]
            for (int j = 0; j < n; j++) {
                int s = j + k;
                if (s >= n) s -= n;
                out[idx[j]] = px[idx[s]];
            }
        }
        return out;
    }

    /** 原地版本：把结果写回同一个数组，额外省一个 n 的缓冲 */
    public static void transformInPlace(int[] px, int w, int h, boolean encrypt) {
        int[] r = transform(px, w, h, encrypt);
        System.arraycopy(r, 0, px, 0, r.length);
    }
}
