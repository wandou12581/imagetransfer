# ImageTransfer 1.5.3 测试清单与结果（通用图床适配 1A + 1B）

- 版本：1.5.3（功能改动，未提交/未推送）
- 构建：`buildAll` 成功；产物
  - `ImageTransfer-1.20.5+1.20.6-fabric-1.5.3.jar`（374,750 字节）
  - `ImageTransfer-1.21+1.21.1-fabric-1.5.3.jar`（374,771 字节）
- 改动：`imageHost.formFields`（multipart 附加普通字段，`name=value; name=value`）+ `imageHost.responseFormat = json | text | auto`；服务端默认配置注释与校验；`text`/`auto` 允许 `responseUrlPath` 为空；无效 `formFields` 使图床配置不可用并回退中继。未改客户端/协议。
- 测试方式：双版本实际启动 1.5.3 服务端，用 `/imagetransfer host test` 真实上传 1x1 PNG 到图床；检查服务端日志成功行、返回 URL、直接 GET 字节，以及 sugi 文件信息的 `expires_at`。测试后恢复两台测试服原 `server.conf`/`server.properties` 并停止。

## 1.20.5
- 启动确认：日志含 `image_transfer 1.5.3`；`[ImageReceiver] 图床已启用：requestType=multipart，uploadUrl=https://sugi.moe/api/upload`。
- 配置：`formField=file`、`formFields=expire=72h`、`authHeader=Accept: application/json`、`responseUrlPath=url`、`responseFormat=json`。
- 结果：`[ImageTransfer] 图床测试成功：https://tmp.sugi.moe/vuootm2o.png`
- GET 信息：`GET https://sugi.moe/api/files/vuootm2o` → 200，`expires_at=2026-12-29T16:15:41.043Z`（距测试时约 **72.00 小时**）；`GET https://tmp.sugi.moe/vuootm2o.png` → 200 `image/png` 68 字节（与上传的 1x1 测试图一致）。
- 1B：切 Litterbox（`formField=fileToUpload`、`formFields=reqtype=fileupload; time=72h`、`responseFormat=text`、`responseUrlPath=`），`/img server reload` → `图床测试成功：https://litter.catbox.moe/2lgzu3.png`；GET 返回 200 `image/png` 68 字节。
- `auto` 回落：Litterbox + `responseFormat=auto`、`responseUrlPath=`，reload 后 → `图床测试成功：https://litter.catbox.moe/88bm4p.png`。

## 1.21.1
- 启动确认：`image_transfer 1.5.3`；图床已启用 `uploadUrl=https://sugi.moe/api/upload`。
- sugi 72h：`图床测试成功：https://tmp.sugi.moe/7k6itd49.png`；`GET /api/files/7k6itd49` → 200，`expires_at=2026-12-29T16:16:53.344Z`（距测试时 **72.00 小时**）；直链 200 `image/png` 68 字节。
- Litterbox text：`图床测试成功：https://litter.catbox.moe/hnk7sn.png`。
- Litterbox auto（responseUrlPath 空）：`图床测试成功：https://litter.catbox.moe/acl979.png`。

## 其他检查
- [x] `gradlew buildAll` 成功（包含两个版本的既有测试任务）。
- [x] 1.5.3 已部署 `dist/`、1.20.5 服/客户端、1.21.1 服/客户端；旧 1.5.2 jar 已复制到 `dist/old/`。
- [x] 测试后两台服务器均通过 RCON `stop` 关闭，配置已从备份恢复，Gradle daemon 已停。
- [ ] 未专门测试：`formFields` 格式错误时的启动警告/回退中继、旧图床（api.tuchuang.cloud 自定义头）回归；`auto` 在 JSON 失败后回落文本的路径已通过 Litterbox 空路径文本场景验证，未单独测 sugi 的 auto。
- 本轮花费监控：todayUsage 基线 0.11 → 结束 0.26，本次约 **0.15 元**（<4 元，未触发终止）；余额从基线值跳升为 8.36，故只用 todayUsage 差值。
