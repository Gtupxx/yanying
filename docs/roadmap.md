# 下一步计划 · Roadmap

## 当前状态

- **仅支持 Android**（`minSdk 26` / `targetSdk 34`），手写 View、零第三方依赖、零权限、纯本地。
- 核心算法位于 [`src/com/yanying/cloak/core/`](../src/com/yanying/cloak/core/)，是**纯 Java、不依赖 Android API** 的参考实现，已有一套桌面 JVM 测试。
- 平台耦合集中在 IO / UI 层：`Bitmap`、`Png` / `PngReader`、SAF（`ACTION_OPEN_DOCUMENT` / Photo Picker）、`CacheProvider`（ContentProvider）以及手绘控件。

## 目标

同一套算法与容器格式，覆盖 **Android / iOS / HarmonyOS**，各平台之间保持**逐字节互通**：

- 与线上原站 / APK 的既有数据格式保持兼容（Hilbert 混淆、密钥混淆、隐写容器、SBF2/VOVO）；
- 保持**纯本地、零权限、无第三方运行时依赖、小体积**的产品特点；
- 每个平台都能通过同一组跨语言一致性测试向量验证自身实现。

## 平台支持矩阵（规划）

| 平台 | 状态 | UI | 核心实现 | 文件选择 / 保存 | 加密原语 |
|---|---|---|---|---|---|
| Android | ✅ 当前 | Java 手绘 View | `core/*.java` | SAF / Photo Picker | JCE（AES-GCM、PBKDF2、SHA-256） |
| iOS | 🗓 计划 | SwiftUI / UIKit（原生） | 待定（见下方路线决策） | Photo Picker / DocumentPicker / 分享面板 | CryptoKit + CommonCrypto |
| HarmonyOS | 🗓 计划 | ArkUI / ArkTS（原生） | 待定（见下方路线决策） | PhotoViewPicker / DocumentViewPicker / 系统分享 | Crypto Architecture Kit |

> 倾向每个平台使用原生 UI，而不是引入 Flutter / React Native 等大型运行时，以延续小体积、启动快、零多余依赖的定位。

## 阶段计划

### 阶段一：核心与平台解耦（准备）

1. **固化跨语言测试向量**：把四个算法的关键输入输出导出为语言无关的向量文件（JSON / hex），供 iOS、HarmonyOS 实现直接对照：
   - Hilbert：不同宽高（含非方形、奇数、单像素）的曲线置换结果与 `k`；
   - KeyedScramble：默认密钥 / 自定义 / Unicode 密钥的哈希、混淆结果、往返；
   - Stego：容器字节流、2/6/8 位嵌入后的像素、提取还原、错误密码文案；
   - Sbf2：固定 salt/iv 的 SBF2 密文、flags、`cipherSize`、VOVO 包装、空文件、跨 4 MiB 分块。
2. **明确核心 API 契约**：为每个算法整理与语言无关的接口说明（输入/输出、字节序、错误语义），可直接参考现有 [详细设计](design/README.md)。
3. **文档先行**：跨平台实现必须遵守 [算法文档](algorithms/README.md) 中的容器格式与位级规则，避免各端各自实现产生偏差。

### 阶段二：核心实现路线决策

| 路线 | 做法 | 优点 | 代价 |
|---|---|---|---|
| A. 各端原生重写（推荐先行） | 以 Java 实现为参考，iOS 用 Swift、HarmonyOS 用 ArkTS 按同一规范与测试向量实现 | 开发快、包体小、性能原生、与系统 API 贴合 | 三份实现需长期同步维护，依赖 CI 跑向量保证一致 |
| B. 共享核心 | Rust（或 C++）实现统一核心，通过 JNI / Swift FFI / HarmonyOS N-API 接入 | 算法一份代码，修复只改一处 | 构建链路复杂、体积增大、流式 IO 与加密库绑定成本高 |

- 建议先用路线 A 快速补齐 iOS / HarmonyOS，并在 CI 中强制跑同一套测试向量；
  如果后续维护成本过高或需要统一大文件能力，再评估迁移到路线 B。
- 若 iOS / HarmonyOS 首版就要求支持 1.5 GiB 级别的流式隐写，需要优先考虑共享核心或严格复用 [stego.md](design/stego.md) 的逐行流式设计。

### 阶段三：iOS 支持

- **核心模块**：Swift Package，实现 `Hilbert`、`KeyedScramble`、`Sbf`、`Stego` / `StegoPipe` 等价逻辑。
- **加密原语**：AES-256-GCM / SHA-256 使用 CryptoKit 或 CommonCrypto，PBKDF2 使用 CommonCrypto 的 `CCKeyDerivationPBKDF`；逐项对照 SBF2 测试向量验证 AAD、tag、迭代次数。
- **PNG 流式处理**：参考 `Png` / `PngReader` 实现逐行压缩与解码，或基于 zlib 封装；避免一次性把整张超大画布放进内存。
- **系统集成**：Photo Picker / DocumentPicker 选图选文件，保存到相册或「文件」，分享通过系统分享面板；不申请存储权限。
- **大文件注意项**：iOS 单进程内存上限与后台挂起机制更严格，藏入/取出长任务需要流式处理并评估后台任务保活策略。

### 阶段四：HarmonyOS 支持

- **核心模块**：ArkTS 实现（或共享核心 + N-API 绑定）；注意 HarmonyOS NEXT 不再支持直接运行 APK / Java 代码。
- **加密原语**：使用 Crypto Architecture Kit 的 AES-GCM、PBKDF2、SHA-256，按测试向量验证兼容性。
- **图像与文件**：使用 `@ohos.multimedia.image` 的 PixelMap 与系统图库/文件选择器（PhotoViewPicker / DocumentViewPicker），流式 PNG 编解码同样按逐行方案实现。
- **分发**：准备 HAP 构建（hvigor）与华为开发者签名，保持零权限、纯本地。

### 阶段五：工程化与发布

- **CI 矩阵**：
  - JVM 核心测试 + 跨语言测试向量校验；
  - Android APK 构建；
  - iOS `xcodebuild` / XCTest（macOS runner）；
  - HarmonyOS `hvigor` 构建（视 runner 条件配置）。
- **版本与发布**：各平台共享 `VERSION` 语义与 `CHANGELOG.md`，GitHub Releases 分别提供 APK / IPA（TestFlight） / HAP。
- **文档**：补充各平台构建说明、权限说明与兼容性矩阵，并持续更新本 Roadmap。

## 待决问题与风险

- [ ] 核心路线最终选型：Swift / ArkTS 原生重写（路线 A）还是 Rust 共享核心（路线 B）？
- [ ] iOS / HarmonyOS 首版的最低系统版本与目标设备范围。
- [ ] iOS 后台限制下，超大文件隐写任务是否需要前台提示 / 断点续传 / 仅支持前台处理？
- [ ] HarmonyOS 各版本（含 HarmonyOS NEXT）的系统图像与加密 API 差异验证。
- [ ] 分发签名与商店合规（Apple Developer、华为开发者账号）。
- [ ] 跨平台测试向量文件的具体格式与存放位置。

## 非目标（暂不做）

- Web / 桌面端：当前优先级低于三大移动平台，待移动端稳定后再评估。
- 分卷 SBFV 合并解密、云端同步、账号体系等：继续保持纯本地、单文件处理的简洁定位。
