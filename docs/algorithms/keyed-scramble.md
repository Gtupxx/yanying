# 密钥混淆：FNV-1a + mulberry32 置换与 RGB 异或流

- **来源**：变电站页面
- **实现**：[`KeyedScramble.java`](../../src/com/yanying/cloak/core/KeyedScramble.java)
- **密钥**：自定义口令；留空使用默认密钥 `default-key-v1`
- **互通性**：与原页面 JS 逐像素一致

## 1. 流程概览

```text
口令 ──trim──▶ 空则回落 default-key-v1
  │
  ├─ FNV-1a32("img-obf::v1::" + key) ──▶ seed
  │
  ├─ mulberry32(seed)      ──▶ Fisher-Yates 置换 order[0..n-1]
  └─ mulberry32(seed ^ 0x9E3779B9) ──▶ 每像素 3 字节的 RGB 异或流
```

最终：先把颜色与异或流按输入序号 `i` 异或，再按 `order[i]` 放置。
解混淆时反向取值、再异或同一位置 `i` 的流。

## 2. 密钥归一化与种子

- 口令先 `trim()`；空串或纯空白视为未填，使用 `default-key-v1`。
- 种子字符串为 `"img-obf::v1::" + 实际密钥`，按 **UTF-16 code unit** 做 FNV-1a 32 位哈希：

```text
h = 0x811C9DC5
for each code unit c in seedString:
    h = ((h ^ c) * 16777619) mod 2^32
seed = h
```

使用 `charAt(i)` 而不是 Unicode 码点，与 JS 的 `charCodeAt(i)` 行为一致
（例如 emoji 会作为两个代理项分别参与哈希）。

## 3. mulberry32 伪随机数

```text
state: uint32

next():
    state = (state + 0x6D2B79F5) mod 2^32
    t = state
    t = ((t ^ (t >>> 15)) * (t | 1)) mod 2^32
    t = (t ^ (t + ((t ^ (t >>> 7)) * (t | 61)) mod 2^32)) mod 2^32
    return ((t ^ (t >>> 14)) mod 2^32) / 2^32      // 区间 [0, 1)
```

Java 的 `int` 乘法天然按 2^32 回绕，等价于 JS 的 `Math.imul`；
除法使用 32 位无符号值转 `double`，避免符号位影响结果。

## 4. 生成像素置换 `order`

```text
order = [0, 1, ..., n-1]
rnd   = mulberry32(seed)
for i = n-1 down to 1:
    j = floor(rnd.next() * (i + 1))
    swap(order[i], order[j])
```

完成后 `order[i]` 表示「输入序号 `i` 的像素在输出中的位置」。
`n = w × h`。

## 5. 异或流与加解密

异或流使用**另一个**独立种子 `seed ^ 0x9E3779B9` 的 mulberry32：

```text
第 i 个像素（i = 0..n-1）：
    kr = floor(next() * 256)
    kg = floor(next() * 256)
    kb = floor(next() * 256)
```

每像素恰好消耗 3 次随机数，顺序固定为 **R、G、B**。Alpha 原样保留。

```text
混淆（encrypt = true）：
    for i in 0..n-1:
        dst = px[i] 的 RGB 分别与 (kr, kg, kb) 异或，Alpha 取 px[i]
        out[order[i]] = dst

解混淆（encrypt = false）：
    for i in 0..n-1:
        src = px[order[i]]
        out[i] = src 的 RGB 分别与 (kr, kg, kb) 异或，Alpha 取 srcAlpha
```

关键点：异或流的下标在加解密两个方向上都对应**置换前的输入序号 `i`**，
因此解混淆只需要同样的置换表并把顺序反向取回即可。

## 6. 使用与注意事项

- 密钥留空时双方都使用默认密钥，对方无需输入口令即可还原；
  填了自定义密钥则解混淆必须输入相同密钥（首尾空白会被忽略）。
- 置换 + 异或会让密文接近随机噪声，**必须输出无损 PNG**；
  JPEG 压缩会破坏像素值，解出来全是糊的。
- 该算法属于**轻量混淆**，不是密码学安全加密：密钥只影响 PRNG 种子，
  异或流可由密钥推导，拿到算法和图片的人可以离线尝试口令。

## 7. 验证

[`KeyedCheck.java`](../../test/com/yanying/cloak/test/KeyedCheck.java) 内置页面 JS 算出的基准向量，覆盖：
FNV-1a 哈希、空密钥 / 自定义密钥 / Unicode 密钥逐像素一致、往返还原、Alpha 保留。
