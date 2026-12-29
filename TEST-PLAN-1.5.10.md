# ImageTransfer 1.5.10 测试计划与结果（MCP 1A：参数模板 / 匿名 / 返回解析）

- 范围：仅服务端图床 MCP 客户端与配置；不改客户端代码、网络协议、存储、加密；multipart 行为不变。
- 版本：1.5.10（修复/功能混合迭代）。产物：
  - `dist/ImageTransfer-1.20.5+1.20.6-fabric-1.5.10.jar`（384,264 字节）
  - `dist/ImageTransfer-1.21+1.21.1-fabric-1.5.10.jar`（384,284 字节）
  - 旧 1.5.9 jar 已备份到 `dist/old/`；1.20.5 测试服、1.21.1 测试服及两个测试客户端的 mods 已更新为 1.5.10。

## 一、配置改动

- 新增 `imageHost.mcpArgs`：JSON 对象模板（单行），占位 `{base64}`、`{dataUrl}`、`{filename}`、`{mime}`；其余字段按 JSON 原样发送（数字/布尔/嵌套对象/数组保留类型）。
  - 为空：按旧规则组装 `imageBase64`、`filename`、`format`、`directoryPath`，旧配置行为不变。
  - 非空：完全替代旧规则；`mcpFormat`/`directoryPath` 忽略（仍保留旧键以兼容）。
- 新增 `imageHost.mcpTextUrlPath`：默认 `url`；从 `result.content[].text` 的 JSON 文本取 URL 的字段路径；纯文本 `http(s)` URL、JSON 字符串 URL 直接接受；多段 `content` 依次尝试。
- `imageHost.apiKey` 在 MCP 下改为可选：`authHeader` 为空且 `apiKey` 为空时不发送认证头；使用默认 Bearer 或 `authHeader` 含 `{apiKey}`/`{apiSecret}` 时才要求 apiKey。
- `mcpArgs` 非合法 JSON 对象、含未知占位符、缺少 `{base64}`/`{dataUrl}` → 图床配置不完整，回落中继并在 status/reload 日志说明。
- 在线 `/img server list|set` 键集合未变（仍 25 项），新键仅配置文件可改；README/CHANGELOG 已按 1.5.x 大版本口径更新。

## 二、单元测试（已通过）

执行：
```powershell
$env:JAVA_HOME='C:\Program Files\Java\jdk-21'
$env:GRADLE_USER_HOME='D:\minecraft-mod-dev\gradle-home'
cd D:\minecraft-mod-dev\ImageTransfer
.\gradlew.bat :versions:1.20.5:test --console=plain
.\gradlew.bat buildAll :versions:1.21:test --console=plain
```

- 新增 `McpArgsTest`（模板校验/占位渲染/类型保留/JSON 转义/旧参数兼容/文件名二次替换防护/MIME）。
- 新增 `HostHttpMcpTest`（本机 `HttpServer` mock MCP）：模板替代旧参数、匿名无认证头、旧参数+默认 Bearer 回归、structuredContent URL、content text JSON/纯文本/自定义路径/多段 content、`isError`→`mcp_tool_error`、缺 URL→`mcp_url_missing`、配置校验。
- 两模块测试通过，`buildAll` 成功。

## 三、真实服务端联调（1.21.1，2026-12-29）

环境：`D:\gx\1.21.1 fabric server`，image_transfer 1.5.10，RCON 25576；测试前备份 server.conf，测试后恢复；未打印任何密钥。

### 1. sugi MCP + 匿名 + mcpArgs 模板

配置（测试时）：
```ini
imageHost.enabled = true
imageHost.requestType = mcp
imageHost.uploadUrl = https://sugi.moe/mcp
imageHost.authHeader = []
imageHost.apiKey =
imageHost.responseUrlPath =
imageHost.mcpTool = upload_file
imageHost.mcpFormat = original        # 被 mcpArgs 覆盖，验证旧字段被忽略
imageHost.mcpArgs = {"data":"{base64}","filename":"{filename}","expire":"72h"}
```

- 服务端启动日志：`[ImageTransfer] 图床已启用：requestType=mcp，uploadUrl=https://sugi.moe/mcp`；加载时自动补写 `imageHost.mcpTextUrlPath = url`。
- RCON `/imagetransfer host test` 结果（18:49:50）：
  `[ImageTransfer] 图床测试：图床测试成功：https://tmp.sugi.moe/sxq6iecv.png`
- 用返回 id 调 `GET https://sugi.moe/api/files/sxq6iecv`：`url=https://tmp.sugi.moe/sxq6iecv.png`，`expires_at=2027-01-01T10:49:48.542Z`，距上传约 **72.00h**。证明 MCP 参数模板、匿名认证、`content[0].text` JSON 的 `url` 解析、72h 过期全部生效。

### 2. 旧 multipart 配置回归

- 恢复 1.5.9 时期的 multipart sugi 配置（`requestType=multipart`、`formFields=[ expire=72h ]`、`authHeader` 带 `{apiKey}`、`apiKey` 非空），RCON `/img server reload`：
  - 日志：`图床已启用：requestType=multipart，uploadUrl=https://sugi.moe/api/upload`；
  - 文件自动补写 `imageHost.mcpArgs = `、`imageHost.mcpTextUrlPath = url`，其余旧字段保留。
- 再次 `/imagetransfer host test`（18:50:13）：`图床测试成功：https://tmp.sugi.moe/dvz1kudu.png`；说明 multipart 旧路径无回归。

### 3. 收尾

- 1.21.1 服务端 RCON stop 后等待 JVM 退出，恢复测试前 `server.conf`；测试临时目录已删除；Gradle daemon 已停；无残留 Java；25566 端口已释放。

## 四、1.20.5 真实服务端补测（2026-12-29）

环境：`D:\gx\1.20.5-fabric-text`，image_transfer 1.5.10；临时开启 RCON 25575（server.properties 先备份，测试后恢复 `enable-rcon=false`、清空密码）。未启动客户端。

### 1. sugi MCP

- 配置：原配置本身是 sugi MCP（`uploadUrl=https://sugi.moe/mcp`、`mcpTool=upload_file`、既有 `authHeader`/`apiKey`），只补 `imageHost.mcpArgs = {"data":"{base64}","filename":"{filename}","expire":"72h"}`。
- 启动日志：`[ImageTransfer] 图床已启用：requestType=mcp，uploadUrl=https://sugi.moe/mcp`。
- RCON `/imagetransfer host test`（18:54:27）：
  `[ImageTransfer] 图床测试：图床测试成功：https://tmp.sugi.moe/xdaygqi0.png`
- `GET https://sugi.moe/api/files/xdaygqi0`：`expires_at=2027-01-01T10:54:25.355Z`，约 **72.00h**。

### 2. sugi multipart

- 配置：`requestType=multipart`、`uploadUrl=https://sugi.moe/api/upload`、`authHeader=[ Accept: application/json; Authorization: Bearer {apiKey} ]`、`responseFormat=json`、`responseUrlPath=url`、`formField=file`、`formFields=[ expire=72h ]`、`mcpArgs` 置空；RCON `/img server reload` 日志：`图床已启用：requestType=multipart，uploadUrl=https://sugi.moe/api/upload`。
- RCON `/imagetransfer host test`（18:54:50）：
  `[ImageTransfer] 图床测试：图床测试成功：https://tmp.sugi.moe/j53bejr2.png`
- `GET https://sugi.moe/api/files/j53bejr2`：`expires_at=2027-01-01T10:54:48.422Z`，约 **72.00h**。

### 3. 收尾

- RCON stop 后等待 JVM 退出；`server.conf`、`server.properties` 已恢复测试前备份（原配置为 mcp、无 `mcpArgs`；RCON 恢复关闭）；临时目录删除；无残留 Java；25565/25575 已释放；Gradle daemon 已停。

## 五、剩余风险 / 未测

- 仅支持“单次 `tools/call` + Base64/dataURL + 返回 URL”的远程 MCP；不支持 `initialize` 握手 / SSE / 依赖 url、本地路径或多次调用的 MCP（1B 未实施）。
- `mcpArgs` 模板中的 `{...}` 文本均按占位符校验；静态字符串若需要字面量大括号需避免（仅允许 4 个占位符）。
- 未对 imgto 真实令牌再做一次在线回归（default 旧参数路径已由 mock 覆盖，且 sugi multipart 回归通过）。
- 客户端游戏内完整发图未测（1.5.10 只改服务端图床 HTTP 客户端）。
- 1.5.10 未提交/未推送（本地工作区有改动；分支仍为 1.5.0）。
