# 更新记录（0.3.0 → 1.2.2）

> 说明：标 **⚠️ 协议** 的版本新增/修改了自定义网络包，服务端与客户端必须同版本。

## 一句话总览

| 版本 | 主题 |
|---|---|
| 0.3.0-beta | 合并为单 jar「图片传输」，目录/配置统一到 `imagetransfer/` |
| 0.4.0-beta | 没装 ChatImage 时的文本模式、原版拖拽、入库提示 |
| 0.4.1-beta | 目录按端分支、缓存文件正确后缀、自己的图不弹按钮 |
| 0.4.2-beta | 修复旧 `cachePath` 导致的缓存目录回退 |
| 0.4.3-beta | 一次性 token/终态、拒收不删缓存、超时、串行下载 |
| 0.5.0-beta ⚠️ | 压缩预览 + 服务端出口限速 |
| 0.5.1-beta | 修复预览被上传冷却误杀 |
| 0.5.2-beta | 三按钮共享状态机、点击即回执 |
| 0.5.3-beta ⚠️ | 失败可重试、`media_meta` 预估时间 |
| 0.5.4-beta | 磁盘不足单独报错、下载期间暂停超时 |
| 0.6.0-beta | ChatImage 兼容：绿色 `[下载图片]` 只存盘 |
| 0.6.1-beta | 短路径防二次解析、Selftest 钩子 |
| 0.6.2-beta | 修复 Selftest 未接线、假 id 测试法 |
| 0.6.4-beta | 配置热重载 `reload` |
| 0.6.5-beta ⚠️ | 修复客户端命令遮蔽、`client reload` 改服务端转发 |
| 0.6.6-beta | 文本模式失败重试按钮、前缀统一为 `[图传]` |
| 0.6.9/0.6.9.1-beta | ChatImage 模式显示原图（`/full/<id>` + 双键注入） |
| 0.7.0-beta ⚠️ | 游戏内改配置 `client/server set` |
| 0.7.1-beta ⚠️ | Tab 补全、中文提示、`list`、键名中文化 |
| 0.7.2-beta | 去掉重复“已请求…”提示、排序对齐 |
| 0.7.3-beta | `server list` 条目不再带前缀 |
| 0.7.4-beta | `client list` 去掉重复提示 |
| 1.0.0 | 正式版、模组图标 |
| 1.1.0 ⚠️ | 命令统一为 `/imagetransfer`（简写 `/img`） |
| 1.1.1 | 自己发的图提示改天蓝色 |
| 1.1.2-beta | 截图发送：原版消息内嵌 `[发送截图]`（初版） |
| 1.1.3-beta | 截图识别改目录轮询（过渡） |
| 1.1.4-beta | 改 hook `Screenshot._grab`（仍未成功） |
| 1.1.5-beta | 修复：`TranslatableContents` 参数 + 三参 `addMessage` 追加 + 一次性发送 |
| 1.1.6-beta ⚠️ | 截图状态进聊天栏、`[图传]` 灰白前缀、上传提示黄色、悬浮文案 |
| 1.2.0 ⚠️ | 皮肤识别/上传/列表/切换（FabricTailor 可选依赖），配置 17 键 |
| 1.2.1 | 皮肤列表显示名去 `.png`，避免 ChatImage 二次解析 |
| 1.2.1（1.21–1.21.1 兼容） | `fabric.mod.json` 的 minecraft 约束放宽为 1.21 / 1.21.1；产物改名 `ImageTransfer-1.21+1.21.1-fabric-1.2.1.jar` |
| 1.2.1（1.20.5–1.20.6 支持 / 多模块） | 改为 `versions/` 多模块；新增 `ImageTransfer-1.20.5+1.20.6-fabric-1.2.1.jar`；`Ui`/`Ids` 收口，`DropMixin`/`ScreenshotMixin` 按版本放；`fabric.mod.json` 用 `${minecraft_versions}` 占位 |
| 1.2.2 ⚠️ | 内存优化：上传前先查文件大小、同图多观看者共享字节 + 下载会话上限、token/状态表定期清理 |

## 详细

### 0.3.x —— 合并与归位
- 单 jar 双端（`environment: "*"`，main=ImageRelay，client=ImageCacheMod），mod 名改为「图片传输（Image Transfer）」；
- 目录统一小写：`imagetransfer/{media,relay,cache}`；配置迁到 `config/imagetransfer/{server,client}.conf`；
- 旧目录/旧配置自动迁移（move 优先、失败复制后删旧）；
- 失败提示红色、成功绿色。

### 0.4.x —— 没装 ChatImage 也能用
- 服务端入库时私聊提示“没装本模组”的在线玩家；
- 文本模式：`[图片 xxxxxxxx] [接收] [拒收]`，客户端命令 `/it accept|reject`；
- 接收后提示路径，点路径用原版 `OPEN_FILE` 打开文件夹，`[复制路径]` 用 `COPY_TO_CLIPBOARD`；
- 没装 ChatImage 也能拖拽发送（拦 `MouseHandler#onDrop`）；
- 0.4.1：目录按端分支 `server/{media,relay}`、`client/cache`；缓存文件按魔数后缀；自己的图显示“（你发送的）”不弹按钮；
- 0.4.2：`CacheConfig.normalize()` 修复旧 `cachePath` 值；
- 0.4.3：每条消息一次性 token、首操作即终态、重复点击「重复操作」、拒收不删缓存、超时可配、串行下载队列。

### 0.5.x —— 预览、限速、可靠性
- 发送端 ImageIO 生成预览（最长边 1280、JPEG q80），存 `server/media/previews/<原图id>.<ext>`；
- 接收端先取 `media_preview`，无预览回落原图；
- 服务端出口限速：`MediaSender` 每 tick 按预算发 24 KiB 块，默认总 2 Mbps / 每人 512 Kbps；
- 0.5.1：预览上传豁免 1.5 秒上传冷却（否则预览全被拒）；
- 0.5.2：三按钮共享状态机 `PENDING→PREVIEW→FULL`、拒收进 `REJECTED` 终态；点击即回执；
- 0.5.3：成功才落状态、失败可重试、失败文案分类；`media_meta` 显示原图预计耗时；
- 0.5.4：区分“磁盘空间不足”，下载期间暂停消息超时。

### 0.6.x —— ChatImage 兼容与稳定性
- 0.6.0：ChatImage 模式每条图片消息后一行绿色 `[下载图片]`，点击只下载原图存盘（不渲染），同 id 2 秒去重；预留 `MediaSource` 图床接口；
- 0.6.1：路径提示改短路径，避免 ChatImage 把 `.png` 路径二次解析成 `[图片]`；
- 0.6.2：修复 Selftest 钩子未接线；
- 0.6.4：配置热重载 `/imagerelay server reload` / `client reload`；
- 0.6.5：修复“客户端同根命令遮蔽服务端命令树”，`client reload` 改为服务端发 `client_reload`；
- 0.6.6：文本模式失败也带 `[重试]`（重试原动作）；所有可见前缀 `[图片缓存]`→`[图传]`；
- 0.6.9.x：ChatImage 模式下载完成后显示 `[图传] 原图下载完成： [图片] [复制路径]`，CICode 用 `file:///image_relay/full/<id>`，并做 `file:///…` 与 `\image_relay\full\…` 双键注入。

### 0.7.x —— 在线配置
- 0.7.0：`/imagerelay client set`（5 键，免 OP，服务端转发）与 `/imagerelay server set`（12 键，权限 2）；
- 0.7.1：Tab 补全、中文名提示、`list`、越界显示实际生效值；服务端 `ttlDays`=图片保存天数、`maxTotalGB`=磁盘容量上限(GB)；
- 0.7.2~0.7.4：去掉重复的“已请求客户端…”提示，`list` 与 Tab 排序统一为 key 字母序，`server list` 条目不再逐行带前缀。

### 1.0.0 —— 正式版
- 模组图标 `assets/image_transfer/icon.png`（128×128，由用户桌面图标居中裁剪）；
- jar 约 189 KB；协议同 0.7.4；
- GitHub 分支 `1.0.0` 已推送（README 未推）。

### 1.1.x —— 命令统一
- 0.7 的 `/imagerelay` 全部改为 `/imagetransfer`，并注册 `/img` 作为同一棵树的简写；
- 权限修正：`upload`、`client *` 无需 OP；`server *`、`status/gc/pin/selftest` 需权限 2；
- `/img <路径>` 上传改为 `/imagetransfer upload <路径>`（服务端发 `client_upload` 让客户端读文件上传）；
- 1.1.1：自己发图提示 `[图片 …（你发送的）]` 由深灰改为天蓝（AQUA）。

### 1.1.2 ~ 1.1.6 —— 截图发送与消息样式
- 原版 F2 截图消息末尾内嵌绿色 `[发送截图]`，点击 `/it shot` 走自己的上传链路；
- 识别路径：`Screenshot._grab` 的 `Consumer` 只记路径（遍历 `TranslatableContents.getArgs()` 找 `OPEN_FILE`）；
  按钮在 ChatImage 重建之后（三参 `addMessage`）再追加，避免被重建丢弃；
- 一次性发送：`READY → SENDING → SENT`，重复点击只在聊天栏提示；
- 1.1.6：截图状态消息从 action bar 改回聊天栏；新增 `ChatPrefix`，所有 `[图传]` 前缀统一灰白、正文按语义上色；
  上传提示「上传中 N/M」「上传中… 文件名」改黄色；截图按钮悬浮文案改为「发送这张截图到聊天栏」。

### 1.2.x —— 皮肤识别与切换
- 客户端只读 PNG IHDR（64×64 / 128×128，排除 APNG），命中后先选择 `[按皮肤处理] [按图片发送]`；
- `skin_upload(name, bytes)` 单包上传；服务端存 `imagetransfer/server/skin/<uuid>/<清洗后原名>_<hash8>.png` + `index.json`；
- 上传成功只给本人发 `皮肤已上传 [使用classic皮肤] [使用slim皮肤]`（classic 橙、slim 天蓝）；
- `/imagetransfer skin list [页码]` 每页 5 条、从新到旧、每条带切换按钮与日期；`skin use <token> <classic|slim>` token 10 分钟、可反复切换、仅本人；
- 删除皮肤一律写 WARN 日志；默认每人 10 张、永久保留（`skinTtlDays=0`）、总量 64 MB；
- 配置新增 7 项：`skinEnabled/skinMaxKB/skinUploadCooldownSeconds/skinTokenMinutes/skinTtlDays/skinMaxTotalMB/skinMaxPerPlayer`
  （其中 `skinMaxKB`、`skinUploadCooldownSeconds`、`skinTokenMinutes`、`skinTtlDays`、`skinMaxTotalMB` 进命令，服务端可改键 12 → 17；`skinEnabled`、`skinMaxPerPlayer` 与客户端 `skinDetectEnabled` 仅配置文件）；
- 反射桥接 FabricTailor，兼容 2.5.0（`setSkinFromFile`+`setSkin`）与新版（`setSkinFromFileResult`+`setSkinResult`）；
- 1.2.1：列表显示名去掉 `.png` 后缀（完整名放悬浮提示），避免 ChatImage 解析成 `[图片]`。

## 协议兼容提示

以下版本新增/修改了网络包，**双端必须同版本**：

- 0.5.0：`UploadStart` 增加 `preview/parentId`；
- 0.5.3：新增 `media_meta`；
- 0.6.5：新增 `client_reload`；
- 0.7.0：新增 `client_config_set`；
- 0.7.1：新增 `client_config_list`；
- 1.1.0：新增 `client_upload`；
- 1.2.0：新增 `skin_upload`（皮肤单包上传），配置项/命令扩展（服务端 17 键）。

其余版本为纯客户端/纯显示或服务端内部改动，可混用（但不建议）。

## 1.2.2

- **修复 1.20.5/1.20.6 上传断开**：`ServerPlayNetworking.Context.server()` 在 Fabric API 1.20.5 不存在（NoSuchMethodError → 服务端 tick 卡死 → watchdog 强杀），改为 `player.getServer()` 并判空；
- **上传前先检查文件大小**：`MediaTransfer.upload` 先 `Files.size`，超 `maxFileMB` 直接拒绝，不再先整文件读进内存（防大文件 OOM）；
- **服务端按文件共享下载字节**：`MediaSender` 同一张图（按预览/原图路径区分）的并发观看者共用一份 `byte[]`（引用计数，会话结束即释放），并限制每人最多 4 个排队下载、全服最多 128 个；
- **token/状态清理**：
  - `SkinStore.gc()` 清理过期皮肤切换 token（每 20 tick 检查、5 分钟一次 GC）；
  - 文本模式 `Handled` 进入终态时移除 `IDS`，并加上限；`OwnImages` 上限 5000；
  - 客户端 `ClientCommands.LAST_FAIL`、`ChatImageButtons.LAST` 过期清理（每 20 tick）；
  - 上传回调 `UPLOAD_CALLBACKS` 60 秒未回包自动超时清理；
- 两个 MC 段产物：`ImageTransfer-1.20.5+1.20.6-fabric-1.2.2.jar`、`ImageTransfer-1.21+1.21.1-fabric-1.2.2.jar`。