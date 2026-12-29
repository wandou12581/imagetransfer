# 更新记录（0.3.0 → 1.5.10）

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
| 0.6.0-beta | ChatImage 兼容：绿色 `[下载原图]` 只存盘 |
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
- 0.6.0：ChatImage 模式每条图片消息后一行绿色 `[下载原图]`，点击只下载原图存盘（不渲染），同 id 2 秒去重；预留 `MediaSource` 图床接口；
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
## 1.2.3-beta（⚠️ 新增图床协议载荷，但只对新客户端发送；旧客户端仍可用原中继）

- **第三方图床（imageHost）**：服务端 server.conf 增加 imageHost.* 配置，支持 multipart（表单上传）与 mcp（工具调用）两种请求类型；服务端接收上传并保留原图/预览，异步发布到图床，外链+短码写入 imagetransfer/server/host-index.json；
- 有图床时消息改为缩略图外链（URL 带 #it=<短码>），ChatImage 直接显示；ChatImage 模式消息后统一一行绿色 [下载原图]（图床原图→服务端原图→服务端预览→图片已丢失）；无预览时原图外链直接当缩略图；上传失败（重试/退避/熔断/超时）静默回落现有 file:///image_relay/<id> 中继（不再发“正在发布/失败回落/响应超时/无法连接”等过渡提示），服务端日志 ERROR 限频；
- **无 ChatImage 的文本模式**同样支持图床消息：[图片 <短码>] [接收] [原图] [拒收]（图片前缀灰白），自动按图床→服务端回落；
- ChatImage 缩略图加载失败时通过 ClientStorage.AddImageError 钩子提示 [图传] 图片加载失败：<短码> [重试]；点击后显示 [图传] 正在重新加载图片...，重试图床失败自动改用服务器；
- 新协议载荷：HostHello、HostInfo、HostNoPreview、HostLookup、HostLookupResp，用 ServerPlayNetworking.canSend 门控，旧客户端不发送、继续走旧中继；/imagetransfer host test 可测试图床连通性；
- 仅配置文件可改：imageHost.enabled/requestType/uploadUrl/authHeader/responseUrlPath/apiKey/apiSecret/proxy/directoryPath/formField/mcpTool/mcpFormat；仍可命令改：imageHost.timeoutMs/maxAttempts/retryBackoffMs/publishTimeoutSeconds/queueCapacity/hostIndexRetentionDays；
- 两个 MC 段产物：ImageTransfer-1.20.5+1.20.6-fabric-1.2.3-beta.jar、ImageTransfer-1.21+1.21.1-fabric-1.2.3-beta.jar。

## 1.3.0

- **图床（imageHost）随 1.3.0 正式发布**：支持 generic 的 multipart（表单上传）与 mcp（工具调用）两种请求类型；服务端保留原图/预览并异步发布，外链短码映射写入 imagetransfer/server/host-index.json；图床失败/超时静默回退旧中继；
- **ChatImage 模式按钮统一**：relay 与图床消息都只在消息后单独显示一行绿色 [下载原图]（旧 [下载图片]、[查看原图] 取消，按钮无悬浮提示）；下载原图后按原样在聊天栏显示，并保留 [复制路径]；
- **原图回落链**：图床原图 → 服务端原图 → 服务端预览 → 图片已丢失；原图都不可用时聊天栏显示 [图传] 原图不可用，已改用服务器预览：… [复制路径]；
- **精简提示**：删除图床发布中/无法连接/发布失败/响应超时/下载回落等过渡提示（静默回落）；保留 [图传] 图片加载失败：<短码> [重试]、[图传] 正在重新加载图片...、[图传] 图片已丢失：<短码> 与下载失败重试；
- **修复超时重试导致图床重复上传**：timeout（请求可能已被图床处理）/io_error/业务错误/响应缺少 URL 等结果不明的失败不再自动重试，只有连接/DNS/TLS 阶段失败与 HTTP 408/429/503 才重试；默认 imageHost.timeoutMs 调到 15000、imageHost.publishTimeoutSeconds 调到 20；
- **无 ChatImage 的文本模式**：图床消息显示 [图片 <短码>] [接收] [原图] [拒收]（图片前缀灰白）；[原图] 同样走 图床原图→服务端原图→服务端预览 回落；
- **配置**：不精简，保留全部 imageHost.* 键；注释/文档去掉第三方品牌与具体接口名示例，mcpTool/mcpFormat/directoryPath 集中放在 MCP 分组；仅配置文件可改项与可命令改项保持不变；
- 未装本模组的客户端提示改为：如无法显示图片，请联系服主或管理员安装相应插件；
- 两个 MC 段产物：ImageTransfer-1.20.5+1.20.6-fabric-1.3.0.jar、ImageTransfer-1.21+1.21.1-fabric-1.3.0.jar。

## 1.4.0-beta

- **新增 /img send 系列命令（/imagetransfer 同步支持）**：
  - /img send <玩家> <图片路径>：图片只发给目标玩家（沿用现有上传策略：imageHost 开启且成功走图床外链，否则回落 relay）；
  - /img relay <图片路径>：强制走服务端中继、公开发送给全服；
  - /img relay send <玩家> <图片路径>：强制走服务端中继、私发给指定玩家；
  - 玩家名支持 Tab 补全；不集成 /tell、/msg、/w；一次只支持一张图；
- **私发显示**：A 只看到 （[图传] 已悄悄发给 B）（灰白斜体）；B 看到 （A悄悄地说）：（灰白斜体）+ 图片/文本模式按钮；私发失败沿用现有 [图传] 上传失败: <原因>；
- **拖拽自动填路径**：聊天输入框以 /img send <玩家> 、/img relay 、/img relay send <玩家> （或 /imagetransfer 同款、末尾**已有空格**、尚未填路径）时，拖入单张图片只把路径追加在空格后；不自动补空格、不自动发送；不匹配命令时保持现有拖拽行为；多张只取第一张，路径过长提示；
- **截图快传**：截图保存消息新增黄色 [复制路径] 按钮（复制截图路径）；
- **服务端私发 ACL**：私发 relay 媒体记录 owner/recipient，下载入口只允许双方；图床短码限制 HostLookup 只允许双方；私发上传跳过全服无模组提示；新载荷 UploadOptions、PrivateImageSend、PrivateImageNotice、PrivateImageResult（旧客户端不受影响）；
- **文本模式按钮限时恢复**：无 ChatImage 的图床 host 消息三按钮恢复 	extModeTimeoutSeconds 限时，超时默认 reject 并提示 [图传] 操作超时（配置为 accept 时自动接收预览）；ChatImage 的 [下载原图] 暂不加限时；
- 两个 MC 段产物：ImageTransfer-1.20.5+1.20.6-fabric-1.4.0-beta.jar、ImageTransfer-1.21+1.21.1-fabric-1.4.0-beta.jar。
### 1.4.0-beta 测试反馈修正（2026-12-25）

- 文本模式聊天栏为空/普通文字拖入图片时，立即显示 [图传] 上传中… <文件名>（灰白前缀、黄正文）；
- ChatImage 图床缩略图 [重试]：先显示 [图传] 正在重新加载图片...，成功（图床恢复或回落服务端中继）后**重新发送一次图片消息（CICode）**；仍失败重新给 [重试]，缺失给 图片已丢失，不再无后文；
- [下载原图] 恢复悬浮提示，relay/host 两种消息均显示 原图较大，下载会缓慢；
- 缺空格拖拽提示改为 [图传] 需要在玩家名尾部添加空格；
- 图床复用已有外链、预览发布成功、无预览仅发布原图成功均补 INFO 日志，避免复用缓存时误以为“没有上传图床”。

## 1.5.10

- **MCP 图床参数可配置**：`server.conf` 新增 `imageHost.mcpArgs`（JSON 对象模板，占位 `{base64}` / `{dataUrl}` / `{filename}` / `{mime}`；`expire`、`style`、`format` 等静态参数直接写在模板里）。`mcpArgs` 非空时完全替代旧的固定参数（`imageBase64` / `filename` / `format` / `directoryPath`），为空时保持旧行为；新增 `imageHost.mcpTextUrlPath`（默认 `url`）从 `result.content[].text` 的 JSON 取 URL，纯文本 `http(s)` URL 与 JSON 字符串 URL 也可识别。
- **MCP 认证放宽**：`imageHost.apiKey` 在 MCP 模式下不再必填；`authHeader` 为空且 `apiKey` 为空时不发送认证头，使用默认 Bearer 或 `authHeader` 中的 `{apiKey}`/`{apiSecret}` 时才要求 `apiKey`。
- **MCP 校验**：`mcpArgs` 非合法 JSON 对象、含未知占位符或缺少 `{base64}`/`{dataUrl}` 时视为图床配置不完整并回落中继；`mcpTool`、`mcpFormat`、`directoryPath` 继续兼容。
- 新增单元测试 `McpArgsTest` / `HostHttpMcpTest`（模板渲染与转义、旧参数兼容、匿名/默认 Bearer、JSON/纯文本/自定义路径 URL、错误与配置校验）。

## 1.5.9

- 默认密钥静默验证成功日志去掉括号说明，改为 `[ImageCache] 图传默认密钥验证成功`（有待续任务时后缀 `，继续排队传输`）。
- 加密启用提示文案明确为“仅游戏服图片通道加密”：服务端日志改为 `[ImageTransfer] 图传加密已启用：仅游戏服图片通道加密（AES-256-GCM；客户端↔服务端图片字节，图床外链、聊天/元数据、磁盘不加密）`；README 与默认 `server.conf` 注释同步。**只在服务端日志/配置注释/README 中说明，不发送到玩家聊天栏**；不改变任何加密范围或协议。

## 1.5.8

- **免配对默认密钥静默验证**：使用内置默认密钥自动验证成功时不再向聊天栏发送 `密钥已验证`（有待续任务时也不发 `续传图片中...`），改为只写客户端日志 `[ImageCache] 图传默认密钥验证成功...`；仍有排队任务时继续自动续传。
- 默认密钥验证失败/超时只写日志；管理员 key reset 后默认密钥不匹配时仍显示原来的重置提示，手动 `/img key` 和记住密钥成功的提示保持不变。
- 不改变配置、密钥、协议和 1.5.7 的自动回落逻辑。

## 1.5.7

- **图传加密默认开启 + 内置公开默认密钥**：`imageCrypto.enabled` 默认 `true`；`server.conf` 的 `imageCrypto.key` 默认使用内置 32 字节 Base64URL 默认密钥（与客户端一致，注释里写明默认密钥）。默认密钥随模组分发、公开可见，只用于免配对，不是保密密钥；需要保密请用 `/img server key reset` 生成随机密钥。
- **旧 `server.conf` 一次性强制迁移**：首次加载旧配置时强制把 `imageCrypto.enabled` 改为 `true`；已有合法自定义密钥保留，空/非法则填入内置默认密钥；写回 `imageCrypto.defaultOnMigrated = true`，之后管理员可手动关闭，不会被再次强制打开。
- **`/img server RDS`**：恢复为“加密开启 + 内置默认密钥 + 迁移标记完成”。`/img server key reset` 仍生成新的随机密钥并写回；重置后客户端需按原流程输入新密钥。
- **客户端自动使用默认密钥**：`client.conf` 新增 `imageCryptoKey`（默认密钥，公开可见，仅用于免配对；加载时一律强制覆盖回内置默认值，误删/改坏会自愈；注释写明“不要更改”）。进服验证优先级：`crypto-keys.json` 记住的密钥 → 失败后自动回退默认密钥 → 默认失败静默等原提示；默认密钥验证成功不写入 `crypto-keys.json`；`/img key` 手动输入与记住逻辑、`CryptoReset` 提示流程保留（reset 后先试一次默认密钥，失败再提示）。
- 默认开启加密后旧客户端无法图传（只能正常游玩）；图床外链/聊天元数据/磁盘仍不加密。

## 1.5.6

- **图床失败原因不再为空（1A）**：整理 `HostHttp` 所有失败分支并保证 `Result.error` 非空；`/imagetransfer host test`、图床发布日志与回落错误信息会自动带上原因。
  - multipart：非 2xx 返回 `http_<状态码>: <JSON 错误字段或响应摘要>`；2xx 空响应返回 `empty_response`；`json` 模式响应不是 JSON 返回 `response_not_json: HTTP 状态/Content-Type/正文摘要`；`responseUrlPath` 不存在/不是字符串/不是 http(s) URL 分别返回 `response_url_missing`、`response_url_not_string`、`response_url_invalid`（带路径与 HTTP 状态）；`text` 模式返回 `text_response_not_url`；`auto` 都失败返回 `auto_failed`。
  - MCP：`mcp_error`、`mcp_tool_error`、`mcp_url_missing`、`response_not_json`、`empty_response`、非 2xx 均不再为空。
  - 失败摘要统一脱敏（token/delete_token/apiKey/secret/authorization/password 等字段与 query 中的 key/token/签名）并截断 160 字；不记录请求头/请求体；保留 `http_<状态码>` 前缀与重试分类。
- 无配置、协议、客户端改动；版本升至 1.5.6。

## 1.5.5

- **列表型图床配置支持可选 `[ ]` 外层**：`imageHost.authHeader` 与 `imageHost.formFields` 可写成 `[]` 或 `[ 值; 值 ]`；外层 `[ ]` 可省略（旧写法继续兼容），只剥一层，括号不配对时 `imageHostConfigProblem()` 报错并使图床停用回退中继（`imageHost.authHeader 外层 [ ] 不配对` / `imageHost.formFields 外层 [ ] 不配对`）。
- 新生成的默认配置中 `imageHost.authHeader = []`、`imageHost.formFields = []`（非空时生成 `[ ... ]`）；内部仍用 `;` 分隔，`{}` 仍只用于 `{apiKey}` / `{apiSecret}` 占位符。
- **配置大段统一空行分隔**：皮肤与图床之间补空行；图床内部的请求/认证/响应/multipart/MCP/运行参数分组之间补空行；新增 `# ---------- 索引与排队上限 ----------` 段头并与图传加密、日志之前均隔空行。

## 1.5.4

- **图床默认配置可读性整理（仅注释与分组，不改行为/协议）**：
  - 长注释拆成多行，逐项写默认值/单位/允许范围；`formFields` 改为两种二选一示例，不再把不同接口字段混写；`apiKey` 说明不带 `Bearer`/引号；`responseFormat` 三种模式分行说明；`responseUrlPath` 补充数组/嵌套路径示例。
  - 生成配置按「请求 → 认证与凭据 → 响应解析 → multipart 表单 → MCP 专用 → 运行参数」分组；MCP 段标注仅 `requestType=mcp` 使用，multipart 忽略；运行参数逐项注释单位、默认值和允许范围。
  - 顶部键名清单改为一句分区导览；只影响新生成的默认 `server.conf`，不迁移、不改写已有配置。

## 1.5.3

- **通用图床适配（1A 附加表单字段）**：新增 `imageHost.formFields`（分号分隔 `name=value`，仅 multipart 生效，默认空）；`HostHttp.uploadMultipart` 在文件字段前发送这些普通文本字段，可配置 `expire=72h`、`reqtype=fileupload; time=72h` 等，不再需要为单个图床写死代码；`imageHostConfigProblem`/`imageHostActive` 会校验字段格式，格式错误时图床不会启用（回退中继）。
- **通用图床适配（1B 响应格式）**：新增 `imageHost.responseFormat = json | text | auto`（默认 json，行为不变）。`text` 接受 2xx 的纯文本单行 `http(s)` URL（如 Litterbox）；`auto` 先按 `responseUrlPath` 取 JSON URL，再尝试纯文本 URL；`text`/`auto` 允许 `responseUrlPath` 留空；无 URL 或非 2xx 时返回失败并保留纯文本错误片段。
- 服务端默认 `server.conf` 补充 `formFields`/`responseFormat` 注释与默认值；不改网络包/客户端，旧配置与旧客户端行为不变。

## 1.5.2

- **修复续传上传被上传冷却拒绝**：`ClientCrypto.drainUploads` 不再一口气执行所有排队任务，改为逐张启动，相邻原图至少间隔 2 秒（服务端冷却 1.5 秒 + 余量）；续传调度窗口内（仍有排队/已调度/距上一张启动不足 2 秒）新发起的手动上传也进入同一队列，避免插队撞冷却；队列上限、满丢最旧静默、解锁后首张立即开始、`续传图片中...` 文案均不变。
- 服务端上传冷却与协议不改；旧客户端不受影响。

## 1.5.1

- **队列上限**：新增服务端配置 `queueMaxUpload = 8`、`queueMaxDownload = 8`（每人排队图片数，不含正在传输的那一张；满时静默丢最旧一条，默认均为 8）；服务端通过 `QueueLimits` 载荷在进服/重载时下发给客户端，旧客户端忽略；上传队列（含皮肤）与下载队列都限制。
- **未解锁提示**：未解锁时每张新收图/新发图各提示一次 `[图传] 该图片已加密，请输入密钥 [输入密钥]` / `[图传] 发送图片需要先输入密钥 [输入密钥]`；不再一次锁定只提示一次；同一请求等待中/KeyRequired 不重复提示。
- **续传文案**：验证成功且有待续任务由 `[图传] 密钥已验证，正在继续图片传输…` 改为 `[图传] 续传图片中...`；无待续任务仍为 `密钥已验证`。
- **索引保留期合并**：新增服务端 `indexRetentionDays = 30`（原 `imageHost.hostIndexRetentionDays` 自动迁移）；`host-index` 保留 R 天，`private-index` 保留 R+1 天（0=都不清理）；`private-index` 改由服务端定时独立清理，不再依赖媒体超 512MB 时顺带清理；不单独新增 private-index 配置。
- 旧 ChatImage 兼容中转（`RelayStore`）加密暂不做。

## 1.5.0-beta

- **新增图传加密（仅客户端 ↔ 游戏服图片字节）**：AES-256-GCM 分块（上传分块、下载分块、皮肤上传）；挑战-HMAC 解锁，不发送密钥原文；仅加密图片字节，聊天/CICode/元数据、磁盘文件与图床链路不加密；
- 服务端新增 imageCrypto.enabled（默认 false）、imageCrypto.key（32 字节 Base64URL，开启且为空自动生成）；/img server key list|reset（权限 4）、/img server RDS（权限 4，恢复默认配置并清空密钥）；/img client RDS（恢复默认配置并清除记住的密钥）；
- 客户端 /img key <密钥> 本地命令（不发给服务端）；默认按服务器地址记住密钥；点 [输入密钥] 预填 /img key ；未解锁时收图/上传（含皮肤）排队，解锁后从头继续；密钥重置/关闭时在途流中止，不自动续传，按现有失败/重试提示；
- 旧客户端在加密服仍可正常游玩，但不能上传/查看图传（提示联系管理员更新相关插件）；图床外链仍直接加载，不触发密钥提示；
- 新增载荷 CryptoHello/CryptoProof/CryptoResult/KeyRequired/CryptoReset/ClientResetConfig。
