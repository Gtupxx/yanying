# 算法文档

掩影把四套「图片混淆 / 文件加密 / LSB 隐写」算法移植为纯 Java 实现，
核心代码全部位于 [`src/com/yanying/cloak/core/`](../../src/com/yanying/cloak/core/)，
不依赖任何 Android API，可以直接在桌面 JVM 上编译和验证。

移植目标是与线上原版实现**逐像素 / 逐字节互通**：本 App 处理过的文件，
原站能还原；原站生成的文件，本 App 也能解开。

实现层面的类结构、数据流、内存策略与上层集成见 [详细设计](../design/README.md)。

## 算法一览

| 算法 | 用途 | 实现 | 密钥 | 原站 | 原理与格式 | 详细设计 |
|---|---|---|---|---|---|---|
| 像素混淆（Hilbert 曲线） | 打散 / 还原图片 | [Hilbert.java](../../src/com/yanying/cloak/core/Hilbert.java) | 无 | 小番茄图片混淆 | [hilbert.md](hilbert.md) | [design/hilbert.md](../design/hilbert.md) |
| 密钥混淆 | 带口令的图片打散 / 还原 | [KeyedScramble.java](../../src/com/yanying/cloak/core/KeyedScramble.java) | 自定义口令，默认 `default-key-v1` | 变电站页面 | [keyed-scramble.md](keyed-scramble.md) | [design/keyed-scramble.md](../design/keyed-scramble.md) |
| 隐写藏图 | 把任意文件藏进 PNG 低位 | [Stego.java](../../src/com/yanying/cloak/core/Stego.java)、[StegoPipe.java](../../src/com/yanying/cloak/core/StegoPipe.java) | 可选口令 | 鸭鸭图隐写 | [stego.md](stego.md) | [design/stego.md](../design/stego.md) |
| SBF2 文件加密 | 任意文件加密为 `.vovo` | [Sbf.java](../../src/com/yanying/cloak/core/Sbf.java) | 自定义口令 / 内嵌随机口令 / 内置密钥 | 变电站页面与 APK | [sbf2.md](sbf2.md) | [design/sbf2.md](../design/sbf2.md) |

## 共同约定

- **像素格式**：核心算法接收 32 位 ARGB 像素（`0xAARRGGBB`）。所有算法都不改动 Alpha 通道。
- **字节序**：二进制格式中除特别注明外均为大端（Big-Endian / 网络字节序）。
- **无损要求**：密钥混淆与 LSB 隐写会改动像素低位，**只能保存为 PNG**；任何有损压缩（JPEG、截图转码）都会破坏数据。
- **混淆 ≠ 加密**：Hilbert 混淆是无密钥置换，密钥混淆和隐写口令也只是轻量混淆级别，不能当作强加密使用。
- **平台通道顺序**：Android 的像素缓冲可能是 RGBA 或 BGRA，隐写相关代码会先探测通道偏移再按逻辑 R/G/B 顺序读写。

## 桌面验证

`test/com/yanying/cloak/test/` 下的测试都可以脱离 Android 直接运行：

| 测试 | 覆盖内容 |
|---|---|
| [CrossCheck.java](../../test/com/yanying/cloak/test/CrossCheck.java) | Hilbert 曲线与隐写容器对线上原版 JS 的交叉验证（需先用 `/probe/mk_xcheck.mjs` 生成基准） |
| [KeyedCheck.java](../../test/com/yanying/cloak/test/KeyedCheck.java) | 密钥混淆与页面 JS 的逐像素比对（内置基准向量，无外部依赖） |
| [SbfCheck.java](../../test/com/yanying/cloak/test/SbfCheck.java) | SBF2 / VOVO 与页面 WebCrypto 的逐字节比对（内置基准向量，无外部依赖） |
| [PipeCheck.java](../../test/com/yanying/cloak/test/PipeCheck.java)、[PngCheck.java](../../test/com/yanying/cloak/test/PngCheck.java)、[BufEquiv.java](../../test/com/yanying/cloak/test/BufEquiv.java) | 流式引擎、直接内存版本与自写 PNG 编解码器的一致性 |
| [VideoCheck.java](../../test/com/yanying/cloak/test/VideoCheck.java) | 视频 `.binpng` 包装的完整藏入 / 取出链路 |
| [WebCheck.java](../../test/com/yanying/cloak/test/WebCheck.java) | 解码由线上原版 JS 生成的隐写图（命令行传入图片路径） |

运行方式见主 [README](../../README.md#4-验证)。
