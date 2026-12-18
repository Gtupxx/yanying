# 像素混淆：广义 Hilbert 曲线 + 黄金分割位移

- **来源**：小番茄图片混淆（`ranzt.com/xiaofanqiehunxiao`）
- **实现**：[`Hilbert.java`](../../src/com/yanying/cloak/core/Hilbert.java)
- **密钥**：无（纯置换，可逆）
- **互通性**：打散结果与原站逐像素一致

## 1. 原理

1. 用一条**广义 Hilbert（Gilbert）空间填充曲线**遍历 `w × h` 的每个像素恰好一次，得到序列 `P[0..n-1]`（`n = w × h`，`P[j]` 是第 `j` 个像素的线性下标）。
2. 取黄金分割共轭比 `0.6180339887…` 计算整体位移量：

   ```
   φ⁻¹ = (√5 − 1) / 2 ≈ 0.6180339887498949
   k   = round(φ⁻¹ × n) mod n
   ```

3. 把序列整体循环移动 `k` 位，再放回原坐标。

因为曲线保证「曲线上相邻的像素在空间上也大致相邻」，打散后图像仍保留大块色彩区域，
轮廓在微信 / 微博一类二次压缩后依然可辨，同时视觉上完全混乱。

## 2. 曲线生成

移植自 Jakob Červený 的 `gilbert2d` 广义 Hilbert 曲线参考实现，递归函数签名为
`gen(x, y, ax, ay, bx, by)`：`(ax, ay)` 是主方向向量，`(bx, by)` 是次方向向量，二者张成一个矩形区域。

```text
curve(w, h):
    if w >= h: gen(0, 0,  w, 0, 0, h)
    else:      gen(0, 0,  0, h, w, 0)

gen(x, y, ax, ay, bx, by):
    aw = |ax + ay|;  bh = |bx + by|
    dax = sign(ax); day = sign(ay); dbx = sign(bx); dby = sign(by)

    if bh == 1:                 // 只剩一条线，沿 a 方向走 aw 步
        for i in 0..aw-1: 输出 (x, y); x += dax; y += day
        return
    if aw == 1:                 // 只剩一条线，沿 b 方向走 bh 步
        for i in 0..bh-1: 输出 (x, y); x += dbx; y += dby
        return

    ax2 = ax >> 1; ay2 = ay >> 1
    bx2 = bx >> 1; by2 = by >> 1
    w2 = |ax2 + ay2|; h2 = |bx2 + by2|

    if 2 * aw > 3 * bh:
        if (w2 & 1) != 0 and aw > 2:
            ax2 += dax; ay2 += day
        gen(x, y, ax2, ay2, bx, by)
        gen(x + ax2, y + ay2, ax - ax2, ay - ay2, bx, by)
    else:
        if (h2 & 1) != 0 and bh > 2:
            bx2 += dbx; by2 += dby
        gen(x, y, bx2, by2, ax2, ay2)
        gen(x + bx2, y + by2, ax, ay, bx - bx2, by - by2)
        gen(x + (ax - dax) + (bx2 - dbx),
            y + (ay - day) + (by2 - dby),
            -bx2, -by2, -(ax - ax2), -(ay - ay2))
```

> **与 JS 对齐的细节**：JS 用 `Math.floor(a / 2)`，负数向负无穷取整；
> 因此 Java 侧必须用算术右移 `ax >> 1`，不能直接写 `ax / 2`（后者向零取整）。

## 3. 加解密公式

设 `P[j]` 为曲线上第 `j` 个像素的线性下标，`k` 为上面的位移量：

```text
混淆：dst[P[j]] = src[P[(j − k) mod n]]
还原：dst[P[j]] = src[P[(j + k) mod n]]
```

两者互为逆变换：先混淆再还原（或先还原再混淆）得到原图，逐通道零误差。
Alpha 通道随像素一起搬运，不会改变。

## 4. 复杂度与边界

- 时间 `O(w·h)`；空间为曲线下标数组 `int[n]` + 输出数组 `int[n]`（另有原地版本 `transformInPlace`）。
- `n = 1` 时 `k = 0`，结果与原图相同。
- 任意 `w × h`（含非方形、非 2 的幂、奇数尺寸）都适用。
- 还原时必须知道原图尺寸（从图片本身读取即可），算法本身不保存任何元数据。

## 5. 安全说明

- 这是一个**公开且无密钥的双射置换**，任何人拿到图都能还原，不能用于保护隐私数据。
- 适合用于「让图片无法直接浏览、但能扛住压缩」的轻度混淆场景。

## 6. 验证

[`CrossCheck.java`](../../test/com/yanying/cloak/test/CrossCheck.java) 覆盖：
曲线双射性、与线上原版 JS 输出逐像素一致、往返可精确还原。
