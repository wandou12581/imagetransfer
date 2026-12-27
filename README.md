# 图片传输（Image Transfer）

> **代码由 AI 编写。** 媒体传输协议参考并复刻自 [AtomChat](https://github.com/NoWordz/AtomChat-Mod)（MIT），
> 渲染借 [ChatImage](https://github.com/kitUIN/ChatImage)（MIT）。本仓库保留相应署名与许可。

## 简介

一个 jar 同时是服务端和客户端：服务端按内容 id 把图片落盘托管，客户端把本地图片上传成短链并在聊天栏里显示、缓存。

> 支持 **Minecraft 1.20.5–1.20.6** 与 **1.21–1.21.1**（Fabric），同一 MC 段共用一个 jar。当前版本 **1.5.9**。
>
> | MC 版本         | jar                                            | ChatImage             | FabricTailor（可选） |
> | --------------- | ---------------------------------------------- | --------------------- | -------------------- |
> | 1.20.5 / 1.20.6 | `ImageTransfer-1.20.5+1.20.6-fabric-1.5.9.jar` | `1.4.7+1.20.5+fabric` | `2.4.2`              |
> | 1.21 / 1.21.1   | `ImageTransfer-1.21+1.21.1-fabric-1.5.9.jar`   | `1.4.7+1.21+fabric`   | `2.5.0`              |

- **服务端**：内容寻址存储 + 按 tick 预算出站限速，只走游戏连接，不开 HTTP 端口；接图床时由服务端主动出站上传，客户端仍可回退中继；
- **客户端**：拖拽 / 粘贴 / 手打路径都能发；普通发送由服务端决定走图床外链或 `file:///image_relay/<id>.<ext>` 中继，另支持 `/img send` 私发与 `/img relay` 强制中继；
- **渲染**：装了 [ChatImage](https://github.com/kitUIN/ChatImage) 时借它内联显示；没装时进入“文本模式”，用按钮接收/拒收（带超时）。
- **加密**：1.5.x 起图传加密默认开启，内置公开默认密钥免配对；仅游戏服图片通道加密，图床外链、聊天和磁盘不加密。

## 快速开始

- 服务端（或者开房间的人）安装 [Image Transfer](https://github.com/wandou12581/imagetransfer) +  [[CI]聊天栏图片显示](https://github.com/kitUIN/ChatImage) + [Fabric Tailor](https://github.com/samolego/FabricTailor) 这三个模组

- 客户端（就是进房间的玩家）安装 [Image Transfer](https://github.com/wandou12581/imagetransfer) +  [[CI]聊天栏图片显示](https://github.com/kitUIN/ChatImage) 这两个模组

- 按（T）打开聊天栏，将你要发送的图片拖入到聊天栏中，回车 ↵

  <img title="" src="https://raw.githubusercontent.com/wandou12581/imagetransfer/refs/heads/1.0.0/img/up.gif" alt="" width="516" data-align="center" />

## 安装

| 端         | 模组                                                                                                                |
| ---------- | ------------------------------------------------------------------------------------------------------------------- |
| 服务端     | 本模组（一个 jar）；想用皮肤切换再加 **[FabricTailor](https://github.com/samolego/FabricTailor)**（可选，LGPL-3.0） |
| 客户端     | 本模组 + [ChatImage](https://github.com/kitUIN/ChatImage)（可选；装了体验更好）                                     |
| 原版客户端 | 能进服，看到 `[[CICode,url=file:///image_relay/…]]` 文本（服务端会私聊提示安装）                                    |

> 本模组不会打包 [FabricTailor](https://github.com/samolego/FabricTailor)，也不会把玩家给的路径交给它：皮肤由服务端自己落盘到
> `imagetransfer/server/skin/<uuid>/`，只把固定路径传给 [FabricTailor](https://github.com/samolego/FabricTailor) 的公开 API。

单人和“对局域网开放”时，开世界的玩家 JVM 就是服务端，不需要额外装服。

## 三种客户端模式

本模组主要是与 [[CI]聊天栏图片显示](https://github.com/kitUIN/ChatImage) 配合使用，来实现本地图片显示

### A. 装了 [ChatImage](https://github.com/kitUIN/ChatImage)（推荐）

<img title="" src="https://raw.githubusercontent.com/wandou12581/imagetransfer/refs/heads/1.0.0/img/img.png" alt="img" data-align="center" width="491" />

- 图片消息内联显示**预览图**（约 100–200 KB），hover/GIF/查看器都由 ChatImage 负责；

- 每条图片消息后有一行绿色 **`[下载原图]`**（悬浮提示 `原图较大，下载会缓慢`），点了才下载原图；

- 下载完成后显示：

  ```
  [图传] 原图下载完成： [图片] [复制路径]
  ```

  原图以 CICode 形式重新渲染一次，`[复制路径]` 复制真实缓存路径；

- 缩略图加载失败会提示 `[图传] 图片加载失败：<短码> [重试]`；点击后立即显示 `[图传] 正在重新加载图片...`，成功（图床恢复或回落服务端中继）后会重新发送一次图片消息（CICode），仍失败重新给 `[重试]`，图片缺失提示 `图片已丢失：<短码>`；

- 原图下载失败会提示原因并带 `[重试]`；成功后再点显示「重复操作」。

### B. 没装 [ChatImage](https://github.com/kitUIN/ChatImage)

收到的图片消息变成：

```
[图片 xxxxxxxx] [接收] [原图] [拒收]
```

<img src="https://raw.githubusercontent.com/wandou12581/imagetransfer/refs/heads/1.0.0/img/txt.png" title="" alt="txt" data-align="center" />

- `[接收]`：下载预览；
- `[原图]`：下载完整原图（较慢、较大）；
- `[拒收]`：不下载；

<img title="" src="https://raw.githubusercontent.com/wandou12581/imagetransfer/refs/heads/1.0.0/img/txt2.gif" alt="txt2" data-align="center" width="482" />

- 三个按钮共享一条消息的状态：第一次操作后进入终态，再点任意按钮都是灰色「重复操作」；

- 文本模式消息受 `textModeTimeoutSeconds` 限时（默认 15 秒，0 = 不限时）：超时提示 `[图传] 操作超时`，默认按 `textModeTimeoutAction = reject` 处理（可在 `client.conf` 设为 `accept` 自动接收预览）；超时后再点任意按钮显示「重复操作」；

- 下载失败保持可重试，失败提示带 `[重试]`，重试 1.5 秒冷却；ChatImage 的 `[下载原图]` 暂不设超时；

### C.[Image Transfer](https://github.com/wandou12581/imagetransfer) 和 [ChatImage](https://github.com/kitUIN/ChatImage) 都没装

如果这两个模组都没装，也能正常连接服务器，但接收到的图片消息则会变为：

<img title="" src="https://raw.githubusercontent.com/wandou12581/imagetransfer/refs/heads/1.0.0/img/Warning.png" alt="" data-align="center" width="569" />

## 传图

<img title="" src="https://raw.githubusercontent.com/wandou12581/imagetransfer/refs/heads/1.0.0/img/upload.gif" alt="upload" data-align="center" width="466" />

1. **拖拽**图片文件进聊天窗口；
2. **Ctrl+V** 粘贴（[ChatImage](https://github.com/kitUIN/ChatImage) 提供的入口）；
3. 手打/粘贴 CICode 里的本地路径；
4. `/imagetransfer upload <绝对路径>`（简写 `/img upload <路径>`）。

四种都会在发送前被拦下：读文件 → 上传（顺带生成预览）→ 替换成短链 → 再发出。
上传中显示「上传中 N/M」（文本模式拖图也会即时显示 `[图传] 上传中… <文件名>`）；失败红色提示且整条消息不发。

## 截图发送（1.1.2 起）

<img title="" src="https://raw.githubusercontent.com/wandou12581/imagetransfer/refs/heads/1.0.0/img/screenshot.gif" alt="" data-align="center" width="572" />

- 截图仍由**原版 F2**完成，不接管保存逻辑；
- 原版「已保存截图…」消息末尾内嵌绿色 `[发送截图]`（悬浮：发送这张截图到聊天栏）和黄色 `[复制路径]`（悬浮：复制截图路径；只复制，不发送）；
- 点击执行 `/it shot`，走与普通图片相同的上传链路（预览 + 限速 + 缓存），成功后发出 relay 短链；
- 每张截图**只能发一次**：状态 `READY → SENDING → SENT`，重复点击只在聊天栏提示「这张截图已经发送过了」；
- 备注：`ScreenshotMixin` 在 `Screenshot._grab` 的 Consumer 里只记路径（`TranslatableContents.getArgs()` 里的 `OPEN_FILE`），
  `ChatMessageMixin` 在三参 `addMessage`（[ChatImage](https://github.com/kitUIN/ChatImage) 重建之后）才追加按钮，否则会被 [ChatImage](https://github.com/kitUIN/ChatImage) 重建消息丢掉。

## 皮肤上传（1.2.0，需服务端装 [FabricTailor](https://github.com/samolego/FabricTailor)）

<img title="" src="https://raw.githubusercontent.com/wandou12581/imagetransfer/refs/heads/1.0.0/img/skin.gif" alt="" data-align="center" width="475" />

- 客户端读 PNG 头识别 **64×64 / 128×128**（排除 APNG），命中后先问：

  ```
  [图传] 检测到皮肤文件（64×64）： [按皮肤处理] [按图片发送]
  ```

  `[按皮肤处理]` 天蓝、`[按图片发送]` 绿色；5 分钟未选自动失效；

- 按皮肤上传后只给本人发：

  ```
  [图传] 皮肤已上传 [使用classic皮肤] [使用slim皮肤]
  ```

- `/imagetransfer skin list [页码]`：列出本人全部皮肤，**每页 5 条、从新到旧**，每条带两个模型按钮和上传日期；
  文件名显示时**去掉 `.png`**（否则会被 ChatImage 当图片路径解析），完整名在悬浮提示里；

- `/imagetransfer skin use <token> <classic|slim>`：token 有效期 10 分钟，期间可反复切换，仅本人可用；

- 存储：`imagetransfer/server/skin/<uuid>/<清洗后原名>_<hash8>.png` + `index.json`；

- 默认每人保留 **10 张**、总量 64 MB、**永久保留**（`skinTtlDays=0`）；

- 限制：只拦截单文件发送；一条消息里混了多张图时不做皮肤识别。

```
<游戏/服务端目录>/imagetransfer/
    server/
        media/            服务端内容库（文件名 = 内容 id）
        media/previews/   预览图（随原图清理）
        relay/            旧 ChatImage 兼容中转（data / pinned / parts / index.json）
        skin/<uuid>/      玩家上传的皮肤（PNG + index.json）
        host-index.json   图床短码 → 媒体 id / 预览外链 / 原图外链（默认保留 30 天）
        private-index.json 私发 ACL：媒体/图床短码 → owner + recipients
    client/
        cache/            客户端磁盘缓存（data / index.json）
        crypto-keys.json  客户端按服务器记住的图传密钥（手动 / 记住的密钥，不含默认密钥）
config/imagetransfer/
    server.conf           服务端配置
    client.conf           客户端配置
```

旧目录（`image-relay/`、`image-relay-media/`、`image-cache/`、`imagetransfer/{media,relay,cache}`）启动时自动迁移；旧的 `imagerelay.conf` / `image-cache.conf` 会复制到新位置后删除。

## 图床（1.3.0 起）

服务端 `server.conf` 的 `imageHost.*` 可接第三方图床；**设了图床服务端就走图床。新协议只对支持的新客户端发送，旧客户端仍走中继。

配置键完整保留在 `server.conf`（含注释）；仅配置文件可改的键、默认值和示例看注释即可。`timeoutMs`、`maxAttempts`、`retryBackoffMs`、`publishTimeoutSeconds`、`queueCapacity` 可用 `/imagetransfer server set` 修改。

- **1.5.x 优化**：图床支持附加表单字段、`json|text|auto` 响应和可选 `[ ]` 列表写法（详见 `server.conf` 注释）；失败日志带脱敏原因；`indexRetentionDays` 默认 30（host-index R 天、private-index R+1 天，0 不清理）。
- 客户端把原图/预览交给服务端，服务端保留并异步发布图床，外链 + 短码写入 `imagetransfer/server/host-index.json`；同一图片复用已有外链，不重复上传。
- 消息用带 `#it=<短码>` 的图床外链显示缩略图，消息后统一 `[下载原图]`；回落顺序：图床原图 → 服务端原图 → 服务端预览 → `图片已丢失`；无预览时用原图外链当缩略图。
- 图床失败（重试/退避/熔断后）静默回退 `file:///image_relay/<id>` 中继；上传超时不自动重试，仅连接/DNS/TLS 失败和 HTTP 408/429/503 等按 `maxAttempts` 重试。
- 缩略图加载失败：`[图传] 图片加载失败：<短码> [重试]` → 点击后 `[图传] 正在重新加载图片...`；成功（或回落服务端中继）会重发一次图片消息，仍失败重新给 `[重试]`，缺失提示 `图片已丢失`。
- 无 ChatImage 时图床消息为 `[图片 <短码>] [接收] [原图] [拒收]`，自动按“图床 → 服务端”回落；OP 可用 `/imagetransfer host test` 验证图床，发布成功/复用/无预览仅原图都会记 INFO 日志。

## 私发与强制中继（1.4.0-beta）

`/img` 与 `/imagetransfer` 同步支持（仅单张；路径可含空格/反斜杠，支持引号或 `file:///` 前缀）：

```
/img send <玩家> <图片路径>          私发：图床可用走图床，否则回落 relay
/img relay <图片路径>                 强制中继，公开发全服
/img relay send <玩家> <图片路径>     强制中继，私发给指定玩家
```

- 玩家名 Tab 补全；三条命令由客户端本地处理，不影响 `/img server ...` 等原服务端子命令；目标须在线且为支持私发的新客户端。
- 发送者只看到灰白斜体 `（[图传] 已悄悄发给 <玩家>）`，不显示图片、不产生公屏消息；接收者看到灰白斜体 `（<发送者>悄悄地说）： ` 后接图片/按钮。失败提示 `[图传] 上传失败: <原因>`。
- 拖拽填路径：输入框以 `/img send <玩家> `、`/img relay `、`/img relay send <玩家> `（或 `/imagetransfer` 同款）开头且**末尾已有空格**时才追加单张路径，不自动发送；无空格提示 `[图传] 需要在玩家名尾部添加空格`，多张/非图片/超长有对应提示；普通聊天拖拽保持原行为。
- 私密性：`/img send` 走图床时外链本身公开（仅限制 `HostLookup` 为双方、消息不广播）；严格限制访问用 `/img relay send`，服务端在 `imagetransfer/server/private-index.json` 记录 owner/recipients，只允许双方下载。未做 `/tell`、`/msg`、`/w` 集成和离线 PSK 加密。

## 图传加密（1.5.x）

**仅游戏服图片通道加密**：只加密**客户端 ↔ 游戏服的图片字节**（上传/下载分块、皮肤上传）；图床外链、聊天/CICode/元数据、磁盘文件不加密。外链照常直连，只有走服务端中继/回落时才需解锁。此说明只放在服务端日志、README 和配置注释里，不进玩家聊天栏。

1.5.x 默认开启并使用内置公开默认密钥，进服自动验证免配对。默认密钥随模组分发、公开可见，**仅用于免配对，不是保密密钥**；需要保密请用 `/img server key reset` 换随机密钥，并只告知可信托管玩家。

- **服务端**：`imageCrypto.enabled` 默认开启（旧配置首次加载强制开启一次，之后可手动关闭）；`imageCrypto.key` 缺失/非法时回退内置默认密钥，已有合法自定义密钥保留。reset 换随机密钥；RDS 恢复“开启加密 + 默认密钥”。
- **客户端**：`client.conf` 的 `imageCryptoKey` 固定为默认密钥（不要更改；误删/改坏会自愈）；自定义密钥走 `/img key`，按服务器记住在 `crypto-keys.json`。
- **自动验证**：记住的密钥优先，失败后清除并回落默认密钥；默认成功不写入 `crypto-keys.json`、**不弹聊天提示，只写客户端日志**；默认失败/超时静默（reset 后失败仍显示重置提示）。手动/记住密钥成功仍提示 `密钥已验证` / `续传图片中...`；密钥重置时在途流中止，不自动继续。
- **提示与队列**：未解锁时每张新图提示一次，点击 `[输入密钥]` 预填 `/img key `；解锁前上传/下载排队，解锁后继续。每人队列上限默认 8（不含正在传输，满了静默丢最旧）；续传上传相邻约 2 秒，窗口内手动上传也并入队列。
- 开启加密后旧客户端只能正常游玩不能图传；`/img relay`、`/img relay send` 同样受保护，`/img send` 图床外链仍公开；旧 ChatImage 兼容中转加密不做。

```text
/img key <密钥>                 本地命令；成功后按服务器记住
/img server key list|reset      查看 / 重置随机密钥（权限 4）
/img server RDS                 恢复默认（开启加密 + 默认密钥，权限 4）
/img client RDS                 客户端恢复默认并清除记住密钥
```

## 命令

### 游戏内（无需 OP）

```
/imagetransfer upload <绝对路径>     上传并发一张图（简写 /img upload <路径>）
/imagetransfer send <玩家> <图片路径>   私发图片（简写 /img send ...）
/imagetransfer relay <图片路径>        强制服务端中继，公开发全服（简写 /img relay ...）
/imagetransfer relay send <玩家> <图片路径>  强制服务端中继，私发（简写 /img relay send ...）
/imagetransfer skin list [页码]      分页列出本人皮肤（每页 5 条）
/imagetransfer skin use <token> <classic|slim>   切换皮肤（由按钮触发）
/imagetransfer client set <key> <value>
/imagetransfer client list
/imagetransfer client reload
```

按钮内部使用 `/it accept|full|reject|dl <id> <token>`、`/it shot`、`/it skin|image <token>`，玩家一般不需要手打。

### 服务端（需要 OP 权限，同样可用简写 /img）

```
/imagetransfer status                              查看中转与图床状态
/imagetransfer gc                                  手动清理旧中转
/imagetransfer pin <url>                           把某张图标记为 pinned
/imagetransfer selftest                            旧中转自检
/imagetransfer reload                              重载 server.conf
/imagetransfer host test                           上传 1x1 测试图验证图床配置（结果记日志）
/imagetransfer server set <key> <value>            在线修改服务端配置
/imagetransfer server list                         列出可热改的服务端配置
/imagetransfer server reload                       重载 server.conf
```

> 提示：`/imagetransfer` 与 `/img` 是同一棵命令树；`send`、`relay`、`relay send` 由客户端本地处理（不发给服务端命令树）；客户端动作（upload / client *）不需要 OP，服务端动作（server * / status / gc / pin / selftest / host test）需要权限 2。

## 可在线修改的配置

### 客户端（5 项，无需 OP）

| key                      | 显示名           |
| ------------------------ | ---------------- |
| `maxTotalGB`             | 缓存上限(GB)     |
| `ttlDays`                | 缓存保留天数     |
| `maxFileMB`              | 单图上限(MB)     |
| `minFreeDiskGB`          | 最小剩余空间(GB) |
| `textModeTimeoutSeconds` | 文本模式超时(秒) |

### 服务端（25 项，含 imageHost 运行参数，需要 OP 权限）

| key                               | 显示名                 |
| --------------------------------- | ---------------------- |
| `maxImageMB`                      | 单图上限(MB)           |
| `mediaKbpsTotal`                  | 媒体总出口限速(Kbps)   |
| `mediaKbpsPerViewer`              | 媒体单人限速(Kbps)     |
| `ttlDays`                         | 图片保存天数           |
| `maxTotalGB`                      | 磁盘容量上限(GB)       |
| `maxChunksPerImage`               | 单图分块上限           |
| `serverToClientKbps`              | 中转单人限速(Kbps)     |
| `perPlayerTotalKbps`              | 玩家总限速(Kbps)       |
| `globalKbps`                      | 全服总限速(Kbps)       |
| `chunkBytes`                      | 分块字节数             |
| `maxSendsPerMinute`               | 每分钟上传次数         |
| `concurrentUploadsPerPlayer`      | 每人并发上传数         |
| `skinMaxKB`                       | 皮肤文件上限(KB)       |
| `skinUploadCooldownSeconds`       | 皮肤上传冷却(秒)       |
| `skinTokenMinutes`                | 皮肤切换有效期(分钟)   |
| `skinTtlDays`                     | 皮肤保留天数（0=永久） |
| `skinMaxTotalMB`                  | 皮肤总容量上限(MB)     |
| `imageHost.timeoutMs`             | 图床单次超时(毫秒)     |
| `imageHost.maxAttempts`           | 图床重试次数           |
| `imageHost.retryBackoffMs`        | 图床重试退避(毫秒)     |
| `imageHost.publishTimeoutSeconds` | 图床发布等待(秒)       |
| `imageHost.queueCapacity`         | 图床发布队列容量       |
| `indexRetentionDays`              | 索引保留天数           |
| `queueMaxUpload`                  | 每人排队上传上限       |
| `queueMaxDownload`                | 每人排队下载上限       |

- `client set/list` 由服务端转发给发起者客户端执行，不需要 OP；
- 客户端 `imageCryptoKey` 是内置默认密钥，不在 `client set/list` 中，也不要手动更改；
- `cachePath`（客户端）和 `storagePath`（服务端）改动需要重启。

## 预览与限速

- 发送端用 ImageIO 生成预览：最长边 1280、JPEG q80；原图小于 `previewMinKB` 或解码失败则只传原图；
- 预览存 `server/media/previews/<原图id>.<ext>`，随原图一起清理；
- 服务端出站限速：每 tick 按预算发 24 KiB 块，全局桶 + 每人桶 + 轮询；
  默认 `mediaKbpsTotal = 2048`、`mediaKbpsPerViewer = 512`（0 = 不限）；
- 1 MB 原图 @512 Kbps 约 17 秒，客户端会显示预计耗时。

## 协议（独立通道，不与 `chatimage:*` 冲突）

```
C2S image_relay:media_upload_start / _chunk / _finish  →  S2C media_upload_result
C2S image_relay:media_fetch(id)                        →  S2C media_meta + media_data… 或 media_missing
C2S image_relay:media_preview(id)                      →  S2C media_meta(preview) + media_data… / missing
C2S image_relay:skin_upload(name, bytes)                （皮肤单包上传，大小上限 skinMaxKB）
S2C image_relay:client_reload / client_config_set / client_config_list / client_upload
S2C image_relay:crypto_hello / crypto_result / key_required / crypto_reset / client_reset_config / queue_limits
C2S image_relay:crypto_proof
C2S image_relay:upload_options                          （本次上传 relayOnly / privateSend 标记）
C2S image_relay:private_image_send(id, shortCode, text) → 仅目标 private_image_notice；仅发送者 private_image_result
S2C image_relay:host_hello / host_info / host_no_preview；C2S/S2C host_lookup / host_lookup_resp
```

- `mediaId = <64 位 hex sha256>.<ext>`（扩展名由魔数判定：png/jpg/gif/webp/bmp）；
- 分块 24 KiB，落盘 `tmp` + 原子移动，同一张图只存一份；
- 清理：512 MB + 7 天（按 mtime，访问不续期）；私发 ACL 随对应保留期清理；
- 每玩家 1.5 秒上传冷却（预览上传豁免）、最多 4 个并发、超时/断线自动回收。

## 从源码构建

需要 JDK 21 和仅编译期依赖（不入库，见 `libs/README.txt`）：

```
libs/ChatImage-1.4.7+1.20.5+fabric.jar
libs/ChatImage-1.4.7+1.21+fabric.jar
libs/ChatImageCode-0.12.2.jar
```

```bash
./gradlew buildAll
# 产物：
# versions/1.20.5/build/libs/ImageTransfer-1.20.5+1.20.6-fabric-1.5.9.jar
# versions/1.21/build/libs/ImageTransfer-1.21+1.21.1-fabric-1.5.9.jar
```

工程为多版本结构：共享源码在 `src/main/java`，各 MC 版本的 `build.gradle` 与差异文件（`DropMixin`、`ScreenshotMixin`、`UiBackend`、`IdsBackend`）在 `versions/<mc>/` 下。

## 备注

1. 预览只对 >1280px 的图缩小尺寸；小图预览只是重新压缩（字节更小，像素不变）；
2. WebP 预览依赖发送端 ImageIO 能否解码，失败则只传原图；
3. [ChatImage](https://github.com/kitUIN/ChatImage) 的兼容依赖 ChatImage 1.4.7 的内部行为（`loadFile`/`sendToServer`），升级 [ChatImage](https://github.com/kitUIN/ChatImage) 可能失效；
4. 服务端媒体 TTL 固定 7 天 / 512 MB，暂不可配；
5. `autoReloadSeconds` 目前只当开关（>0 即每秒检查 mtime），未严格按秒数节流；
6. 旧版 [ChatImage](https://github.com/kitUIN/ChatImage) 兼容中转仍保留，与 `chatimage` 服务端二选一；
7. 图床已通过 `server.conf` 的 `imageHost.*` 实现（客户端不决定是否走图床）；图床外链本身公开可访问，私发只是不广播消息并限制 `HostLookup` 为双方，严格限制访问请用 `/img relay send`；
8. 皮肤切换依赖服务端安装 [FabricTailor](https://github.com/samolego/FabricTailor)（1.20.5/1.20.6 用 2.4.2，1.21/1.21.1 用 2.5.0；新版 API 与旧版都已适配；版本再变可能需更新桥接）；
9. 皮肤只拦截单文件发送；一条消息里混了多张图不会触发皮肤识别；
10. 皮肤列表显示名去掉了 `.png` 后缀（避免被 [ChatImage](https://github.com/kitUIN/ChatImage) 解析），完整名在悬浮提示里。
11. 私发 relay 媒体与图床短码访问限制记录在 `imagetransfer/server/private-index.json`；离线 PSK 加密尚未实现。

## 许可

MIT。第三方组件：[AtomChat](https://github.com/NoWordz/AtomChat-Mod)（MIT）、[ChatImage](https://github.com/kitUIN/ChatImage)（MIT）、[FabricTailor](https://github.com/samolego/FabricTailor)（LGPL-3.0，可选依赖，不随本模组分发），协议/渲染思路来源已在注释与本文标注。
