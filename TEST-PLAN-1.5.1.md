# ImageTransfer 1.5.1 测试清单

- 构建：`ImageTransfer-1.20.5+1.20.6-fabric-1.5.1.jar` / `ImageTransfer-1.21+1.21.1-fabric-1.5.1.jar`
- 环境：1.20.5 测试服 + 两个 1.20.5 客户端；服务端 `imageCrypto.enabled=true`（或按需开启）。
- 本轮改动：服务端管理的上传/下载队列上限（默认 8，满丢最旧且静默）、未解锁时每张图各提示一次、续传文案、host-index/private-index 保留期合并为 `indexRetentionDays`（private 多 1 天）、旧 ChatImage 兼容中转不加密。

## 1. 配置与迁移
- [ ] 1.1 旧 `server.conf` 含 `imageHost.hostIndexRetentionDays`：启动/重载后自动迁移为 `indexRetentionDays`，旧键消失，日志有迁移行；原值保留（没有则默认 30）。
- [ ] 1.2 新 `server.conf` 出现 `queueMaxUpload = 8`、`queueMaxDownload = 8`、`indexRetentionDays = 30` 及中文注释。
- [ ] 1.3 `/img server set queueMaxUpload 4`、`queueMaxDownload 3`、`indexRetentionDays 10`：回显新值；在线客户端无需重登即收到 `QueueLimits`；`/img server RDS` 后恢复 8/8/30；重启保持文件值。
- [ ] 1.4 `/img server list` 的旧 `imageHost.hostIndexRetentionDays` 条目消失，新条目出现；Tab 补全可用。

## 2. 队列上限
- [ ] 2.1 未解锁，连续触发 10 个不同的待上传任务（含皮肤）：队伍最多保留 8 个，丢最旧且无提示；第 9/10 个是最新保留；解锁后只续传保留的 8 个。
- [ ] 2.2 未解锁，连续提交 10 张不同的下载请求：排队等待最多 8 个（不含当前等待密钥的那张；当前+队列）；最旧排队请求被静默丢弃，新请求保留；解锁后当前先续传，随后按保留顺序继续。
- [ ] 2.3 服务端把上限调到 4：在线客户端立即裁剪到 4；调回 8 后新请求按 8 控制。
- [ ] 2.4 默认 8：新客户端进旧服务端（无 `QueueLimits` 载荷）仍按 8/8 生效。

## 3. 未解锁提示频率
- [ ] 3.1 未解锁时连续收 3 张不同图片：每张各出现一次 `[图传] 该图片已加密，请输入密钥 [输入密钥]`（不因锁定只提示第一张）；同一请求排队中/收到 `KeyRequired` 不重复提示。
- [ ] 3.2 未解锁时连续发 3 次图/皮肤：每次各出现一次 `[图传] 发送图片需要先输入密钥 [输入密钥]`。
- [ ] 3.3 图床外链能直连的图片在未解锁时不弹密钥提示；图床失败回落服务端中继时才提示（按新图一次）。
- [ ] 3.4 点击 `[输入密钥]` 仍预填 `/img key `，密钥原文不发服务端。

## 4. 续传文案与密钥
- [ ] 4.1 有待续任务时 `/img key` 验证成功显示 `[图传] 续传图片中...`（三个英文句点，正文绿）；无待续任务仍显示 `[图传] 密钥已验证`。
- [ ] 4.2 解锁后续传的是保留队列内的图片；密钥错误/格式错误/超时提示不变。
- [ ] 4.3 key reset 时在途流仍中止不续传，提示联系管理员更新插件等旧文案不变；旧 ChatImage 兼容中转保持明文（本轮不做）。

## 5. 索引保留期（可用短时间/改系统时间或单元测试验证）
- [ ] 5.1 `indexRetentionDays=10`：host-index 超过 10 天的条目被定时清理；private-index 在 11 天内仍保留，超过 11 天被清理；`indexRetentionDays=0` 时两者都不清理。
- [ ] 5.2 媒体目录总大小低于 512MB 时 private-index 仍会按天清理（不再依赖媒体修剪分支）。
- [ ] 5.3 私发图 host-index 先过期后，private-index 多留 1 天；不存在 host 仍在而 ACL 先没的公开窗口。

## 6. 回归
- [ ] 6.1 原 1.5.0-beta 加密、图床直连、图床回落、皮肤、私发、RDS、旧客户端行为抽测。
- [ ] 6.2 服务端/客户端日志无新异常；1.5.1 产物名与版本号正确。
