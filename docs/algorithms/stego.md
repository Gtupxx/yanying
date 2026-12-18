# 隐写藏图：PNG 低位嵌入 + SHA-256 流口令

- **来源**：鸭鸭图隐写（`yayatu.xialuoxi.xx.kg`）
- **实现**：[`Stego.java`](../../src/com/yanying/cloak/core/Stego.java)、[`StegoPipe.java`](../../src/com/yanying/cloak/core/StegoPipe.java)
- **密钥**：可选口令
- **互通性**：本 App 产出的隐写图可被原站解开，原站生成的隐写图也可在本 App 取出

## 1. 总体流程

**藏入**：源文件 → 组装容器（可选加密） → 转为比特流 → 按光栅顺序写入封面图每个像素 R/G/B 的最低 `bits` 位 → 输出 PNG。

**取出**：PNG 解码 → 依次尝试位深 1..8 读取低位流 → 校验长度 / 结构 / 口令 → 解密 → 还原为原始文件。

位深常用 2 / 6 / 8；取出时**无需手动选择位深**，会自动探测。

## 2. 容器格式

写入像素的比特流是「4 字节总长度前缀 + 容器体」，全部为大端：

| 字段 | 大小 | 说明 |
|---|---|---|
| `bodyLen` | 4 B | 容器体长度（头部 + 负载），**不含**这 4 字节本身 |
| `flag` | 1 B | `0` = 未加密；`1` = 有口令加密 |
| `verifier` | 32 B | 仅 `flag == 1`：口令校验器 |
| `salt` | 16 B | 仅 `flag == 1`：随机盐 |
| `extLen` | 1 B | 扩展名 UTF-8 字节数 |
| `ext` | `extLen` B | 文件扩展名，如 `txt`、`mp4.binpng` |
| `payloadLen` | 4 B | 负载长度 |
| `payload` | `payloadLen` B | 负载内容（加密时是密文） |

不含 4 字节长度前缀时，就对应 README 中描述的偏移：

```text
+0      1   flag        1 = 有密码
+1     32   verifier    SHA-256(password ‖ hex(salt))
+33    16   salt        随机
+1(+48) 1   extLen
+2(+48) f   ext         扩展名（UTF-8）
+2+f   4    payloadLen  大端 uint32
+6+f    n   payload     负载（有密码时是密文）
```

## 3. 口令与密钥流

`enc = password != null && !password.isEmpty()`。

### 3.1 校验器

```text
salt     = 16 字节随机数（SecureRandom）
verifier = SHA-256( UTF8( password + hex(salt) ) )
```

其中 `hex(salt)` 是 32 位小写十六进制字符串。注意是把口令字符串与十六进制串**拼接后再整体 UTF-8 编码**。

取出时先重算 `SHA-256(UTF8(password + hex(salt)))` 与 `verifier` 比较；
不一致直接报「密码错误」，不必解密整张图。

### 3.2 密钥流（SHA-256 当 CTR 用）

```text
prefix = UTF8( password + hex(salt) )
K = 空字节串
for counter = 0, 1, 2, ...:
    K += SHA-256( prefix + ASCII(十进制 counter，无补零) )
密文[i] = 明文[i] XOR K[i]
```

即每个 32 字节块为 `SHA-256(prefix || "0")`、`SHA-256(prefix || "1")`……
按顺序拼接后与负载逐字节异或。无口令时负载以明文存放。

> 注意：这不是标准 AES-CTR，而是把 SHA-256 直接当流密码使用；原站实现如此，为保持互通而保留。

## 4. 像素写入规则

- **遍历顺序**：逐行 `y = 0..h-1`，行内 `x = 0..w-1`；每个像素内按 **R → G → B** 三个通道依次写入。
- **写入方式**：每个通道取比特流接下来的 `bits` 位（**MSB 优先**，跨字节连续），替换该通道颜色的最低 `bits` 位；高位保持不变。
- **Alpha**：不参与写入。
- **保留区**：左上角 `resW = floor(w × 0.4)`、`resH = floor(h × 0.08)` 的矩形区域完全跳过，一个比特都不写（与原站一致）。
  对 `y < resH` 的行，只从 `x = resW` 开始写。
- **结尾补齐**：比特流写完后，最后一个通道中不足 `bits` 位的高位部分补 0；之后的所有像素保持封面原值。

## 5. 容量与画布自动放大

设可用像素数（扣除保留区）：

```text
usablePixels(w, h) = w·h − floor(0.4·w)·floor(0.08·h)
可用比特数          = usablePixels · 3 · bits
可用字节数          = floor(可用比特数 / 8)
```

- 容器需要 `4 + bodyLen` 字节的比特流空间（4 字节总长度前缀 + 容器体）。
- `Stego.maxPayload(w, h, bits) = floor(usablePixels·3·bits / 8) − 4`，供 UI 估算容量。
- 给定容器体长度 `containerLen` 与位深 `bits`，原站 `GA()` 对应的自动画布边长：

```text
needBits  = 32 + containerLen × 8
px        = ceil( needBits / (3 × bits) )
usable    = 1 − 0.4 × 0.08 = 0.968
side      = max( 64, ceil( sqrt( px / usable ) ) )
```

即封面装不下时按正方形画布放大（边长最小 64），再等比重采样原封面。
App 在实现中还会按 `maxPayload` 实际复检并在需要时继续放大约 2%，避免取整误差导致尾部被截断。

## 6. 取出与自动识别

1. 从位深 `1` 到 `8` 依次尝试（常用 `2/6/8`，多探几档以兼容原站的任意位深）。
2. 先读 32 位得到 `bodyLen`，要求 `bodyLen > 0` 且不超过容量与 1.5 GiB 上限。
3. 解析头部：读取 `flag`、可选 `verifier/salt`、`extLen`、`ext`、`payloadLen`；
   要求 `headerSize + payloadLen == bodyLen`、扩展名字符仅限 `[A-Za-z0-9._-]`。
4. 加密容器还需要口令并通过 `verifier` 校验。若全部通过则当前位深即正确位深；
   否则换下一个位深，全部失败则报「没有找到隐藏数据」。
5. 解出负载后如果扩展名以 `.binpng` 结尾，再做一次视频拆壳（见下节）。

因为结构校验比较严格（长度自洽 + 扩展名字符集 + 容量上限 + 可选口令校验器），
随机图片被误判为隐写图的概率极低，但理论上并非为零。

## 7. 视频 `.binpng` 包装

原站藏视频时并不是直接把视频字节放进隐写容器，而是先做了一层包装：

1. 把视频字节当作 RGB 像素的连续字节流写进一张 PNG（每像素 3 字节 R/G/B，末尾不足补 0）。
2. 隐写容器里记录的扩展名是 `mp4.binpng`（即 `<真实扩展名>.binpng`）。
3. 取出时若发现扩展名以 `.binpng` 结尾，就解码内层 PNG，按行把 R/G/B 字节顺序拼回原始文件，并去掉尾部补的 0，还原成真实扩展名（如 `mp4`）。

## 8. 流式与大文件实现

LSB 读取本身就是严格的光栅顺序，因此「像素低位 ⇄ 容器字节流」可以完全流式转换：

- [`StegoPipe.java`](../../src/com/yanying/cloak/core/StegoPipe.java)：按行喂入像素，逐字节产出容器流；
  头部一解析完就校验（含口令 `verifier`），密码错误无需解码完整张图。
- [`Stego.java`](../../src/com/yanying/cloak/core/Stego.java)：除传统 `int[]` 版本外，
  还提供直接内存（`ByteBuffer`）版本的容器构建、嵌入与提取（`buildNative` / `seal` / `embedNative` / `embedBuf` / `extractBuf`），
  避免大画布把 Java 堆撑爆；`StegoPipe.Writer` 则可以在生成 PNG 行的同时写入低位。
- 负载上限 `MAX_PAYLOAD = 1536 MiB (1.5 GiB)`，受 PNG 单块 2 GB 与画布边长约束。

## 9. 已知限制与安全提示

- **极度怕转码**：任何 JPEG 重压缩、截图、聊天软件二次压缩都会破坏最低位，务必以 PNG 原图传递。
- 口令校验器 `SHA-256(pw ‖ hex(salt))` 存在图里，弱口令可离线暴破。
- 没有口令时负载明文存放，仅能防「看不懂标题」的人。
- 无认证加密（无 MAC），结构校验只保证不明显损坏；攻击者可在不解密的情况下翻转密文比特或尾部截断（截断会被长度校验发现）。
- 取出时依赖长度字段合理性判断，理论上有极小概率误判随机图。

## 10. 验证

- [`CrossCheck.java`](../../test/com/yanying/cloak/test/CrossCheck.java)：解析原版 JS 生成的密码 / 无密码容器、从 2/6/8 位隐写图提取、嵌入结果与 JS 逐像素一致、错误文案与容量公式。
- [`PipeCheck.java`](../../test/com/yanying/cloak/test/PipeCheck.java)、[`PngCheck.java`](../../test/com/yanying/cloak/test/PngCheck.java)、[`BufEquiv.java`](../../test/com/yanying/cloak/test/BufEquiv.java)：流式引擎、PNG 编解码器、直接内存版本与传统版本的逐字节等价性。
- [`VideoCheck.java`](../../test/com/yanying/cloak/test/VideoCheck.java)：视频包装全链路（内层 PNG → 藏入 → 取出 → 拆壳）。
- [`WebCheck.java`](../../test/com/yanying/cloak/test/WebCheck.java)：对原版 JS 生成的隐写图做命令行解码验证。
