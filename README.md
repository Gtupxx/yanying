# 掩影 · YanYing

把「小番茄图片混淆」、「变电站密钥混淆」、「鸭鸭图隐写」和「变电站 SBF2 文件加密」四套算法整合进一个 Android App。

- **APK 97 KB**，零第三方依赖（不用 AndroidX / Compose / Kotlin 运行时）
- **零权限**：不申请任何 `uses-permission`，读写全走系统文件选择器（SAF）
- **纯本地**：不联网、不上传，所有运算在手机上完成
- **算法与两个原站字节级互通**：本 App 打散的图能在原网站还原，原网站加密的图也能在本 App 里解开

## 算法文档

每个算法的原理、容器格式、参数与互通细节见 [docs/algorithms/](docs/algorithms/README.md)，
实现层面的类结构、数据流、内存策略与上层集成见 [docs/design/](docs/design/README.md)：

| 算法 | 说明 | 原理与格式 | 详细设计 |
|---|---|---|---|
| 像素混淆 | 广义 Hilbert 曲线 + 黄金分割位移 | [hilbert.md](docs/algorithms/hilbert.md) | [design/hilbert.md](docs/design/hilbert.md) |
| 密钥混淆 | FNV-1a + mulberry32 置换与 RGB 异或流 | [keyed-scramble.md](docs/algorithms/keyed-scramble.md) | [design/keyed-scramble.md](docs/design/keyed-scramble.md) |
| 隐写藏图 | PNG 低位嵌入 + SHA-256 流口令 + `.binpng` 视频包装 | [stego.md](docs/algorithms/stego.md) | [design/stego.md](docs/design/stego.md) |
| SBF2 文件加密 | 分块 AES-256-GCM + `.vovo` 容器 | [sbf2.md](docs/algorithms/sbf2.md) | [design/sbf2.md](docs/design/sbf2.md) |

---

## 1. 功能

### 像素混淆（对应 ranzt.com/xiaofanqiehunxiao）· [算法文档](docs/algorithms/hilbert.md)

用广义 Hilbert 空间填充曲线把每个像素沿曲线排成一列，再整体循环位移
`k = round(0.618 × W × H)` 位。是纯置换，无密钥。

- **两个独立按钮**：`混淆` / `解混淆`，和原站一样直接
- **默认打开系统相册**：Android 13+ 直接调起 Photo Picker（零权限），旧系统自动回落到文件浏览
- **支持多选批量**：一次最多可选 30 张，按下按钮全部处理
- **预览自适应尺寸**：按图片自身比例自动定高（150–430dp），完整显示不裁切
- **相册式跟手翻页**：按住左右拖动时，当前图跟手移动、**相邻图实时从两侧露出**；松手按拖动距离（22%）或甩动速度（620 px/s）吸附到下一页，到边界带阻尼回弹
- **大图同样跟手**：全屏查看器里也是按住拖动翻页；放大（双指/双击）之后左右拖动改为平移，不会误翻页；查看器首尾循环
- **相邻预解码**：缓存当前页 ±1 共 3 张位图，拖起来立刻有图可露，翻页接缝无二次跳变
- **方向锁**：按下即锁住外层滚动，第一次位移就判定横/纵 —— 横向翻页、纵向滚页面，互不抢占
- **坏图自动跳过**：某张读不出来时提示并自动跳到下一张，不会卡在一张黑图上
- **长按改用文件浏览**：相册选择器个别时候会返回云端条目（本地没文件），长按预览框可直接进文件管理器
- **点击放大**：全屏查看器，支持双指缩放、拖动、双击放大，可直接保存/分享
- **相册式结果**：处理结果按每行 3 格排列，点任意一张进查看器

因为 Hilbert 曲线保证「曲线上相邻 ↔ 空间上相邻」，打散后图片仍保留大块色彩区域，
所以**能扛住微信/微博的二次压缩**，轮廓在压缩后依然可辨。

### 密钥混淆（对应变电站页面）· [算法文档](docs/algorithms/keyed-scramble.md)

密钥经 FNV-1a 哈希得到种子，用 mulberry32 生成 Fisher-Yates 置换与 RGB 异或密钥流，
打散时把第 i 个像素异或后放到 `order[i]`，解混淆按相反方向取回。与原页面 JS 逐像素一致。

- 密钥留空时使用默认密钥 `default-key-v1`，对方无需输入密钥即可还原
- 填了自定义密钥时，解混淆必须填同样的密钥（首尾空白会忽略）
- 像素置换 + 异或会完全改变图片外观；**固定输出无损 PNG**（密文接近噪声，JPEG 压缩会破坏像素、解出来全是糊的）
- 支持批量处理

### SBF2 加密（对应变电站 APK 的 `.vovo` 容器）· [算法文档](docs/algorithms/sbf2.md)

把任意文件装进 SBF2 容器，AES-256-GCM 按 4 MB 分块加密，每块尾随 16 字节 tag：

- **密钥**：口令经 PBKDF2-HMAC-SHA256（20 万次）派生 256 位密钥；留空则使用内置密钥
  `SHA-256(substation.sbf2... + "|aes-256-gcm")`
- **密钥写进文件**（默认）：没填口令时会自动生成 20 位随机密钥并随头部携带，对方拿到 `.vovo` 直接打开即可
- **不写进文件**：解密必须输入相同口令；没有口令时仍用内置密钥
- **分块 AAD**：每块的 AAD = 完整文件头 + 块序号 + 总块数，IV = 基础 IV 前 8 字节 + 块序号，防止换块或截断
- **输出**：16 字节 `VOVO` 头（记录 SBF2 长度）+ SBF2 容器，文件名 `原文件名.vovo`；解密时自动剥离 `VOVO`，也兼容网页版导出的裸 SBF2 文件
- **流式**：加密/解密逐块读写缓存文件，内存占用与文件大小无关
- **互通**：与变电站页面 / APK 的 JS 实现逐字节一致（含 Unicode 口令）

### 隐写藏图（对应 yayatu.xialuoxi.xx.kg）· [算法文档](docs/algorithms/stego.md)

把文件塞进每个像素 R/G/B 的最低 2/6/8 位，图片看起来和封面**肉眼无差**。

- **保存像浏览器一样**：点一下「保存」直接落地，**不再弹目录选择器** —— 图片进 `相册/掩影`、视频进 `相册/掩影`、其它文件进 `下载` 目录；走系统媒体库插入，仍然零权限
- **内置默认封面**：不选封面时直接用打包在 APK 里的 1024×1024 图
- **画布自动放大，不是只能几兆**：封面不够装就按比例放大（和原站 GA() 一样）
- **大文件走原生内存**：像素缓冲用直接内存、容器直接建在原生内存、PNG 边压缩边写文件 —— Java 堆里只留一份负载，上限从「几兆」提到 **256 MB**（仍受手机可用内存约束）
- **取出也走相册**：点击从相册选；如果收到的 PNG 不在相册里，**长按**改用文件浏览
- **视频可直接播放**：取出的是视频时，自动取首帧做封面、读时长，点封面全屏播放
- 封面左上角 `40% × 8%` 是保留区，一个比特都不写 —— 与原站行为一致
- **取出无需选位深**：自动从 1 位试到 8 位

> **验证状态（真机实测）**
>
> | 载荷 | 画布 | 输出 PNG | 取出 | MD5 |
> |---|---|---|---|---|
> | 5 MB | 1552² | 6.91 MB | 5.00 MB | 与原文件一致 |
> | **256 MB** | **9807²** | **292.87 MB** | **256.00 MB** | **与原文件一致** |
>
> 峰值内存：藏入约 736 MB（原生），取出约 480 MB；桌面 JVM 另有 11 项对照测试
> （容器字节流一致、嵌入结果逐字节一致、PNG 由独立解码器校验零误差）。

容器格式（与原站一致）：

```
+0      1   flag        1 = 有密码
+1     32   verifier    SHA-256(password ‖ hex(salt))
+33    16   salt        随机
+1(+48) 1   extLen
+2(+48) f   ext         扩展名（UTF-8）
+2+f   4    payloadLen  大端 uint32
+6+f    n   payload     负载（有密码时是密文）
```

密钥流用 `SHA-256(pw ‖ hex(salt) ‖ 十进制计数器)` 逐块拼接，即把哈希当 CTR 用。

---

## 2. 目录结构

```
yanying/
├── AndroidManifest.xml
├── VERSION                        版本号唯一来源（versionName / versionCode）
├── res/
│   ├── values/{colors,strings,styles}.xml
│   ├── drawable/{bg_window,ic_launcher_bg,ic_launcher_fg}.xml
│   ├── drawable-nodpi/default_cover.png    内置默认封面（1024×1024）
│   └── mipmap-anydpi-v26/ic_launcher.xml
├── src/com/yanying/cloak/
│   ├── MainActivity.java          界面装配 + 异步流程
│   ├── core/Hilbert.java          曲线混淆算法（纯 Java，可脱离 Android 测试）
│   ├── core/KeyedScramble.java    密钥混淆算法（纯 Java）
│   ├── core/Sbf.java              文件加密 .vovo / SBF2（纯 Java）
│   ├── core/Stego.java            隐写算法（纯 Java）
│   ├── io/Bitmaps.java            解码/编码/缩略图/默认封面/视频取帧
│   ├── io/Streams.java            Uri 读写
│   ├── io/CacheProvider.java      分享与播放用的极简 ContentProvider
│   └── ui/
│       ├── Aurora.java            极光背景
│       ├── Chips.java             分段选择器 / 标签片
│       ├── ActionButton.java      渐变按钮（主/次两种样式 + 进度态）
│       ├── Preview.java           自适应预览框（空态/图片/文件）
│       ├── AlbumCell.java         相册格子
│       ├── ZoomView.java          双指缩放 + 拖动 + 双击放大
│       ├── ViewerDialog.java      全屏看图（带保存/分享）
│       ├── VideoDialog.java       全屏播放视频
│       ├── Kit.java               设计变量（配色/字体/圆角）
│       └── Snack.java             底部提示
├── test/com/yanying/cloak/test/CrossCheck.java   与线上原版 JS 的交叉验证
├── test/com/yanying/cloak/test/KeyedCheck.java   密钥混淆与页面 JS 的逐像素比对
├── test/com/yanying/cloak/test/SbfCheck.java     文件加密与 JS WebCrypto 的逐字节比对
└── tools/
    ├── build.mjs                  完整构建脚本
    └── zip.mjs                    极简 zip 重写（把 classes.dex 塞进 aapt2 的 apk）
```

---

## 3. 构建

不依赖 Gradle / Android Studio，用 SDK 里的 aapt2 + javac + d8 手工构建。

```powershell
$env:JAVA_HOME='C:\Program Files\Microsoft\jdk-21.0.10.7-hotspot'
node yanying/tools/build.mjs
```

产物：`yanying/build/yanying-<版本号>.apk`（如 `yanying-1.4.1.apk`，文件名带版本号）。
首次构建会自动生成本地调试用的 `keystore.jks`（签名密码 `yanying`，已被 `.gitignore` 忽略，不会提交到仓库）。

前置：
- JDK 17+
- Android SDK：`platforms/android-34/android.jar` + `build-tools/34.0.0`（aapt2 / zipalign / apksigner）
- **d8 需用较新版本**：build-tools 34 自带的 R8 8.2.2-dev 遇到「捕获外部实例的匿名类」会抛
  `NullPointerException`，本项目改用 build-tools 37 的 `lib/d8.jar`（放在 `tools/d8new/`）
- 编译用 `-classpath android.jar` 而不是 `-bootclasspath`：后者的 `java.lang` 缺少
  `LambdaMetafactory`，lambda 编译不过

安装：

```powershell
adb install -r yanying/build/yanying-1.4.1.apk
```

---

## 4. 验证

### 4.1 算法交叉验证（桌面 JVM vs 线上原版 JS）

```powershell
# 1) 用原站 JS 生成基准
node probe/mk_xcheck.mjs
# 2) 编译并运行 Java 侧
javac -encoding UTF-8 -d yanying/build/test-classes `
  (Get-ChildItem -Recurse -Filter *.java yanying/src/com/yanying/cloak/core, yanying/test).FullName
java -cp yanying/build/test-classes com.yanying.cloak.test.CrossCheck
```

**结果：22 passed, 0 failed.**
覆盖：Hilbert 曲线双射性、打散结果与 JS 逐像素一致、还原可精确回原图、
解析 JS 生成的密码/无密码容器、从 JS 生成的 2/6/8 位隐写图提取、Java 嵌入结果与 JS 逐像素一致、
错密码/缺密码文案、容量公式。

密钥混淆（与页面 JS 的基准向量比对，无需外部文件）：

```powershell
javac -encoding UTF-8 -d yanying/build/keyed-test-classes `
  yanying/src/com/yanying/cloak/core/KeyedScramble.java `
  yanying/test/com/yanying/cloak/test/KeyedCheck.java
java -cp yanying/build/keyed-test-classes com.yanying.cloak.test.KeyedCheck
```

**结果：19 passed, 0 failed.**（哈希、默认/自定义/Unicode 密钥逐像素一致、往返还原、alpha 保留）

文件加密（SBF2 / VOVO，与页面 WebCrypto 基准向量逐字节比对）：

```powershell
javac -encoding UTF-8 -d yanying/build/sbf-test-classes `
  yanying/src/com/yanying/cloak/core/Sbf.java `
  yanying/test/com/yanying/cloak/test/SbfCheck.java
java -cp yanying/build/sbf-test-classes com.yanying.cloak.test.SbfCheck
```

**结果：42 passed, 0 failed.**（内置/自定义/嵌入口令/Unicode、VOVO 包装、空文件、跨 4 MB 分块往返、错误文案）

### 4.2 真机验证（Xperia XQ-DQ72 / Android 14 / 1096×2560）

全部通过真实 UI 操作完成（adb 驱动点击），不是只跑单元测试：

| 验证项 | 方法 | 结果 |
|---|---|---|
| App 产出的隐写图能否被原站解开 | 藏 `secret.txt` 进 64×64 图 → 保存 → **用线上原版 JS 的 `KA`/`HA` 解码** | ✅ 位深 6 bit 自动识别，负载 **1060 B 逐字节一致** |
| 原站产出的加密图能否被 App 解开 | 用线上原版 JS 生成 256×256 / 8 bit / **密码 abc123** 的隐写图 → App「取出」 | ✅ 解出 273 B，**逐字节一致** |
| 「解混淆」是否正确 | 真机选 `scrambled.png` → 解混淆 → 输出 PNG → 拉回比对 | ✅ **196608 个通道 0 差异** |
| 批量处理 | 多选 2/3 张 → 混淆 → 相册 | ✅ 全部出结果，按钮状态正确回落 |
| 视频藏入 / 取出 | 832 KB MP4 → 藏入默认封面 → 保存 → App 取出 | ✅ 首帧 + `0:09` 时长正确，**点开正常播放** |
| 视频与原站互通 | 把上面那张隐写图交给线上原版 JS 解码 | ✅ 解出 831658 B，**与源视频逐字节一致** |
| 密码框 | 真机输入 | ✅ 显示为圆点 |
| 崩溃 | logcat | ✅ 无我们的崩溃记录 |

---

## 5. 性能与体积

| 指标 | 数值 |
|---|---|
| APK | **85 KB**（含 44 KB 内置封面；classes.dex 90 KB → 压缩后 47 KB） |
| 启动 | 无框架初始化，直接 Activity + 手绘 View |
| 800 万像素打散 | 纯数组置换，单线程约 0.2~0.6 s |
| 批量 3 张 256×256 | 全流程 < 1 s |
| 832 KB 视频 @6bit 藏入 | 1024×1024 画布，含 PNG 编码约 1~2 s |
| 同视频取出 | 解码 + 逐位扫描 + 写缓存 + 取首帧，约 2~4 s |

内存策略：
- 混淆前按 `Runtime.maxMemory()` 自动限制像素数（上限 800 万，与原站一致）
- 大图走整数倍 `inSampleSize` 降采样，再精确缩放
- 相册只保留缩略图 + 编码后的字节，点开时才按需解码大图
- 隐写必须全分辨率解码，不足时给出「内存不足」提示而不是崩溃

---

## 6. 已知限制

- **隐写图极度怕转码**：任何 JPEG 重压缩都会毁掉 LSB。务必用 PNG 原图传递
- **混淆不是加密**：算法公开、无密钥，任何人拿到图都能还原
- 隐写的密码校验器（`SHA-256(pw‖salt)`）存在图里，弱口令可离线暴破
- 密码留空 = 负载明文存放，只能防"看不懂"的人
- 取出时依赖「容器长度字段合理」来判断，理论上极小概率误判随机图
- 没有内置封面时若负载超过内置封面容量，会自动放大封面（图片会变糊但不影响解密）
- SBF2 加密暂不支持分卷文件（SBFV）合并解密，请使用完整 `.vovo` 单文件

---

## 7. 设计说明

界面完全不使用 XML 布局与第三方控件库，所有控件都是手绘：

| 控件 | 作用 |
|---|---|
| `Aurora` | 三团径向光晕，34 秒循环漂移，纯 Canvas |
| `Chips` | 分段选择器 / 标签片，带滑动指示器与按压反馈 |
| `ActionButton` | 渐变按钮，主/次两种样式，内建进度条与按压缩放 |
| `Preview` | 预览框：空态虚线 / 图片（自适应高度或居中裁剪）/ 文件（图标+名称） |
| `AlbumCell` | 相册格子：圆角缩略图 + 底部渐变遮罩 + 尺寸标注 |
| `ZoomView` | 双指缩放、拖动、双击放大，带边界回弹约束 |
| `ViewerDialog` / `VideoDialog` | 全屏看图 / 播放，黑底 + 悬浮关闭按钮 |
| `Kit` / `Snack` | 设计变量与底部提示 |

这样做的原因：包体最小（无 AndroidX/Material 依赖）、启动最快（无框架初始化）、
且完全可控（每个像素的圆角、描边、动效都自己画）。

---

## 8. 开源协议

本项目基于 [GNU General Public License v3.0](LICENSE)（GPL-3.0）开源，属于 copyleft（传染性）协议：

- 允许自由使用、修改和分发，但**衍生作品必须同样以 GPL-3.0 开源**，不得闭源发布；
- 分发二进制时须附带许可证全文，并提供对应源码（或有效的源码获取方式）；
- 软件按“现状”提供，不附带任何明示或暗示的担保。

说明：算法实现用于与第三方线上服务的数据格式互通，相关服务名称与商标归各自权利人所有；
混淆与隐写类算法不提供密码学级别的安全保证，请勿用于非法用途。`ref/` 下的第三方参考资料不随仓库分发。

---

## 9. 下一步计划

当前版本仅支持 Android。下一步计划将这套算法和容器格式扩展到 **Android / iOS / HarmonyOS**，同时保持纯本地、零权限、小体积与跨平台逐字节互通：

- 先固化语言无关的跨语言测试向量，确保各端实现一致；
- 评估核心实现路线：各端原生重写（Swift / ArkTS）或共享核心（Rust + FFI）；
- 依次补齐 iOS（SwiftUI / CryptoKit）与 HarmonyOS（ArkUI / Crypto Architecture Kit）的 IO、系统选择器与发布流程。

详见 [docs/roadmap.md](docs/roadmap.md)。
