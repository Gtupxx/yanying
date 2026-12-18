# 详细设计：密钥混淆

- **源码**：[`core/KeyedScramble.java`](../../src/com/yanying/cloak/core/KeyedScramble.java)
- **算法原理与公式**：[`docs/algorithms/keyed-scramble.md`](../algorithms/keyed-scramble.md)
- **上层入口**：`MainActivity` 面板 A「像素混淆 → 密钥混淆」

## 1. 设计目标

1. **与原页面 JS 逐像素一致**：哈希、伪随机数、浮点取整与放置顺序都必须完全复现。
2. **确定性**：相同密钥 + 相同图片尺寸 → 相同置换与异或流，加解密互为逆操作。
3. **纯 Java、零依赖**：便于桌面 JVM 基准向量测试。
4. **轻量**：除 `order` 与输出数组外不引入额外大对象。

## 2. 类结构与常量

`KeyedScramble` 为 `final` 工具类：

| 常量 / 成员 | 值 / 类型 | 说明 |
|---|---|---|
| `DEFAULT_KEY` | `"default-key-v1"` | 密钥留空时回落使用 |
| `SEED_PREFIX` | `"img-obf::v1::"` | 种子字符串前缀 |
| `XOR_SEED` | `0x9e3779b9` | 异或流 PRNG 的种子扰动掩码 |
| `Rand` | `private static final class` | mulberry32；字段仅一个 `int a`，方法 `double next()` |
| `resolveKey(raw)` | `public static String` | `trim()` 后为空返回 `DEFAULT_KEY`，否则返回 trim 后的值 |
| `isDefaultKey(raw)` | `public static boolean` | 原始输入是否为 null/全空白（与 `resolveKey` 判定一致，辅助 API） |
| `hashString(str)` | `public static int` | FNV-1a 32 位，按 UTF-16 code unit |
| `order(n, seed)` | package-private `static int[]` | Fisher-Yates 置换表，测试可直接调用 |
| `transform(px, w, h, encrypt, key)` | `public static int[]` | 主变换 |

## 3. 数据结构与随机数流

### 3.1 两条独立的 PRNG 流

```text
seed    = FNV1a32( "img-obf::v1::" + resolveKey(key) )
permRnd = mulberry32(seed)              // 只用于 Fisher-Yates，消耗 n-1 次
xorRnd  = mulberry32(seed ^ 0x9E3779B9) // 只用于 RGB 异或流，消耗 3n 次
```

两条流互不干扰；顺序必须是**先完整生成 `order`，再生成异或流**（若交错调用会与原站不一致）。

### 3.2 `Rand.next()` 实现要点

```java
a += 0x6D2B79F5;
int t = a;
t = (t ^ (t >>> 15)) * (t | 1);
t ^= t + (t ^ (t >>> 7)) * (t | 61);
return ((t ^ (t >>> 14)) & 0xFFFFFFFFL) / 4294967296.0;
```

| Java 写法 | 等价 JS 语义 | 说明 |
|---|---|---|
| `int` 溢出乘法 | `Math.imul(...)` | 32 位模乘 |
| `>>>` | `>>>` | 无符号右移 |
| `& 0xFFFFFFFFL` | `>>> 0` | 转无符号 32 位再归一化 |
| `/ 4294967296.0` | `/ 4294967296` | double 除法，区间 `[0, 1)` |

### 3.3 置换表 `order`

```text
order = [0, 1, ..., n-1]
rnd = mulberry32(seed)
for i = n-1 downto 1:
    j = floor(rnd.next() * (i + 1))
    swap(order[i], order[j])
```

`order[i]` 表示输入序号 `i` 的像素在输出中的目标位置。

## 4. 主变换流程

```text
n = w * h
seed = hashString("img-obf::v1::" + resolveKey(key))
order = order(n, seed)
streams = Rand(seed ^ 0x9e3779b9)
out = new int[n]

for i = 0 .. n-1:
    kr = floor(streams.next() * 256)
    kg = floor(streams.next() * 256)
    kb = floor(streams.next() * 256)

    src = encrypt ? px[i] : px[order[i]]
    r = ((src >>> 16) & 0xFF) ^ kr
    g = ((src >>>  8) & 0xFF) ^ kg
    b = ( src         & 0xFF) ^ kb
    dst = (src & 0xFF000000) | (r << 16) | (g << 8) | b

    out[encrypt ? order[i] : i] = dst
```

设计要点：

- **异或流下标固定为 `i`**：加解密两个方向都使用第 `i` 个像素的流（`kr,kg,kb`），
  加解密才互为逆操作；`R,G,B` 各消耗一次 PRNG，顺序固定。
- **Alpha 保留**：`dst` 的 alpha 直接取 `src & 0xFF000000`。注意解混淆时 `src = px[order[i]]`，
  所以 alpha 也来自被取回的那个像素，与混淆时一致。
- **密钥归一化**：`resolveKey` 内 `trim()`；上层直接把 `scKey` 输入框的原始文本传入 `transform`。
  Java `String.trim()` 与 JS `String.prototype.trim()` 对空白处理基本一致。
- **UTF-16 哈希**：`str.charAt(i)` 与 JS `charCodeAt(i)` 一样按 code unit 处理，
  非 BMP 字符（emoji）会拆成两个代理项分别参与哈希。

## 5. 与上层（面板 A）的集成

与 Hilbert 共用 `startBatch(enc)` 批处理管线，差异点：

| 项目 | Hilbert 曲线混淆 | 密钥混淆 |
|---|---|---|
| 算法开关 | `algoChips` 索引 0 | `algoChips` 索引 1 |
| 密钥输入框 | 隐藏 | 显示 `scKeyBlock`，`scKey` 原始文本传入 `transform` |
| 输出格式 | JPEG 或 PNG 可选 | **强制 PNG** |
| 格式锁定 | — | 切到密钥混淆时 `fmt.setSelected(1, false)`；用户点 JPEG 会被拒绝并提示「密钥混淆必须用 PNG 才能无损还原」 |
| 调用 | `Hilbert.transform(px, w, h, enc)` | `KeyedScramble.transform(px, w, h, enc, key)` |

`startBatch` 内部：

```text
decodeCapped(uri, maxPx)
  → getPixels → int[] px
  → KeyedScramble.transform(px, w, h, enc, key)
  → Bitmap.createBitmap → setPixels
  → Bitmaps.encode(PNG, 100)
  → Bitmaps.thumb(res, 640) → Item
```

- 批量中的每一张都使用同一个密钥字符串（同一批次从输入框读取一次）。
- 输出文件名 `cloaked_<w>x<h>_<ts>.png` / `restored_<w>x<h>_<ts>.png`，MIME `image/png`。
- 解混淆时密钥错误不会报错，只会得到一张无法辨认的噪声图——算法本身没有校验字段，这是原站设计的固有行为。
- 进度、失败隔离、取消/清理、`maxPixelsForScramble` 上限与 Hilbert 完全相同。

## 6. 边界条件与错误处理

| 场景 | 行为 |
|---|---|
| 密钥为 `null` / `""` / 全空白 | 使用 `default-key-v1` |
| 自定义密钥首尾有空白 | `trim()` 后参与哈希；仅空白差异的密钥等价 |
| Unicode / emoji 密钥 | UTF-16 code unit 哈希，与 JS 一致（见 `KeyedCheck`） |
| `n = 1` | `order = [0]`，仍消耗 3 次异或流，加解密仍可逆 |
| 解混淆密钥错误 | 不报错，输出无意义图像 |
| 输入图片尺寸 | 必须与混淆时完全一致，否则无法还原；由用户选择原图保证 |
| 输出 JPEG | UI 层禁止；核心 API 本身不限制像素数组来源 |
| 内存不足 | 上层捕获 `OutOfMemoryError` 并记「内存不足」，继续其余图片 |

## 7. 性能与内存

- 时间：FNV-1a `O(|key|)`；Fisher-Yates `O(n)`；异或循环 `O(n)`，每像素 3 次 `next()`。
- 空间：`px` + `order` + `out` 三个 `int[n]`，共约 12 字节/像素；`Rand` 仅一个 `int` 状态。
- 无递归、无额外装箱或对象分配（除 `order` / `out` 数组）。

## 8. 测试设计

[`test/com/yanying/cloak/test/KeyedCheck.java`](../../test/com/yanying/cloak/test/KeyedCheck.java)
内置页面原版 JS 计算好的基准向量，不依赖外部文件。覆盖：

- 三种密钥（默认、`spell key`、`自定义🔑`）的 `hashString("img-obf::v1::" + resolvedKey)` 哈希值；
- 三种密钥的混淆结果与 JS 逐像素一致（含 alpha 保留）；
- 解混淆还原原图（含 alpha）；
- 空密钥与 `default-key-v1` 等价、纯空白密钥按空处理；
- 其余边界断言（错误密钥行为、单像素等）。

修改算法常量、PRNG 或遍历顺序前，请先确认基准向量的来源 JS，并同步更新测试向量。
