# 详细设计：像素混淆（Hilbert 曲线）

- **源码**：[`core/Hilbert.java`](../../src/com/yanying/cloak/core/Hilbert.java)
- **算法原理与公式**：[`docs/algorithms/hilbert.md`](../algorithms/hilbert.md)
- **上层入口**：`MainActivity` 面板 A「像素混淆 → 曲线混淆」

## 1. 设计目标

1. **纯 Java、零依赖**：不引用任何 `android.*`，可在桌面 JVM 单独编译与交叉验证。
2. **与线上原版 JS 逐像素一致**：包括递归分割细节、负数取整方式和位移量计算。
3. **纯置换、无密钥**：只搬像素位置，不改颜色值，往返必须零误差。
4. **可控的内存峰值**：批量处理多张图时按堆上限限制输入像素数，避免 OOM。

## 2. 类结构

`Hilbert` 为 `final` 工具类（私有构造）：

| 成员 | 可见性 | 职责 |
|---|---|---|
| `Builder` | `private static final` | 曲线坐标生成器：持有输出数组 `out`、宽度 `w`、游标 `p` |
| `Builder.gen(x, y, ax, ay, bx, by)` | package-private（内部） | 广义 Hilbert 递归，每访问一个像素就写入 `out[p++] = y*w + x` |
| `curve(w, h, out)` | `public static void` | 生成整条曲线到调用方数组 `out`（长度 ≥ `w*h`） |
| `shift(n)` | `public static int` | 计算位移量 `k` |
| `transform(px, w, h, encrypt)` | `public static int[]` | 主变换，返回新数组，不修改入参 |
| `transformInPlace(px, w, h, encrypt)` | `public static void` | 调用 `transform` 后 `System.arraycopy` 回原数组 |

> `transformInPlace` 不是零分配实现：内部仍会分配 `idx` 与 `out`，只是省去调用方自己的变量切换。

## 3. 数据结构

| 数组 | 长度 | 含义 |
|---|---|---|
| `px` | `w*h` | 输入 ARGB 像素；下标 `y*w + x` |
| `idx`（`out` in `curve`） | `w*h` | 曲线顺序表：`idx[j]` = 曲线上第 `j` 个像素的线性下标 |
| `out` | `w*h` | 变换结果 |

内存峰值（单张图，不含 Bitmap 与编码缓冲）：`3 × 4n = 12n` 字节（`px`、`idx`、`out`）。

## 4. 关键流程

### 4.1 曲线生成

入口根据长短边选择主方向：

```text
curve(w, h, out):
    if w >= h: gen(0, 0,  w, 0, 0, h)   // 主方向沿 x
    else:      gen(0, 0,  0, h, w, 0)   // 主方向沿 y
```

递归 `gen` 的设计要点：

1. **基准情况**：`bh == 1` 时沿 a 方向输出 `aw` 个点；`aw == 1` 时沿 b 方向输出 `bh` 个点。
2. **细分**：`ax2/ay2/bx2/by2` 取各分量的一半（`>> 1`），按 `2*aw > 3*bh` 决定切成两条还是三条子曲线；
   第三条子曲线的起点和方向向量取负值，用于折返。
3. **奇偶修正**：当某一半长度为奇数且原长度 > 2 时，对短边加一个单位方向，保证子块尺寸正确。
4. **JS 兼容**：JS 的 `Math.floor(a/2)` 对负数向负无穷取整，Java 必须用算术右移 `>> 1`；
   `Integer.signum` 对应 `Math.sign`。

递归深度随尺寸对数增长（每次细分至少减半），对 8 MP 图像远低于栈深限制。

### 4.2 位移量

```java
int k = (int) Math.round((Math.sqrt(5.0) - 1) / 2 * n);
k %= n;
return k < 0 ? k + n : k;
```

- 系数为黄金分割共轭比 `φ⁻¹ ≈ 0.6180339887498949`。
- 结果保证落在 `[0, n)`；`n = 1` 时 `k = 0`。

### 4.3 变换循环

```text
n = w * h
idx = new int[n]; curve(w, h, idx)
k = shift(n)
out = new int[n]
for j = 0 .. n-1:
    if encrypt: s = j - k; if s < 0: s += n
    else:       s = j + k; if s >= n: s -= n
    out[idx[j]] = px[idx[s]]
```

- 以**目标位置 `j`** 为主循环变量，直接写 `out[idx[j]]`，因此不需要额外的临时数组；
  输入 `px` 在整个循环中只读。
- `j ± k` 范围在 `(-n, 2n)` 内，单次加减即可归位；`n ≤ 8,000,000`，不会溢出 `int`。
- `px[idx[s]]` 整体搬运 ARGB 32 位值，Alpha 不变。

## 5. 与上层（面板 A）的集成

调用链：

```text
点击「混淆」/「解混淆」
  → startScrambleBatch() / startUnscrambleBatch()
  → startBatch(enc = true/false)
  → worker 线程：逐张 decodeCapped → getPixels → Hilbert.transform → createBitmap/setPixels
                 → Bitmaps.encode(JPEG q95 或 PNG q100) → Bitmaps.thumb(640)
  → ui.post：items.add(Item) → renderAlbum()
```

`startBatch` 的关键约定：

- **算法选择**：`algoChips.getSelected() == 0` 时走 `Hilbert.transform`，等于 1 时走 `KeyedScramble.transform`。
- **输出格式**：`jpeg = !keyed && fmt.getSelected() == 0`（`fmt` 顺序为 `JPEG, PNG`）。
  - 曲线混淆可选 JPEG（质量 95）或 PNG（质量 100）；
  - JPEG 利用 Hilbert 曲线的空间局部性，能扛二次压缩；PNG 用于无损精确还原。
- **像素上限**：

  ```text
  maxPixelsForScramble = clamp(floor(0.42 × Runtime.maxMemory() / 16), 1_000_000, 8_000_000)
  ```

  其中每像素约 16 字节：`px`(4) + `idx`(4) + `out`(4) + `Bitmap`(4)；
  上限 800 万像素与原站一致。`Bitmaps.decodeCapped` 负责按上限做整数倍降采样再解码。
- **批量与失败隔离**：
  - 单次最多处理结果 `MAX_ITEMS = 40` 条（Photo Picker 单次最多选 30 张）；
  - 每张图独立 `try/catch`，`OutOfMemoryError` 记「内存不足」，单张失败不中断其余图片；
  - 全部结束后统一提示成功数 / 失败数，并滚动到相册区。
- **命名与 MIME**：
  - `cloaked_<w>x<h>_<ts>.jpg|png`（混淆） / `restored_<w>x<h>_<ts>.jpg|png`（还原）；
  - MIME 对应 `image/jpeg` / `image/png`。
- **内存释放**：得到 `out` 后立即 `px = null`，编码后 `res.recycle()`，尽早降低峰值。

## 6. 边界条件与错误处理

| 场景 | 行为 |
|---|---|
| `w=1,h=1` | `k=0`，输出与原图相同 |
| 非方形 / 奇数尺寸 / 非 2 的幂 | 曲线递归本身支持任意 `w,h ≥ 1` |
| 输入像素数超过堆预算 | `decodeCapped` 先降采样，尺寸以实际解码结果为准 |
| 解码失败 / 非图片 | 该张记失败原因，继续下一张；全部失败时提示「处理失败：…」 |
| `OutOfMemoryError` | 捕获并记「内存不足」，不崩溃 |
| 输出 JPEG | 有损压缩，不保证逐像素还原；需要精确还原时选择 PNG |

## 7. 性能特征

- 时间：`curve` 生成 `O(n)` + 变换 `O(n)`；另加 Android 侧解码/编码。
- 空间：核心算法 `O(n)`（12 字节/像素）；上层另有 Bitmap（4 字节/像素）与编码缓冲。
- 桌面参考：800 万像素纯置换约 0.2–0.6 秒（见主 README）。

## 8. 测试设计

[`test/com/yanying/cloak/test/CrossCheck.java`](../../test/com/yanying/cloak/test/CrossCheck.java)（需先用原版 JS 生成基准）：

- Hilbert 打散结果与原版 JS 输出逐像素一致；
- `Hilbert.shift(w*h)` 与原版偏移量一致；
- 打散 → 还原完全恢复原图（统计通道差异为 0）；
- 还原结果与原版 JS 的解混淆基准逐像素一致。

改动 `Hilbert` 后必须重新跑 `CrossCheck`；任何递归分支、取整或 `shift` 的实现变化都可能破坏与原站的互通。
