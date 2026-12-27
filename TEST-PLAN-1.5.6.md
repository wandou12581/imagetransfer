# ImageTransfer 1.5.6 测试清单与结果（图床失败原因 1A）

- 版本：1.5.6；范围：仅 `HostHttp` 失败原因补全（multipart + mcp）+ 默认错误摘要脱敏/截断；无配置、协议、客户端改动。
- 构建：`gradlew buildAll` 成功；产物 `ImageTransfer-1.20.5+1.20.6-fabric-1.5.6.jar`（377,505 字节）、`ImageTransfer-1.21+1.21.1-fabric-1.5.6.jar`（377,525 字节）；已复制 `dist/`，旧 1.5.5 jar 留在 `dist/old/`。

## 失败场景（编译后 `HostHttp.upload` + 本机回环 mock HTTP，UTF-8 结果）
- [x] `json` 模式收到 200 纯文本 URL（本次线上空失败原因复现）：`response_not_json: HTTP 200, content-type=text/plain, body=https://tmp.example/abc.png`
- [x] `text` 模式收到 200 纯文本 URL：成功 `ok=true`。
- [x] `json` 模式收到正确 JSON 路径：成功 `ok=true`。
- [x] `text` 模式收到 200 HTML：`text_response_not_url: HTTP 200, content-type=text/plain, body=<html>oops token=***`（令牌已脱敏）
- [x] 200 空响应（json/text）：`empty_response: HTTP 200 响应为空`
- [x] JSON 缺 `responseUrlPath` 路径：`response_url_missing: 路径 data.url 不存在（HTTP 200）；响应消息：bad thing`
- [x] JSON 路径值不是 http(s) URL：`response_url_invalid: 路径 url 不是 http(s) URL（HTTP 200）`
- [x] JSON 路径值不是字符串：`response_url_not_string: 路径 url 不是字符串（HTTP 200）`
- [x] json 模式但 `responseUrlPath` 为空：`response_url_path_missing: imageHost.responseUrlPath 为空（HTTP 200）`
- [x] 非 2xx：401 JSON → `http_401: bad token`；412 纯文本 → `http_412: No request type given.`；408 空体 → `http_408: empty_response`
- [x] `auto` 模式：纯文本 URL 成功；非 JSON 非 URL → `auto_failed: response_not_json; HTTP 200, content-type=text/plain, body=<html>oops token=***`
- [x] 脱敏：正文含 `?key=SECRET123...` 与 `delete_token=d_SECRET` → 输出 `key=***`、`delete_token=***`，未出现原值
- [x] MCP：缺 URL → `mcp_url_missing: 路径 result.structuredContent.url 未取到 http(s) URL；响应消息：no url`；error → `mcp_error: boom`；200 纯文本（非 JSON 对象）→ `response_not_json: HTTP 200, content-type=text/plain, body=oops`；空响应 → `empty_response: HTTP 200 响应为空`；HTTP 500 → `http_500: server down`
- [x] `Result.fail` 空原因保护：空/blank 统一为 `unknown_error`；所有失败分支都有非空原因。
- [x] 重试分类保持：`http_408: x`/`http_429: x`/`http_503: x`/`connect_failed` → true；`http_401: x`/`timeout` → false。

## 真实 MC 服务端失败原因显示测试（2026-12-27，mock 图床 127.0.0.1:18082）
- **1.20.5**（部署 1.5.6 到 `D:\gx\1.20.5-fabric-text\mods`、RCON 25575、启动日志 `image_transfer 1.5.6`）：
  - 16:58:09 `[ImageTransfer] 图床测试：图床测试失败：response_not_json: HTTP 200, content-type=text/plain, body=https://tmp.example/abc.png`
  - 16:58:13 `[ImageTransfer] 图床测试：图床测试失败：http_401: bad token`
  - 16:58:18 `[ImageTransfer] 图床测试：图床测试失败：response_url_missing: 路径 url 不存在（HTTP 200）；响应消息：no url here`
- **1.21.1**（部署 1.5.6 到 `D:\gx\1.21.1 fabric server\mods`、RCON 25576、启动日志 `image_transfer 1.5.6`）：
  - 16:58:51 `[ImageTransfer] 图床测试：图床测试失败：response_not_json: HTTP 200, content-type=text/plain, body=https://tmp.example/abc.png`
  - 16:58:55 `[ImageTransfer] 图床测试：图床测试失败：http_401: bad token`
  - 16:58:59 `[ImageTransfer] 图床测试：图床测试失败：response_url_missing: 路径 url 不存在（HTTP 200）；响应消息：no url here`
- 两台测试服通过 RCON `/stop` 正常关闭，配置/RCON 属性已从备份恢复，mock Node 已停，无残留 Java；**未更新客户端目录**。

## 说明
- 用户线上场景（`authHeader` 只填 Authorization，缺 `Accept: application/json`；sugi 返回纯文本 URL；`responseFormat=json`）会得到 `response_not_json: HTTP 200, content-type=text/plain, body=https://...`，不再出现 `图床测试失败：` 空原因；`/imagetransfer host test` 与发布失败日志自动使用同一 `r.error()`。
- 真实 MC 服务端启动与日志显示测试已在 **1.20.5 和 1.21.1** 两台测试服用 mock 图床完成（见上）；未做真实 sugi 图床回归。未改 `ImageHostService` 的发布重试/熔断或客户端协议。
- 清理：mock server、临时 harness 已停/删除；Gradle daemon 已停；1.5.6 未提交/未推送。
