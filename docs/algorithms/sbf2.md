# SBF2 文件加密：分块 AES-256-GCM 与 `.vovo` 容器

- **来源**：变电站 APK 的 `.vovo` 容器 v2（SBF2）
- **实现**：[`Sbf.java`](../../src/com/yanying/cloak/core/Sbf.java)
- **密钥**：自定义口令 / 自动生成并写进文件的随机口令 / 内置密钥
- **互通性**：与变电站页面、APK 的 JS（WebCrypto）实现逐字节一致

## 1. 算法概览

```text
原始文件
  │  按 4 MiB 分块
  ├─ 每块：AES-256-GCM（128 位 tag）
  │      IV  = 基础 IV 前 8 字节 ‖ 块序号（u32 BE）
  │      AAD = 完整文件头 ‖ 块序号（u64 BE） ‖ 总块数（u64 BE）
  ├─ 密钥：有口令 → PBKDF2-HMAC-SHA256(password, salt, 200000)
  │        无口令 → SHA-256(PAGE_SECRET ‖ "|aes-256-gcm")
  └─ 输出：SBF2 容器（文件头 + 密文块），可选再套一层 16 字节 VOVO 头
```

所有整数均为大端；`‖` 表示字节拼接。

## 2. 文件头格式

| 偏移 | 大小 | 字段 | 说明 |
|---|---|---|---|
| `0` | 4 B | magic | ASCII `"SBF2"`（`53 42 46 32`） |
| `4` | 1 B | version | 固定 `2` |
| `5` | 1 B | flags | 见下表 |
| `6` | 2 B | reserved | 固定 `0` |
| `8` | 16 B | salt | 随机盐 |
| `24` | 4 B | iter | PBKDF2 迭代次数（u32）；内置密钥时为 `0` |
| `28` | 12 B | iv | 基础 IV |
| `40` | 4 B | nameLen | 原文件名 UTF-8 字节数（u32，上限 8192） |
| `44` | `nameLen` | name | 原文件名（UTF-8） |
| `44+nameLen` | 8 B | size | 原始文件大小（u64） |
| `52+nameLen` | 2 B | keyLen | 仅 `EMBED` 标志：内嵌口令 UTF-8 字节数（u16，上限 4096） |
| `54+nameLen` | `keyLen` | embeddedKey | 仅 `EMBED` 标志：内嵌口令（UTF-8） |

**头部长度** `headerLen = 52 + nameLen + (EMBED ? 2 + keyLen : 0)`，无额外对齐填充。

### flags 位定义

| 位 | 值 | 名称 | 含义 |
|---|---|---|---|
| bit 1 | `0x02` | `FLAG_PASS` | 使用口令（`iter > 0`，密钥走 PBKDF2） |
| bit 2 | `0x04` | `FLAG_EMBED` | 口令已写进文件（对方无需输入口令） |

两者组合的实际行为：

| 加密时口令 | 「写进文件」 | 实际口令 | flags | iter | 密钥来源 |
|---|---|---|---|---|---|
| 空 | 否 | 无 | `0x00` | `0` | 内置密钥 |
| 自定义 | 否 | 自定义 | `0x02` | 200000 | PBKDF2 |
| 空 | 是 | 随机 20 位 | `0x06` | 200000 | PBKDF2 |
| 自定义 | 是 | 自定义 | `0x06` | 200000 | PBKDF2 |

- 随机口令从字母表 `ABCDEFGHJKLMNPQRSTUVWXYZ23456789` 中取 20 位
  （共 32 个字符，去掉了易混淆的 `0/O/1/I`），与原页面一致。

## 3. 密钥派生

### 3.1 有口令

```text
key = PBKDF2-HMAC-SHA256(
          password = UTF8(口令),
          salt     = header.salt,
          iterations = 200000,
          dkLen    = 32 字节)
```

标准 PBKDF2（`U1 = HMAC-SHA256(password, salt ‖ 0x00000001)`，之后逐轮异或），
`iter` 以文件头中的值为准（兼容其它迭代次数）。

### 3.2 内置密钥

无口令时：

```text
key = SHA-256( "substation.sbf2.7f3a9c1e4b2d8a60" + "|aes-256-gcm" )
```

该常量来自原页面 JS，本来就是公开的，**不提供真正的保密性**，仅用于兼容默认无口令模式。

## 4. 分块加密

- 分块大小 `CHUNK = 4 × 1024 × 1024 = 4 MiB`。
- 总块数 `total = max(1, ceil(size / CHUNK))`；空文件也按 1 块处理（0 字节明文 + 16 字节 tag）。
- 第 `i` 块（`i = 0..total−1`）的密文长度为 `明文长度 + 16`（GCM tag 附在密文尾部）。

### 4.1 每块 IV

```text
IV_i = baseIv[0..7] ‖ u32be(i)
```

即取 12 字节基础 IV 的前 8 字节，后 4 字节替换为大端块序号。

### 4.2 每块 AAD

```text
AAD_i = headerBytes ‖ u64be(i) ‖ u64be(total)
```

`headerBytes` 是完整文件头（含文件名与内嵌口令）。把头部、块序号、总块数一起认证，
可以防止换块、重排和截断。

### 4.3 加密

```text
for i in 0..total-1:
    plain = 原文[i*CHUNK : min((i+1)*CHUNK, size)]
    cipher = AES-256-GCM(key, IV_i, AAD_i, plain)   // 输出 = 密文 ‖ 16B tag
    write(cipher)
```

因此整个 SBF2 容器的字节数为：

```text
headerLen + total × 16 + size
```

## 5. VOVO 包装

App 默认在 SBF2 容器前再套 16 字节 `VOVO` 头（16 字节，全部大端）：

| 偏移 | 大小 | 字段 | 说明 |
|---|---|---|---|
| `0` | 4 B | magic | ASCII `"VOVO"`（`56 4F 56 4F`） |
| `4` | 1 B | version | `1` |
| `5` | 3 B | reserved | `0` |
| `8` | 8 B | payloadLen | 后续 SBF2 容器的总长度（u64） |

- 输出文件名：`原文件名.vovo`（内部头部还记录原始文件名与大小）。
- 解密会自动识别并剥离 `VOVO` 头；也兼容只有裸 SBF2 的文件（如网页版直接导出的）。
- 识别顺序：`SBFV`（分卷，`magic="SBFV"`、36 字节分卷头）→ `VOVO` → `SBF2` → 普通文件。
  遇到分卷文件会明确提示只支持完整 `.vovo` 单文件。

## 6. 解密流程与校验

1. 读取开头 36 字节识别容器类型，跳过 `VOVO` 头（若有）。
2. 解析文件头，校验 magic、`version == 2`、字段上限（`nameLen ≤ 8192`、`keyLen ≤ 4096`）。
3. 确定口令来源：
   - `EMBED`：使用头里的内嵌口令（要求 `iter > 0`），忽略用户输入；
   - 非 `EMBED` 且 `iter > 0`：必须提供口令，否则提示「需要输入加密时使用的密钥」；
   - `iter == 0`：使用内置密钥。
4. 长度完整性检查：`payloadSize == headerLen + total × 16 + size`，不等则提示文件被截断。
5. 逐块 AES-256-GCM 解密并校验 tag：
   - 第 1 块失败 →「密钥不对，或文件已损坏」；
   - 后续第 `i+1` 块失败 →「文件已损坏（第 i+1 块校验失败）」。
6. 还原原文件名与内容；界面保存时使用自己的时间戳文件名，不直接信任头部文件名。

## 7. 流式实现与限制

- 加密 / 解密均按 4 MiB 缓冲逐块读写，**内存占用与文件大小无关**；
  解密在流式读取时头部还要先读出来拼 AAD，输入用 `SequenceInputStream` 把已读前缀接回。
- 支持空文件、Unicode 口令（UTF-8 编码）、跨多个 4 MiB 块的大文件。
- 暂不支持 `SBFV` 分卷合并解密；请使用完整的 `.vovo` 单文件。
- 已知限制：文件名、原始大小等元数据在密文中虽然参与 GCM 认证，但文件名本身是明文存储在头部里的。

## 8. 安全说明

- 有口令模式使用随机盐 + 20 万次 PBKDF2 + 每块独立 IV + AAD 认证，属于正常的口令加密方案。
- 「口令写进文件」模式意味着**任何拿到 `.vovo` 的人都能解密**，只适合方便传输，不适合保密。
- 无口令模式的内置密钥是公开常量，不提供保密性。
- 口令强度仍然是离线暴破的主要门槛，建议使用足够长的随机口令。

## 9. 验证

[`SbfCheck.java`](../../test/com/yanying/cloak/test/SbfCheck.java) 内置页面 WebCrypto 生成的基准向量，覆盖：
内置密钥 / 自定义口令 / 嵌入口令 / 两者组合 / Unicode 口令的逐字节一致、
VOVO 包装、空文件、跨 4 MB 分块往返、错误提示文案等 42 项检查。
