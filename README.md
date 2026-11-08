# 掩影 · YanYing

把「小番茄图片混淆」和「鸭鸭图隐写」两套算法整合进一个 Android App。

- **APK 97 KB**，零第三方依赖（不用 AndroidX / Compose / Kotlin 运行时）
- **零权限**：不申请任何 `uses-permission`，读写全走系统文件选择器（SAF）
- **纯本地**：不联网、不上传，所有运算在手机上完成
- **算法与两个原站字节级互通**：本 App 打散的图能在原网站还原，原网站加密的图也能在本 App 里解开

## 界面（真机截图）

| 多选源图（预览自适应 + 双按钮） | 批量结果（相册式） |
|---|---|
| ![多选](docs/1-multi.png) | ![相册](docs/2-album.png) |
| **点开大图（双指缩放 / 双击放大）** | **隐写藏图（内置默认封面）** |
| ![查看器](docs/3-viewer.png) | ![隐写](docs/4-stego.png) |
| **取出视频（首帧 + 时长）** | **点开直接播放** |
| ![视频](docs/5-video.png) | ![播放](docs/6-play.png) |

---

## 1. 功能

### 像素混淆（对应 ranzt.com/xiaofanqiehunxiao）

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

### 隐写藏图（对应 yayatu.xialuoxi.xx.kg）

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
├── res/
│   ├── values/{colors,strings,styles}.xml
│   ├── drawable/{bg_window,ic_launcher_bg,ic_launcher_fg}.xml
│   ├── drawable-nodpi/default_cover.png    内置默认封面（1024×1024）
│   └── mipmap-anydpi-v26/ic_launcher.xml
├── src/com/yanying/cloak/
│   ├── MainActivity.java          界面装配 + 异步流程
│   ├── core/Hilbert.java          混淆算法（纯 Java，可脱离 Android 测试）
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

产物：`yanying/build/yanying.apk`（已用 `keystore.jks` 签名，密码 `yanying`）

前置：
- JDK 17+
- Android SDK：`platforms/android-34/android.jar` + `build-tools/34.0.0`（aapt2 / zipalign / apksigner）
- **d8 需用较新版本**：build-tools 34 自带的 R8 8.2.2-dev 遇到「捕获外部实例的匿名类」会抛
  `NullPointerException`，本项目改用 build-tools 37 的 `lib/d8.jar`（放在 `tools/d8new/`）
- 编译用 `-classpath android.jar` 而不是 `-bootclasspath`：后者的 `java.lang` 缺少
  `LambdaMetafactory`，lambda 编译不过

安装：

```powershell
adb install -r yanying/build/yanying.apk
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
