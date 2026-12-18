# 详细设计：SBF2 / VOVO 文件加密

- **源码**：[`core/Sbf.java`](../../src/com/yanying/cloak/core/Sbf.java)
- **格式规范**：[`docs/algorithms/sbf2.md`](../algorithms/sbf2.md)
- **上层入口**：`MainActivity` 面板 B「SBF2 加密」

## 1. 设计目标

1. **与变电站页面 / APK 的 JS（WebCrypto）实现逐字节互通**，包括头部布局、PBKDF2、分块 GCM、IV/AAD 与 VOVO 包装。
2. **流式处理**：内存占用与文件大小无关，仅保留两个 4 MiB 级缓冲。
3. **单文件自动识别**：加密、解密统一入口；选中文件后自动判断是普通文件、SBF2、VOVO 还是分卷 SBFV。
4. **纯 Java**：仅依赖 `java.security` / `javax.crypto`，可在桌面 JVM 直接测试。

## 2. 类结构与常量

`Sbf` 为 `final` 工具类：

### 2.1 常量

| 常量 | 值 | 说明 |
|---|---|---|
| `VER` | `2` | 容器版本 |
| `CHUNK` | `4 * 1024 * 1024` | 每块明文上限 4 MiB |
| `TAG` | `16` | GCM tag 字节数 |
| `ITER` | `200000` | 有口令时的 PBKDF2 迭代次数 |
| `FLAG_PASS` | `0x02` | 使用口令 |
| `FLAG_EMBED` | `0x04` | 口令写进文件 |
| `VOVO_HEADER` | `16` | VOVO 头长度 |
| `PART_HEADER` | `36` | SBFV 分卷头长度（仅用于识别） |
| `DETECT_PLAIN / SBF / VOVO / PART` | `0..3` | 文件类型探测结果 |
| `PAGE_SECRET` | `"substation.sbf2.7f3a9c1e4b2d8a60"` | 内置密钥种子（公开常量） |
| `MAGIC` / `VOVO_MAGIC` / `PART_MAGIC` | `SBF2` / `VOVO` / `SBFV` | 魔数 |
| `KEY_ALPHABET` | `ABCDEFGHJKLMNPQRSTUVWXYZ23456789` | 随机口令字符集（32 字符，去掉 `0/O/1/I`） |
| `MAX_NAME_LEN` / `MAX_KEY_LEN` | `8192` / `4096` | 头部字段防恶意输入上限 |
| `BUILTIN_KEY` | `SHA-256(PAGE_SECRET + "\|aes-256-gcm")` | 无口令模式密钥（类加载时算一次） |

### 2.2 嵌套类型

| 类型 | 字段 / 方法 | 用途 |
|---|---|---|
| `SbfException` | `extends Exception` | 带中文提示的业务异常 |
| `Progress`（接口） | `void onProgress(long done, long total)` | 加密/解密进度回调，`done` 为已处理明文字节 |
| `Header` | `ver, flags, salt[16], iter, iv[12], name, size, embeddedKey, headerLen, headerBytes` | 解析后的文件头；`headerBytes` 保留给 AAD |
| `Result` | `name, size, totalBytes, flags, embeddedKey, effectiveKey` | 加解密结果元数据 |

### 2.3 公开方法

| 方法 | 职责 |
|---|---|
| `detect(head, len)` | 按「SBFV → VOVO → SBF2 → 普通」顺序识别容器类型 |
| `randomKey(len)` | 生成随机口令（`len<=0` 默认 20），每字节 `& 31` 映射到 32 字符表 |
| `cipherSize(name, size, embeddedKey)` | 计算 SBF2 总字节数（不含 VOVO 头），用于需要预先知道输出大小的场景 |
| `vovoHeader(payloadLen)` | 生成 16 字节 VOVO 头（魔数、版本 1、u64 长度） |
| `encrypt(in, size, name, pass, embedKey, withVovo, out, cb)` | 加密入口；委托给带 `salt, iv` 的重载（测试可注入固定随机数） |
| `encrypt(..., salt, iv)` | 实际加密实现 |
| `decrypt(in, streamSize, pass, out, cb)` | 解密入口，自动剥离 VOVO / 直接接受裸 SBF2 |
| `readHeader(in, payloadSize)` | 从流中解析 SBF2 文件头，返回 `Header` |

## 3. 加密流程（`encrypt`）

```text
1. 校验 size >= 0，否则「文件大小未知」
2. 口令与嵌入策略：
     p        = pass == null ? "" : pass
     embedded = embedKey ? (p.isEmpty() ? randomKey(20) : p) : null
     keyText  = embedded != null ? embedded : (p.isEmpty() ? null : p)
     usePass  = keyText != null
3. 随机数：salt(16B)、iv(12B)；若调用方注入（仅测试）则复用
4. 参数：iter = usePass ? 200000 : 0
         key  = usePass ? PBKDF2-HMAC-SHA256(keyText, salt, iter)
                        : BUILTIN_KEY.clone()
         flags = (usePass ? FLAG_PASS : 0) | (embedKey ? FLAG_EMBED : 0)
5. header = buildHeader(flags, salt, iter, iv, name, size, embedded)
   total  = chunkCount(size) = size <= 0 ? 1 : ceil(size / CHUNK)
   cipherSize = header.length + total*16 + size
6. if withVovo: out.write(vovoHeader(cipherSize))
   out.write(header)
7. bufCap = min(CHUNK, max(1, size)); byte[] buf = new byte[bufCap]
   for i = 0 .. total-1:
       len = min(CHUNK, size - done)
       readFully(in, buf, 0, len)         // 提前 EOF →「文件读取不完整，可能文件被改动」
       每块新建 Cipher("AES/GCM/NoPadding")：
           init(ENCRYPT, key, GCMParameterSpec(128, chunkIv(iv, i)))
           updateAAD(chunkAad(header, i, total))
           ct = doFinal(buf, 0, len)
       out.write(ct); done += len; cb.onProgress(done, size)
8. out.flush()
9. 返回 Result(name, size, written = (withVovo ? 16 : 0) + cipherSize,
                flags, embedded, keyText)
```

设计要点：

- **单次读满一块**：`readFully` 循环读取直到 `len` 字节，防止 `InputStream` 短读导致密文与声明大小不一致。
- **每块新建 `Cipher`**：GCM 模式下重新 `init` 更直观，避免复用对象状态。
- **flags 组合**：`embedKey = true` 时必然 `usePass = true`（口令为空也会生成随机 20 位），所以实际输出只会出现 `0x00`、`0x02`、`0x06` 三种组合。
- **`Result.effectiveKey`**：加密时有口令则记录实际使用的 `keyText`（含自动生成的随机口令），无口令为 `null`。

## 4. 解密流程（`decrypt`）

```text
1. 读取开头 min(36, streamSize) 字节到 pre（readUpTo，允许短读）
2. 若 streamSize < 52 且开头不是 VOVO →「文件太小，不是加密文件」
3. kind = detect(pre, preLen)
   - DETECT_VOVO：payloadSize = streamSize - 16；
       若 preLen > 16，用 SequenceInputStream(pre[16..preLen), in) 接回；
       否则 payloadIn = in
   - DETECT_PART →「这是分卷文件，请选择完整的 .vovo 单文件」
   - DETECT_SBF：payloadSize = streamSize；
       payloadIn = SequenceInputStream(pre[0..preLen), in)（把前 36 字节接回去）
   - 其它 →「不是本工具加密的文件」
4. h = readHeader(payloadIn, payloadSize)
5. 校验 h.ver == 2，否则「版本不支持（vX）」
6. 密钥来源裁决：
     embedded = (h.flags & FLAG_EMBED) != 0
     if embedded && h.iter <= 0 →「文件头损坏」
     if !embedded && h.iter > 0 && (pass == null || pass.isEmpty())
         →「需要输入加密时使用的密钥」
     keyText = embedded ? h.embeddedKey : pass
     key = h.iter > 0 ? PBKDF2(keyText, h.salt, h.iter) : BUILTIN_KEY.clone()
7. 完整性预检：
     total  = chunkCount(h.size)
     expect = h.headerLen + total*16 + h.size
     if payloadSize != expect →「文件不完整，可能传输时被截断」
8. 逐块解密：
     ptBuf = new byte[min(CHUNK, max(1, h.size))]
     ctBuf = new byte[ptBuf.length + 16]
     for i = 0 .. total-1:
         len = min(CHUNK, h.size - done); ctLen = len + 16
         readFully(payloadIn, ctBuf, 0, ctLen)   // 短读 / EOF → 文件不完整
         Cipher.init(DECRYPT, key, GCMParameterSpec(128, chunkIv(h.iv, i)))
         Cipher.updateAAD(chunkAad(h.headerBytes, i, total))
         pLen = doFinal(ctBuf, 0, ctLen, ptBuf, 0)
         // AEADBadTag / BadPadding：
         //   i == 0 →「密钥不对，或文件已损坏」
         //   i  > 0 →「文件已损坏（第 i+1 块校验失败）」
         out.write(ptBuf, 0, pLen); done += len; cb.onProgress(done, h.size)
9. out.flush()
10. 返回 Result(h.name, h.size, streamSize, h.flags,
                 embedded ? h.embeddedKey : null,
                 h.iter > 0 ? keyText : null)
```

关键裁决规则：

- **`EMBED` 优先**：只要文件头带 `EMBED` 标志，就使用头内口令，忽略用户输入。
- **`iter > 0` 且有口令**：走 PBKDF2，迭代次数取文件头中的值（兼容非 200000 的容器）。
- **`iter == 0`**：无论是否输入了口令，都使用内置密钥（与加密端「无口令才 iter=0」对应）。
- **长度先验校验**：在解密前比对 `payloadSize`，截断文件无需等到 GCM 失败即可识别。

## 5. 文件头解析（`readHeader`）

| 步骤 | 行为 |
|---|---|
| 1 | `payloadSize < 52` →「文件太小，不是加密文件」 |
| 2 | 读满 52 字节固定区；前 4 字节不是 `SBF2` →「不是本工具加密的文件」 |
| 3 | 从偏移 40 取 `nameLen`（u32），`> 8192` →「文件头损坏」 |
| 4 | 再读 `nameLen` 字节到 `rest`。因为固定区只覆盖到偏移 51，而头部总长是 `44 + nameLen + 8 = 52 + nameLen` |
| 5 | 若 `flags & FLAG_EMBED`：再读 `u16` 长度 + `keyLen` 字节（`> 4096` → 损坏）；每次读之前都检查剩余 `payloadSize` 是否足够 |
| 6 | 重建 `headerBytes = fixed(52) ‖ rest(nameLen) ‖ [keyLenBytes ‖ keyBytes]`，长度 `headerLen = 52 + nameLen (+ 2 + keyLen)`，供 AAD 使用 |
| 7 | 从 `headerBytes` 取 `name[44 .. 44+nameLen)` 与 `size u64@44+nameLen`；填充 `Header` |
| 8 | 最终要求 `payloadSize >= headerLen + 16`，否则「文件不完整，可能传输时被截断」 |

固定的头部格式表见 [算法文档 · 文件头格式](../algorithms/sbf2.md#2-文件头格式)。

## 6. 分块参数生成

```text
chunkIv(baseIv, idx):
    iv[0..7]  = baseIv[0..7]
    iv[8..11] = u32be(idx)

chunkAad(header, idx, total):
    header ‖ u64be(idx) ‖ u64be(total)
```

- AAD 包含完整文件头（文件名、大小、内嵌口令、salt、iter、iv）。
- 篡改头部任意字段、重排块、删除末尾块都会导致 GCM 认证失败；
  删除末尾块同时也会被第 4 步的长度预检拦截。

## 7. 内存与流式设计

| 阶段 | 主要缓冲 | 峰值 |
|---|---|---|
| 加密 | `buf`（≤4 MiB）+ `doFinal` 返回的 `ct`（≤4 MiB + 16） | 约 8 MiB + JCE 内部状态 |
| 解密 | `ptBuf`（≤4 MiB）+ `ctBuf`（≤4 MiB + 16） | 约 8 MiB + JCE 内部状态 |
| 头部 | `fixed` 52 B + `rest` ≤ `nameLen` + key bytes | 几 KB + `headerBytes` 一份副本（用于每块 AAD） |

- 不使用 `CipherInputStream` / `CipherOutputStream`，因为 GCM 分块需要逐块自定义 IV 与 AAD，并且要精确控制每块边界。
- `SequenceInputStream` 只重放已读的 36 字节前缀，不缓存文件内容。

## 8. 与上层（面板 B）的集成

### 8.1 选文件与自动识别

```text
选中文件（REQ_FILE）
  → docUri / docName / docSize 记录
  → docLocked=false, docPart=false, docDetecting=true
  → detectDocAsync(uri)：worker 中打开输入流，读最多 36 字节
        kind = Sbf.detect(head, n)
        ui.post：
          docLocked = (kind == SBF || kind == VOVO)
          docPart   = (kind == PART)
          docDetecting = false
          updateDocPreview() / refreshAll()
```

- 预览角标显示「普通文件 / 已加密 / 分卷」。
- 主按钮文案：`识别中…` / `加密并保存`（普通文件）/ `解密并还原`（SBF2、VOVO）；
  分卷文件禁用按钮并在提示区说明不支持。

### 8.2 执行加密 / 解密（`startFileCrypt`）

```text
onFileAction() → startFileCrypt(encrypt = !docLocked)
  读取口令 fileKey.trim()；embed = (embedChips 选中「写进文件」)
  hideResult(); setBusy(actFile); progress(2, ...)
  worker.execute:
    openDocInput(uri, sizeBox, tmpBox)
      - 已知大小：直接 openInputStream
      - 大小未知：流式写入 cache/share/in_<ts>.tmp（64 KiB 缓冲），量出总长后返回 FileInputStream
    encrypt:
      输出 cache/share/<sanitized name>.vovo（BufferedOutputStream 64 KiB）
      Sbf.encrypt(in, size, name, pass, embed, withVovo=true, out,
                  (done,total) -> progress(4 + 93*done/total, "加密中"))
      ui.post：结果卡（大小变化、AES-256-GCM、密钥模式）
    decrypt:
      输出临时 dec_<ts>.bin → Sbf.decrypt(...)
      outName = sanitizeFileName(r.name 或 restored.bin)
      newCacheFile(outName) 去重后 rename 临时文件
      video → videoFrame(900) + videoDuration
      image/* → imagePreview（PNG 优先流式缩略图，否则 decodeCapped + thumb）
      ui.post：结果卡（原大小、密钥来源、预览/播放）
    catch：关闭输出、删除半成品、fail(t)
    finally：关闭输入、删除大小未知时的临时输入文件
```

- **进度映射**：`4 + 93 × done / total`，上限 99，剩余 1% 留给收尾。
- **文件名安全**：`sanitizeFileName` 替换 `\ / : * ? " < > |` 为 `_`、去掉开头的点、截断到 120 字符、空则 `restored.bin`；
  `newCacheFile` 自动追加 `_1`、`_2`… 避免覆盖。
- **密钥模式文案**：
  - 加密结果：`r.embeddedKey != null` →「密钥已写进文件」；`r.effectiveKey != null` →「自定义密钥」；否则「内置密钥」。
  - 解密结果：`r.embeddedKey != null` →「使用包内密钥」；`r.effectiveKey != null` →「自定义密钥」；否则「内置密钥」。

## 9. 错误提示汇总

| 触发条件 | 提示 |
|---|---|
| `size < 0` | 文件大小未知 |
| 输入文件小于 52 字节且非 VOVO | 文件太小，不是加密文件 |
| 头部 / 密文读取不足 | 文件不完整，可能传输时被截断 |
| 魔数为 `SBFV` | 这是分卷文件，请选择完整的 .vovo 单文件 |
| 魔数不匹配 | 不是本工具加密的文件 |
| 版本非 2 | 版本不支持（vX） |
| 字段越界 / iter 非法 | 文件头损坏 |
| 有口令容器未输入口令 | 需要输入加密时使用的密钥 |
| 首块 GCM 认证失败 | 密钥不对，或文件已损坏 |
| 后续块 GCM 认证失败 | 文件已损坏（第 N 块校验失败） |
| 加密时输入流提前结束 | 文件读取不完整，可能文件被改动 |

## 10. 性能特征

- 时间：加密/解密主要开销为 AES-GCM 与 PBKDF2（20 万次 HMAC-SHA256，仅在有口令时执行一次）。
- 空间：`O(CHUNK)`，与文件大小无关；大文件（GB 级）可直接流式处理。
- 每次 `onProgress` 每 4 MiB 触发一次，上层用于刷新按钮进度。

## 11. 测试设计

[`test/com/yanying/cloak/test/SbfCheck.java`](../../test/com/yanying/cloak/test/SbfCheck.java) 内置页面 WebCrypto 用固定 salt/iv 生成的基准密文：

| 分组 | 覆盖点 |
|---|---|
| 基准矩阵 | `builtin` / `pass` / `embed` / `passembed` / `unicode`：Java 加密 == JS 密文逐字节一致、flags 一致、`cipherSize` 一致、Java 解密 JS 输出且文件名还原 |
| VOVO | 16 字节头长度、魔数、`detect` 识别、带 VOVO 自动用包内密钥解密 |
| 错误与边界 | 错误密钥文案、缺密钥文案、截断文案、篡改密文文案、普通文件识别 `DETECT_PLAIN`、`SBFV` 识别 `DETECT_PART` |
| 随机口令 | 长度 20、字符集限制；`embed + 空口令` 自动生成并可直接解密 |
| 空文件 | `size=0` 加密输出 1 个 16 字节 tag，往返还原文件名与 0 字节 |
| 跨块 | `CHUNK + 123` 字节往返一致、`Result.size` 正确 |

所有基准向量都硬编码在测试中，修改 `Sbf` 的头部布局、AAD、IV 或 PBKDF2 会直接导致这些测试失败。
