# 详细设计：隐写藏图（LSB Stego）

- **源码**：
  - [`core/Stego.java`](../../src/com/yanying/cloak/core/Stego.java)
  - [`core/StegoPipe.java`](../../src/com/yanying/cloak/core/StegoPipe.java)
  - [`io/Png.java`](../../src/com/yanying/cloak/io/Png.java)、[`io/PngReader.java`](../../src/com/yanying/cloak/io/PngReader.java)
  - [`MainActivity.java`](../../src/com/yanying/cloak/MainActivity.java)（面板 C「隐写」）
- **格式与算法说明**：[`docs/algorithms/stego.md`](../algorithms/stego.md)

## 1. 设计目标

1. **与原站字节级互通**：容器格式、口令校验、SHA-256 密钥流、位深写入顺序与保留区都保持一致。
2. **大文件可用**：支持最高 1.5 GiB 负载；藏入/取出优先走**逐行流式**路径，内存与图片尺寸无关。
3. **PNG 自给自足**：自写流式 PNG 编码器与解码器，避免整张 Bitmap 占数百 MB 堆内存。
4. **兼容旧路径**：对非「8 位非隔行 RGB/RGBA」的 PNG 或非 PNG 图片，回退到 `BitmapFactory` + `int[]`/直接内存实现。
5. **核心算法零 Android 依赖**：`Stego` / `StegoPipe` 可在桌面 JVM 验证。

## 2. 模块分工

| 模块 | 职责 |
|---|---|
| `Stego` | 常量；内存版容器 `build/parse`；容量/尺寸公式；密钥流（急切版）；直接内存容器 `allocContainer/seal/buildNative`；`int[]` 比特读写 `embed/extract`；直接内存比特读写 `embedNative/embedBuf/extractBuf` |
| `StegoPipe` | 逐行流式引擎：`Header`、`buildHeader`、`Ctr`、`Reader`（像素行 → 容器字节流）、`Writer`（头部/负载 → 像素行低位） |
| `Png` | 流式 PNG 编码：`encodeToFile`（直接内存像素缓冲）、`encodeRows`（逐行回调）、`encode`（测试用内存流）、`thumb` |
| `PngReader` | 流式 PNG 解码：`readInfo`、`decode(in, info, RowSink)`，逐行回调、无反锯齿支持但覆盖 8 位 RGB/RGBA 非隔行 |
| `MainActivity` | 面板 C 状态机、容量提示、画布尺寸计算、通道顺序探测、藏入/取出两条路径编排、`.binpng` 拆壳、结果预览与保存分享 |

## 3. 常量与数据结构

### 3.1 `Stego` 常量

| 常量 | 值 | 说明 |
|---|---|---|
| `BITS` | `{2, 6, 8}` | UI 可选位深（取出时会额外探测 1..8） |
| `RES_W` / `RES_H` | `0.4` / `0.08` | 左上角保留区比例 |
| `MAX_PAYLOAD` | `1536 * 1024 * 1024`（1.5 GiB） | 单文件负载上限 |

### 3.2 `Stego` 嵌套类型

| 类型 | 字段 / 方法 | 说明 |
|---|---|---|
| `Decoded` | `byte[] data`、`int len`、`String ext` | `parse` 的结果；负载已平移到 `data[0..len)`（零拷贝，`data` 可能更长） |
| `StegoException` | `extends Exception` | 带中文提示的失败原因 |

### 3.3 `StegoPipe` 关键字段

`Header`（`Reader` 解析 / `Writer` 构造共用）：

| 字段 | 说明 |
|---|---|
| `enc` | 是否加密（`flag == 1`） |
| `verifier[32]` / `salt[16]` | `enc` 时非空 |
| `ext` | 扩展名（允许 `.`、`_`、`-`） |
| `payloadLen` | 负载长度 |
| `headerSize` | 不含 4 字节长度前缀：`1 + (enc ? 48 : 0) + 1 + extLen + 4` |
| `containerLen()` | `4 + headerSize + payloadLen` |

`StegoPipe.MAX_HDR = 320`（`1 + 32 + 16 + 1 + 255 + 4` 的理论上限）。

### 3.4 比特流与字节流的边界

同一个隐写容器在 API 中有两种表示，转换时需特别注意：

| 表示 | 结果 / 入参 | 说明 |
|---|---|---|
| **容器体（body）** | `Stego.build()` 返回；`Stego.parse()` 接收；`Stego.embed` / `embedBuf` 接收 | 从 `flag` 开始，**不含** 4 字节长度前缀 |
| **完整容器（带前缀）** | `allocContainer` / `buildNative` 返回的 `ByteBuffer`；`embedNative` 接收 | `[0..4)` 为 `u32be bodyLen`，随后是容器体 |
| **像素比特流** | 实际写入 PNG 的文件字节 | `u32be bodyLen ‖ 容器体`，共 `4 + bodyLen` 字节 |

`StegoPipe.Reader` 产出的也是容器体字节流（长度前缀在内部消费），并校验 `headerSize + payloadLen == bodyLen`。

## 4. 容器构建与解析（内存版）

### 4.1 `build(payload, ext, password)`

```text
enc = password != null && !password.isEmpty()
extBytes = UTF-8(ext); extBytes.length > 255 →「扩展名过长」
如果 enc：
    salt = 16 字节 SecureRandom
    verifier = SHA-256( UTF8(password + hex(salt)) )
输出布局（默认值 0）：
    [flag=enc?1:0] [verifier 32] [salt 16] (仅 enc)
    [extLen] [ext] [u32be payload.length] [payload 或 payload XOR keystream]
```

### 4.2 `parse(c, password)`

```text
按顺序解析 flag、可选 verifier/salt、extLen、ext、u32 payloadLen
if payloadLen <= 0 || payloadLen > MAX_PAYLOAD + 4096 || p + payloadLen > c.length
    →「有效载荷损坏或长度无效」
if p > 0: System.arraycopy(c, p, c, 0, payloadLen)   // 原地前移，避免复制几百 MB
if enc:
    缺密码 →「需要密码」
    重算 verifier，MessageDigest.isEqual 比较，不匹配 →「密码错误」
    逐块生成密钥流并原地 XOR c[0..payloadLen)
return Decoded(c, payloadLen, ext)
```

`4096` 是给容器头部留的余量：长度字段记录的是负载 + 头部，满载文件的负载可能贴近上限。

## 5. 密钥流与口令校验

```text
hex(salt) = 32 位小写十六进制
prefix    = UTF8(password + hex(salt))

第 c 块（c = 0,1,2,…，ASCII 十进制无补零）：
    K_c = SHA-256(prefix ‖ ASCII(c))
密钥流 = K_0 ‖ K_1 ‖ K_2 ‖ …
明文[i] = 密文[i] XOR 密钥流[i]
```

两套实现必须完全一致：

| 实现 | 位置 | 特点 |
|---|---|---|
| 急切版 `Stego.keystream(password, salt, len)` | `Stego` | 一次性生成 `len` 字节数组，供 `build` / `parse` 内存路径使用 |
| 流式版 `StegoPipe.Ctr` | `StegoPipe` | 持有 `MessageDigest`、`prefix`、`block[32]`、`long counter`、`pos`；`next()` 在 `pos == 32` 时重算下一块，按字节返回 |

- 校验器计算：`SHA-256(UTF8(password + hex(salt)))`，与密钥流第二块无关。
- 比较使用 `MessageDigest.isEqual`（常量时间），避免时序差异。

## 6. 容量与画布尺寸

```text
capacityPixels(w, h) = w*h − floor(0.4*w) * floor(0.08*h)

maxPayload(w, h, bits) = floor(capacityPixels * 3 * bits / 8) − 4
```

- `autoSize(containerLen, bits)`（与原站 `GA()` 对应，`containerLen` 为容器体长度）：

```text
needBits = 32 + containerLen * 8
px       = ceil(needBits / (3 * bits))
usable   = 1 − 0.4 * 0.08 = 0.968
side     = max(64, ceil(sqrt(px / usable)))
```

- 端点偏移：`payloadOffset(ext, enc) = 4 + 1 + (enc ? 48 : 0) + 1 + len(ext) + 4`。

## 7. 比特写入 / 读取

### 7.1 `int[]` 版本：`embed` / `extract`

```text
embed(px, w, h, body, bits):
    比特流 = u32be(body.length) ‖ body
    total  = 32 + body.length * 8（long，防溢出）
    遍历 y=0..h-1, x=0..w-1（按线性下标 i = y*w+x）
        若 x < resW 且 y < resH：跳过
        对 R,G,B 三个通道：
            从位累加器 acc 取 bits 位（MSB 优先，不足时补 0 字节）
            通道新值 = (旧值 & ~bitSel) | bits
            累加器状态：acc(long)、cnt(int)、srcPos(int)
    写满 total 位后结束；Alpha 位保持不变
```

- 最后一个通道若位流已不足 `bits` 位，由补 0 机制自然完成低位零填充。
- 写入完成后重建 ARGB：`(p0 & 0xFF000000) | (r << 16) | (g << 8) | b`。

```text
extract(px, w, h, bits):
    同顺序遍历，跳过保留区，把每个通道低 bits 位拼成字节流
    前 32 位 → len；无效（<=0、> MAX_PAYLOAD+4096、> 可用字节数）→ return null
    继续收集直到读满 len 字节 → 返回容器体 byte[]
    图像读到头仍未读满 → return null
```

容量上限校验：

```text
cap = capacityPixels(w, h) * 3 * bits / 8
len <= 0 || len > MAX_PAYLOAD + 4096 || len > cap  → 无效
```

### 7.2 直接内存版本

| API | 像素输入 | 容器输入 | 说明 |
|---|---|---|---|
| `embedNative(ByteBuffer c, ByteBuffer px, w, h, bits, rOff, gOff, bOff)` | 直接内存 4 字节/像素 | **带 4 字节前缀的完整容器** | 写入从 `c[0]` 开始；`total = c.capacity() * 8L`（必须用 `long`：256 MB × 8 会溢出 `int`） |
| `embedBuf(ByteBuffer buf, w, h, byte[] body, bits, rOff, gOff, bOff)` | 同上 | 容器体（无前缀） | 内部补 4 字节前缀；`total = 32 + body.length * 8` |
| `extractBuf(ByteBuffer buf, w, h, bits, rOff, gOff, bOff)` | 同上 | 输出容器体 `byte[]` | 与 `extract` 相同的结构校验 |

`rOff/gOff/bOff` 由 `MainActivity.probeChannelOrder()` / `probeChannelOffsets()` 探测得到：
平台 `ARGB_8888` 在原生内存中可能是 RGBA/BGRA 等排列。探测方法：用 `getPixel()` 的已知颜色对照缓冲中的 4 字节，枚举 6 种 RGB 排列并跳过半透明（预乘）样本，找不到时默认 `{0,1,2}`。

### 7.3 直接内存容器构建

```text
allocContainer(payloadLen, ext, enc):
    bodyLen = 1 + (enc ? 48 : 0) + 1 + extLen + 4 + payloadLen
    buf = ByteBuffer.allocateDirect(4 + bodyLen).order(BIG_ENDIAN)
    buf.putInt(0, bodyLen)
    返回 buf（负载区域由调用方用 Streams.copyInto 写入 payloadOffset 处）

seal(buf, payloadLen, ext, password):
    从偏移 4 开始写 flag、可选 verifier/salt、extLen、ext、payloadLen
    若加密：按 32 字节块生成 SHA-256 密钥流，直接在 buf 上 XOR 负载
```

与内存版相比，`seal` 不分配整份 `keystream` 数组，适合几百 MB 负载。

## 8. 流式引擎 `StegoPipe`

### 8.1 为什么可以流式

LSB 读取/写入严格按光栅顺序（逐行、逐像素、每像素 R→G→B），与容器字节流顺序一一对应；
因此不需要整张图，只需要当前行。

### 8.2 `Reader`（取出）

构造：`Reader(w, h, bits, rOff, gOff, bOff, password, out)`；`out` 为负载输出流。

状态机：

```text
feedRow(y, row, off, stride):
    y < resH：跳过 x < resW，其余像素按 R,G,B 取低位
    y >= resH：全部像素
    每个通道：acc = (acc << bits) | (row[o] & bitSel); cnt += bits
        while cnt >= 8: 取高位字节 emit(b)

emit(b):
    阶段 0（长度前缀）：收满 4 字节 → total = u32be
        校验 total <= 0、total > cap(=capacityPixels*3*bits/8)、total > MAX+4096
        失败：fail="长度无效"，finished = true
    阶段 1（头部）：逐字节填 hdrBuf，每次追加后尝试 tryParseHeader()
        hdrFill >= MAX_HDR(320) → fail="头部过长"
        tryParseHeader 成功 → header 就绪，重置负载计数；len==0 → finished
    阶段 2（负载）：若 enc 则 b ^= ctr.next()；out.write(b)；payloadWritten++
        payloadWritten >= payloadLen → finished = true
```

`tryParseHeader()` 的校验顺序：

1. 读 `flag`（`== 1` 为加密），加密需要至少 49 字节（1 + 32 + 16）。
2. 读 `extLen`，`> 200` → `fail="扩展名异常"`；等待足够的 `ext + 4` 字节。
3. 解析 `verifier`、`salt`、`ext`、`payloadLen`；计算 `hdrSize`。
4. **决定性校验**：`hdrSize + payloadLen != total` → `fail="结构不自洽"`；`payloadLen > MAX+4096` → `"长度超限"`。
5. 扩展名字符仅允许 `[A-Za-z0-9._-]`，否则 `"扩展名异常"`（允许 `.` 是为了兼容 `mp4.binpng`）。
6. 加密容器：无口令输入 → `fail="需要密码"`；`SHA-256(password+hex(salt)) != verifier` → `fail="密码错误"`；成功则初始化 `Ctr`。

对外状态查询：`header()`、`fail()`、`finished()`、`payloadWritten()`。
`feedRow` 返回 `false` 表示调用方应停止后续行解码。

### 8.3 `Writer`（藏入）

构造：`Writer(w, h, bits, rOff, gOff, bOff, header, payloadLen, payload, password, salt)`。

状态：`remaining`（待产出字节数，含 4 字节前缀）、`state`（0=长度，1=头部，2=负载）、`idx`、位累加器 `acc/curBits`、`Ctr ctr`（有密码时）。

```text
nextByte():
    remaining <= 0 → 0（位流末尾补零）
    remaining--
    state 0：输出 bodyLen = header.length + payloadLen 的第 idx 个字节（大端，4 字节后转 state 1）
    state 1：输出 header[idx++]；到头转 state 2
    state 2：payload.read()（EOF 视为 0）；若加密则 XOR ctr.next()

takeBits():  # MSB 优先
    while curBits < bits: acc = (acc << 8) | nextByte(); curBits += 8
    return (acc >> (curBits - bits)) & bitSel

fillRow(y, row, stride):
    y < resH：跳过 x < resW；其余同
    每像素 R,G,B：if bitsLeft() <= 0 停止；v = takeBits()
        row[o] = (row[o] & ~bitSel) | v      // 高位保持封面原值

bitsLeft() = remaining * 8 + curBits    # 已进入累加器但还没写进通道的位也要算上
done()     = bitsLeft() <= 0
```

`Writer` 约定：调用方先把该行封面颜色填进 `row`（4 字节 RGBA），再调用 `fillRow` 只改低位；
`Png.encodeRows` 的回调中正好可以完成「填封面 → `writer.fillRow` → 采样缩略图」。

## 9. 自写 PNG 编解码器

### 9.1 `Png`

| 方法 | 输出目标 | 行为 |
|---|---|---|
| `encodeToFile(px, w, h, rOff, gOff, bOff, alphaOff, file)` | 文件 | `RandomAccessFile` 流式写：签名 + IHDR（8 位、colorType=6 RGBA、非隔行）+ 单个 IDAT（长度先占位、边压缩边写、最后 seek 回填长度）+ CRC32 + IEND |
| `encodeRows(w, h, RowSource, file)` | 文件 | 同上，但每行由 `RowSource.row(y, rgba)` 现填；使用 filter 0 |
| `encode(px, w, h, ..., OutputStream)` | 内存流 | 测试/小图用，单 IDAT 写入 `ByteArrayOutputStream` |
| `thumb(px, w, h, ..., max)` | `Bitmap` | 按步长最近邻采样生成缩略图，不经过大 Bitmap |

- 压缩：`java.util.zip.Deflater` 默认压缩级别，64 KiB 缓冲；滤波字节固定为 0（不滤波，适合噪声图）。
- 内存：`encodeRows` 仅持有 `rgba[w*4]`、`row[1+w*4]`、64 KiB 压缩缓冲与调用方的行状态。
- 为什么不用 `Bitmap.compress`：需要先有整张 Bitmap（4 B/像素），且输出 `byte[]` 会再占一份数百 MB。

### 9.2 `PngReader`

- `readInfo(in)`：校验 PNG 签名，解析 IHDR；`supported = width>0 && height>0 && bitDepth==8 && channels>0 && interlace==0`；
  仅支持 `colorType 2 (RGB)` 与 `6 (RGBA)`；`why()` 返回不支持原因。
- `decode(in, info, RowSink)`：
  1. 跳过签名与 IHDR；
  2. 循环读取块（`IDAT` 喂给 `Inflater`，其它块跳过并跳过 CRC；遇 `IEND` 或 EOF 结束）；
  3. 凑满一行（filter 字节 + stride 字节）后 `unfilter`（支持 0~4 型滤波，含 Paeth），
     回调 `sink.row(y, cur, 1, ch)`；
  4. 回调返回 `false` 立即停止解码（用于只读前 64 行定位位深）。
- 只支持 8 位非隔行 RGB/RGBA，因为这正是 canvas 导出与本 App 产出的格式；其它格式回退 `BitmapFactory`。

## 10. 上层藏入流程（面板 C，`dirB = 0`）

### 10.1 入口与分流

```text
onStegoAction() → dirB 选中「加密并隐藏」→ startHide()
  password = pw.trim()
  bits     = BITS[bitsChips 选中项]          // 2 / 6 / 8
  ext      = Streams.ext(payloadName)        // 如 txt、mp4
  worker：
      if (doHideStream(password, bits, ext)) return;   // 流式路径（文件大小已知）
      否则走内存/直接内存路径（大小未知或 0 字节）
```

### 10.2 流式藏入 `doHideStream`

```text
1. declared = Streams.size(payloadUri)；<= 0 → 返回 false 交给回退路径
2. limitBytes = maxPayloadByMemory(bits)
     = min( byPng=1700 MiB,
            30000² × 3×bits / 8  (边长上限 30000),
            Stego.MAX_PAYLOAD=1.5 GiB )
   declared > limitBytes →「文件太大：按 X 位最多约 Y，可以试试更高的位深」
3. header = StegoPipe.buildHeader(ext, declared, password, saltBox)
   containerLen = 4 + header.length + declared
4. 磁盘空间：cache 目录可用空间 < containerLen × 1.3 →「存储空间不足：这次需要约…」
5. 封面：
     coverUri != null → Bitmaps.decodeCapped(..., 4_000_000L)
     否则 → Bitmaps.defaultCover(this)（内置 1024²）
6. 画布尺寸：
   if (Stego.maxPayload(w0,h0,bits) < containerLen):
       f = sqrt((containerLen + 64) / max(1, maxPayload(w0,h0,bits)))
       w0 = ceil(w0*f), h0 = ceil(h0*f)
       while (maxPayload(w0,h0,bits) < containerLen && guard++ < 60):
           w0 = ceil(w0*1.02)+1; h0 = ceil(h0*1.02)+1
   W,H = w0,h0
7. cover.getPixels → int[] src；cover.recycle()
   缩略图采样步长 step = max(1, max(W,H)/900)，分配 thumbPx[tw*th]
8. 打开负载输入流：BufferedInputStream(openInputStream, 64 KiB)
   （注释记录：不加缓冲时每读 1 字节一次系统调用，256 MB 多花约 75 秒）
9. writer = new StegoPipe.Writer(W, H, bits, 0, 1, 2, header, declared, pin,
                                  enc ? password : null, enc ? salt : null)
10. Png.encodeRows(W, H, (y, rgba) -> {
        sy = y * chh / H  （最近邻缩放）
        for x=0..W-1: rgba[x*4..+3] = cover 像素的 R,G,B,0xFF
        writer.fillRow(y, rgba, 4)
        if (y % step == 0) 采样一行缩略图像素
        if (y % 100 == 0) tick(45 + 40*y/H, "生成 PNG", ...)
        if (y % 1000 == 0) 记录吞吐日志
    }, outFile)
11. 异常：删除半成品文件后抛出
12. writer.done() == false → 删除文件 →「画布容量不足，数据没写完」
13. preview = Bitmap.createBitmap(tw, th)；ui.post 更新结果卡：
    pvResult 显示预览图，标题「已经藏好」，
    信息 = W × H · 输出大小 · 藏着 大小 · bits bit · 已加密/未加密
    结果文件 outFile（cache/share/yanying_<ts>.png），MIME image/png
```

### 10.3 回退路径 `startHide`（大小未知 / 0 字节）

用于 `Streams.size` 无法给出正值的输入（部分云端/特殊 URI）或流式条件不满足时：

```text
1. declared = Streams.size(payloadUri)
   - declared > 0：allocContainer(declared, ext, enc) + Streams.copyInto(..., payloadOffset)
                    + seal(...)（直接内存，副本仅一份）
   - declared <= 0：Streams.readAll → 长度 0 抛「文件是空的」→ buildNative(payload, ext, password)
2. cover = coverUri ? decodeFull : defaultCover
3. 画布尺寸同流式路径（按 maxPayload 校验并放大）
4. 通道探测：probeChannelOrder() → ch[0..2]；alphaOff = 6 - r - g - b
5. 直接内存像素缓冲 px = allocateDirect(w*h*4)，按最近邻把封面坐标写入 ch 对应偏移，alpha=0xFF
6. Stego.embedNative(container, px, w, h, bits, ch[0], ch[1], ch[2])
7. Png.encodeToFile(px, w, h, ch[0], ch[1], ch[2], alphaOff, outFile)
8. Png.thumb(px, w, h, ..., 900) 生成结果预览
9. 结果卡信息同上
```

## 11. 上层取出流程（面板 C，`dirB = 1`）

### 11.1 路径选择

```text
startReveal()
  → revealStream(password)
      打开输入流 → PngReader.readInfo
      不支持（非 PNG / 8 位非隔行 RGB/RGBA 之外）→ 返回 false
      支持 → worker 执行 doRevealStream()，返回 true
  否则 worker 执行回退路径（Bitmap + 直接内存）
```

### 11.2 流式取出 `doRevealStream`

```text
1. 定位位深（只解前 64 行）：
   bandRows = min(h, 64)
   band = new byte[bandRows * w * ch]
   打开输入流，用 PngReader.decode 把前 bandRows 行拷进 band，回调在 y >= bandRows 时 return false
   （PNG 字节顺序固定 R,G,B[,A]，所以通道偏移直接是 0,1,2，无需探测平台顺序）
2. 位深探测：
   for b = 1..8:
       r = new StegoPipe.Reader(w, h, b, 0, 1, 2, password, nullOut)
       用 band 的前 gotRows 行 feedRow 直到 r.finished()
       if r.header() != null → foundBits = b, foundHdr = r.header()，停止
       else 若 fail 含「密码」→ 记住 pwdFail（优先报给用户）
   未找到 → 抛 pwdFail 或「没有找到隐藏数据」
3. 全量解码：
   重新打开输入流，new StegoPipe.Reader(w, h, foundBits, 0,1,2, password, os)
   os = BufferedOutputStream(File(cache/share/yanying_<ts>.<foundExt>))
   PngReader.decode 回调：
       if finished → return false（停止）
       tick 每 100 行更新进度（45% → 80%）
       return reader.feedRow(y, row, off, c) && !reader.finished()
   完成后校验 reader.finished() && payloadWritten == foundHdr.payloadLen，
   否则删除输出文件并抛「数据不完整，可能图片被改动过」
4. .binpng 拆壳（若 ext 以 .binpng 结尾）：
   inner = ext 去掉 ".binpng"
   unwrapBinPngToFile(target, out2)：PngReader 解码内层 PNG，逐行把 RGB 三字节拼回文件，
       最后用 RandomAccessFile 从尾部向前找最后一个非零字节并 setLength(last+1)（去掉补零）
   成功则删除中间文件，切换 realTarget/realExt；失败 →「视频包装无法还原」
5. 结果预览：
   mime = Streams.mimeOf(realExt)
   isVideoExt → Bitmaps.videoFrame(900) + videoDuration
   图片 → Bitmaps.thumbFromPng(CacheProvider.uriFor(realTarget), 900)
6. ui.post：setBusy(null)、refreshAll()、setOut(null, fOut, rfname, mime)、
   视频设 videoFile；结果卡信息 = 画布 W×H · 扩展名 · 实际大小 · bits 位 · 已解密/未加密
```

### 11.3 回退路径（非流式）

```text
Bitmap b = Bitmaps.decodeFull(uri)
ByteBuffer px = allocateDirect(w*h*4); b.copyPixelsToBuffer(px)
ch = probeChannelOffsets(b, px); b.recycle()
for bits = 1..8:
    c = Stego.extractBuf(px, w, h, bits, ch[0], ch[1], ch[2])
    if c == null: continue
    try dec = Stego.parse(c, password); break
    catch StegoException e: lastErr = e
dec == null → 抛 lastErr 或「没有找到隐藏数据」
若 ext 以 .binpng 结尾：内存版 unwrapBinPng（BitmapFactory 解码 → RGB 顺序拼 byte[] → 去尾部 0）
isVideo → 写缓存文件 + videoFrame/videoDuration
outLen > 32 MiB → 溢出到缓存文件，避免长期占堆
ui.post：setOut(小结果 bytes 或文件) + 结果卡
```

## 12. 通道顺序与 `.binpng`

- **通道顺序**：仅在非流式/回退路径和 `Png` 编码需要处理原生 `ByteBuffer` 时才需要探测；
  PNG 文件自身的字节序固定为 R,G,B[,A]。探测失败回退 `{0,1,2}`。
- **`.binpng`**：原站藏视频时先在隐写容器里放一个「PNG 文件」，其 RGB 字节顺序拼接即视频原始字节（尾部补 0）；
  隐写扩展名记录为如 `mp4.binpng`。取出时两条路径都会拆壳并删除尾部补零，得到真实扩展名（`mp4`）。

## 13. 错误提示与边界处理

| 来源 | 提示 / 行为 |
|---|---|
| `Stego.build` | 扩展名过长 |
| `Stego.parse` | 文件头损坏 / 有效载荷损坏或长度无效 / 需要密码 / 密码错误 |
| `StegoPipe.Reader` | 长度无效 / 头部过长 / 扩展名异常 / 结构不自洽 / 长度超限 / 需要密码 / 密码错误 |
| `MainActivity` | 没有找到隐藏数据 / 数据不完整，可能图片被改动过 / 视频包装无法还原 / 图片太大，内存不足 |
| 容量 | 文件太大：按 X 位最多约 Y，可以试试更高的位深 |
| 磁盘 | 存储空间不足：这次需要约 X，当前只剩 Y |
| 流式写盘结束 | 画布容量不足，数据没写完（删除半成品文件） |
| 空文件（回退路径） | 文件是空的 |
| 失败清理 | 任何写入异常都会删除半成品文件；`onStop/onDestroy/onTrimMemory` 清缓存 |

## 14. 性能与内存策略

| 路径 | 内存占用 | 说明 |
|---|---|---|
| 流式藏入（`doHideStream`） | 几行缓冲 + 封面 `int[]` + 缩略图 | 只在 Java 堆中持有封面像素（≤ 400 万像素）与一行 RGBA；输出边压缩边落盘 |
| 流式取出（`doRevealStream`） | 前 64 行 band（W×ch×64）+ 一行缓冲 | 与图片/负载大小基本无关 |
| 回退藏入（`startHide`） | 直接内存容器 + 直接内存像素 + 一行缓冲 | Java 堆只留负载；直接内存按像素 4B + 容器 1× |
| 回退取出 | 直接内存像素缓冲 + 解出的负载 | > 32 MiB 结果写盘 |

时间热点：

- LSB 位读写是纯 CPU 循环，`Png` 的 Deflater 压缩噪声图是主要耗时；
- 流式路径每 100 行回调一次进度、每 1000 行写吞吐日志（logcat tag `yanying` + `externalFilesDir/timing.txt`）。

## 15. 测试设计

| 测试 | 覆盖点 |
|---|---|
| [`CrossCheck.java`](../../test/com/yanying/cloak/test/CrossCheck.java) | 解析 JS 生成的密码/无密码容器；错密码/缺密码文案；从 JS 的 2/6/8 bit 隐写图提取；错误位深不误命中；Java 嵌入结果与 JS 逐像素一致且可自往返；容器头部布局长度；无密码时 payload 明文；`autoSize` 与 `GA` 一致 |
| [`PipeCheck.java`](../../test/com/yanying/cloak/test/PipeCheck.java) | 流式 `Writer → Png → PngReader → Reader` 往返（bits × 密码组合）；旧路径生成 PNG → 流式 `Reader` 解出 |
| [`PngCheck.java`](../../test/com/yanying/cloak/test/PngCheck.java) | `buildNative == build`（固定前缀比较）；`embedNative == embed`；`extractBuf` 往返；PNG 签名/IEND、`encodeToFile` 产出有效文件 |
| [`BufEquiv.java`](../../test/com/yanying/cloak/test/BufEquiv.java) | 直接内存 `embedBuf/extractBuf` 与传统 `int[]` 版本在 2/6/8 bit 下逐字节一致 |
| [`VideoCheck.java`](../../test/com/yanying/cloak/test/VideoCheck.java) | 内层视频包装生成与拆包还原；流式藏入/取出（bits × 密码矩阵）；错误密码被拒 |
| [`WebCheck.java`](../../test/com/yanying/cloak/test/WebCheck.java) | 命令行解码由原版 JS 生成的隐写图（支持位深自动探测与可选密码） |

改动容器布局、位写入顺序、保留区、密钥流或 PNG 实现时，应先跑上述全部桌面测试；
`CrossCheck` 依赖外部基准文件（`probe/mk_xcheck.mjs` 生成），其余测试均内置数据可直接运行。
