# 详细设计

本文档面向维护者与贡献者，描述每个算法在项目中的**类结构、关键方法、数据流、内存策略、错误处理与上层集成方式**。
算法本身的数学原理、格式定义与安全说明见 [算法文档](../algorithms/README.md)。

## 1. 模块划分

```text
src/com/yanying/cloak/
├── MainActivity.java          界面装配、选择器、任务编排、进度/错误/结果卡片
├── core/                      纯 Java 算法层，不依赖 android.*，可直接在桌面 JVM 测试
│   ├── Hilbert.java           像素混淆（广义 Hilbert 曲线 + 黄金分割位移）
│   ├── KeyedScramble.java     密钥混淆（FNV-1a + mulberry32 + 置换/异或）
│   ├── Sbf.java               SBF2 / VOVO 文件加密（分块 AES-256-GCM）
│   ├── Stego.java             隐写容器、比特读写、直接内存变体
│   └── StegoPipe.java         逐行流式隐写引擎（Reader / Writer）
├── io/                        IO 与 Android 平台适配
│   ├── Bitmaps.java           解码/降采样/缩略图/默认封面/视频首帧与时长
│   ├── Png.java               自写流式 PNG 编码器（不建 Bitmap、不攒整块 byte[]）
│   ├── PngReader.java         自写流式 PNG 解码器（逐行回调）
│   ├── Streams.java           SAF Uri 读取/写入/名称/大小/扩展名/MIME
│   └── CacheProvider.java     极简 ContentProvider，只暴露 cache/share 下的文件
└── ui/                        手绘控件与全屏查看器
```

## 2. 线程与任务模型

- **后台任务串行执行**：`MainActivity.worker = Executors.newSingleThreadExecutor()`。
  批量混淆、SBF2 加解密、隐写藏入/取出都提交到 `worker`，避免多个大内存任务并发。
- **UI 更新一律回到主线程**：`ui = new Handler(Looper.getMainLooper())`，后台线程只通过 `ui.post(...)` 修改控件状态。
- **忙碌态与进度**：
  - `setBusy(button)` 置灰四个主操作按钮并记录 `busyBtn`；
  - `progress(pct, label)` 更新按钮进度条与 `lastProgressAt`；
  - 看门狗 `watchdog` 每 5 秒检查一次，超过 60 秒没有进度就强制复位界面并提示。
- **统一失败出口**：`fail(Throwable)` → 复位按钮 → `refreshAll()` → `snack(msg(t), true)`；OOM 等 `Throwable` 在任务内单独兜底。
- **生命周期清理**：`onDestroy` 调用 `worker.shutdownNow()`；`onCreate / onStop / onDestroy / onTrimMemory` 调用 `trimCache(...)` 清理 `cache/share` 中不再保留的结果文件。

## 3. 结果载体与缓存

| 载体 | 用途 |
|---|---|
| `outBytes` | 小结果（混淆图、小隐写负载等）直接留在 Java 堆 |
| `outFile` | 大结果落盘：隐写流式输出、>32 MB 的取出结果、SBF2 加解密输出 |
| `videoFile` | 解密/取出的视频文件，供结果卡片点击播放 |
| `CacheProvider.dir(ctx)` | `cacheDir/share`，所有中间与结果文件都写在这里 |

- `setOut(bytes, file, name, mime)` 约定 `bytes` 与 `file` 互斥，避免保存时拿错数据。
- `CacheProvider.uriFor(file)` 生成 `content://com.yanying.cloak.files/<name>`，
  供分享（临时读权限）与播放器使用；`resolve()` 拒绝 `..`、路径分隔符和越出基目录的访问。
- 保存走系统 SAF `ACTION_CREATE_DOCUMENT`，零存储权限。

## 4. 数据契约

| 约定 | 说明 |
|---|---|
| 像素数组 | `int[]`，`0xAARRGGBB`；所有算法不修改 Alpha |
| 原生像素缓冲 | `ByteBuffer.allocateDirect(w*h*4)`；通道顺序因平台而异，使用前用 `probeChannelOrder()` / `probeChannelOffsets()` 探测 |
| PNG 行数据 | `PngReader` 输出固定 R,G,B[,A] 顺序，`Png` 输入 4 字节 RGBA 行 |
| 字节序 | 二进制容器默认大端 |
| 进度回调 | `Sbf.Progress.onProgress(done, total)`；隐写路径用 `MainActivity.tick()` 计算百分比与速度 |

## 5. 算法详设索引

| 算法 | 详细设计 | 原理与格式 |
|---|---|---|
| 像素混淆（Hilbert 曲线） | [hilbert.md](hilbert.md) | [../algorithms/hilbert.md](../algorithms/hilbert.md) |
| 密钥混淆 | [keyed-scramble.md](keyed-scramble.md) | [../algorithms/keyed-scramble.md](../algorithms/keyed-scramble.md) |
| 隐写藏图 | [stego.md](stego.md) | [../algorithms/stego.md](../algorithms/stego.md) |
| SBF2 文件加密 | [sbf2.md](sbf2.md) | [../algorithms/sbf2.md](../algorithms/sbf2.md) |

## 6. 构建与测试入口

- 构建脚本：[tools/build.mjs](../../tools/build.mjs)（aapt2 → javac → d8 → repack → zipalign → apksigner），版本号来自 [VERSION](../../VERSION)。
- 核心算法与测试脱离 Android 编译运行，说明见主 [README](../../README.md#4-验证) 与 [算法文档](../algorithms/README.md)。
