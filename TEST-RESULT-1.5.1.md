# ImageTransfer 1.5.1 测试结果（2026-12-26）

测试环境：1.20.5 测试服 `D:\gx\1.20.5-fabric-text`（25565，临时启用 RCON 25575）；1.20.5 客户端 2 个（lalala / wandou2，临时经 25567 捕获代理连接、临时启用 ChatImage）；1.21.1 服 `D:\gx\1.21.1 fabric server`（25566 / RCON 25576）+ 1.21.1-Fabric 0.19.3 客户端（lalala，ChatImage）。测试结束后两台服务器/两个 1.20.5 客户端/1.21.1 客户端均已停止，服务器配置/RCON 属性/索引备份/ChatImage 禁用状态已恢复，无残留 Java；测试用捕获代理已停。

花费监控：基线 todayUsage=3.36 / lastBalance=7.95；结束 todayUsage=5.23 / lastBalance=6.08，本次约 **1.87 元**（<4 元，故继续完成了 1.21.1 附表）。日志：`monitor/spend-monitor-20261226.log`。

## 1. 配置与迁移

- ✅ 1.1 旧键迁移：把 1.20.5 server.conf 临时改为 `imageHost.hostIndexRetentionDays = 17` 重启，日志出现 `已将 imageHost.hostIndexRetentionDays 迁移为 indexRetentionDays`，配置文件只留下 `indexRetentionDays = 17`（保留旧值）；1.21.1 之前也已实测迁移。测试后已恢复原配置。
- ✅ 1.2 新 `server.conf` 有 `indexRetentionDays = 30`、`queueMaxUpload = 8`、`queueMaxDownload = 8` 及注释。
- ✅ 1.3 `/img server set queueMaxUpload 4`、`queueMaxDownload 3`、`indexRetentionDays 10` 均回显新值并写盘；在线两台 1.20.5 客户端无需重登，捕获代理记录到 S2C `image_relay:queue_limits | maxUpload=4 maxDownload=3`；调回 8/8/30 又记录到 `maxUpload=8 maxDownload=8`。`/img server RDS` 回显“服务端配置已恢复默认，服务器图传密钥已清除”，配置变为 30/8/8、`imageCrypto.enabled=false`、key 空。
- ⚠️ 1.4 `/img server list` 已确认：旧 `imageHost.hostIndexRetentionDays` 条目消失，新 `indexRetentionDays`、`queueMaxUpload`、`queueMaxDownload` 条目出现。Tab 补全未逐一按键实测（命令树由同一 SERVER_KEYS 生成）。

## 2. 队列上限（1.20.5，经 25567 代理抓包；Q=queueMax）

- ✅ 2.1 上传队列：Q=4 时未解锁连续发送 6 个 `/img relay t1..t6`，解锁后代理仅看到 `media_upload_start` 的 t3、t4、t5、t6（t1、t2 被丢最旧，静默），数量=4，符合“排队≤4”。提示共 6 条（每张上传一次）。
  - ❌ **新发现缺陷**：解锁定后 4 个队列上传在同一 tick 一起续传，服务端 `MediaStore` 的 1.5 秒上传冷却只让 t3 成功，t4/t5/t6 返回 `error="rate_limited"`，客户端显示 3 条 `[图传] 上传失败: error:rate_limited`。即“续传多个排队上传”会被服务端冷却拒掉 3 个；需要串行/按冷却间隔续传或服务端豁免续传（本轮只记录，未改代码）。
- ✅ 2.2 下载队列：默认 Q=8 时锁定状态收到 1 个当前请求 + 9 个排队请求（f601 为 current，另有 352af/c29/05bf/e6ae/cb4c/29e0/d2fb/0683/dfcb/fake111…/fake222…；其中 c29 为图床索引图）；解锁后代理 `media_preview` 请求数 = **9**（current f601 + 队列保留的 e6ae/cb4c/29e0/d2fb/0683/dfcb/1111/2222），最旧的 352af、c29、05bf 被静默丢弃，队列严格≤8。
- ✅ 2.3 服务端改 Q=4/3 在线客户端立即收到 `QueueLimits`；调回 8/8 同样即时下发（见 1.3）。Q=4 的上传裁剪见 2.1。
- ⚠️ 2.4 未用旧服务端（无 QueueLimits）实测；客户端默认值代码为 8/8，未真实连接旧服务端验证。

## 3. 未解锁提示频率

- ✅ 3.1 未解锁收到 3 张不同 relay 图片：客户端日志出现 3 条 `[图传] 该图片已加密，请输入密钥 [输入密钥]`；随后再连续收到 8 张不同 relay 图片，日志新增 **8** 条同文案（before=4, after=12，delta=8），每张一次；同一请求等待中/重复消息不重复提示。与 1.21.1 附表结果一致。
- ✅ 3.2 未解锁连续 6 次 `/img relay t1..t6`：截图 `monitor/shot-uploadprompts2.png` 可见 6 条 `[图传] 发送图片需要先输入密钥 [输入密钥]`；1.21.1 也在测试中验证每张一次（见附表）。
- ✅ 3.3 未解锁时通过 `tellraw` 发送**图床外部 URL**（`https://cdn.tuchuang.cloud/image/433132750382984.jpg#it=npvaug2l`）：客户端 `Image Type: PNG` 加载成功，提示计数 before=12/after=12，无新增密钥提示。注：图床索引里的 `file:///image_relay/<id>` 形式 CICode 仍走服务端请求并会提示（客户端本地没有 host 外链缓存时），只有真正的外部 URL 才直连不提示。
- ✅ 3.4 重置后锁定截图 `monitor/shot-lalala-chatopen.png` 中可见 `[图传] 该图片已加密，请输入密钥 [输入密钥]`；在聊天打开状态点击该绿色 `[输入密钥]` 按钮（相对坐标 [391,612]），`monitor/shot-prefill.png` 显示输入框预填 `/img key _` 且自动出现 `<key>` 参数提示，未发送密钥。

## 4. 续传文案与密钥

- ✅ 4.1 有待续任务时解锁：1.20.5 截图 `monitor/shot-unlock1.png`、`monitor/shot-wandou2-unlock.png` 与 1.21.1 `monitor/shot-1211-unlock.png` 均显示 `[图传] 续传图片中...`（绿色正文，三个英文句点）。无待续任务时的 `密钥已验证` 由 3.4 前置场景/代码路径确认，建议补测一次肉眼确认。
- ✅ 4.2 `/img key abc` → `[图传] 密钥格式无效：需要 43 位 Base64URL 字符串`（红，`shot-keyformat.png`）；随机 43 位错误密钥 → `[图传] 图传密钥不正确，请重试`（红，`shot-keywrong.png`）；提示颜色“验证超时”未实测。
- ⚠️ 4.3 未构造“下载/上传进行中时 key reset”的时序，在途中止行为未实测；key reset 本身已验证：1.20.5 `/img server key reset` 后代理收到两台客户端 `crypto_reset enabled=1 challengeLen=43`，两台客户端日志出现 `服务器图传密钥已重置，请重新输入密钥 [输入密钥]`；4.2 的旧密钥拒绝也验证了旧密钥失效。旧 ChatImage 兼容中转仍按约定不加密。

## 5. 索引保留期（1.20.5，媒体目录 12.3MB <512MB）

- ✅ 5.1 人工注入带旧 createdAt 的索引条目（host：2 天前 oldhost1、新 newhost1；private：1.5 天前 oldpriv1、3 天前 oldpriv2、新 newpriv1；shortCodes：3 天前 oldshort2、新 newshort1）：
  - `indexRetentionDays = 0` 等待 65 秒：host/private 新旧条目均保留（不清理）。
  - `indexRetentionDays = 1` 等待 66 秒：host `oldhost1=false`、`newhost1=true`（host 剩余 3 条）；private `oldpriv1=true`（1.5 天，保留）、`oldpriv2=false`（3 天，清理）、`newpriv1=true`；shortCodes `oldshort2=false`、`newshort1=true`。即 **host R 天、private R+1 天**。
- ✅ 5.2 媒体目录仅 12.3MB（<512MB）时 private 索引仍按天清理。
- ✅ 5.3 host 的 2 天前条目先被清掉，private 的 1.5 天前条目仍在（多留 1 天窗口成立；未出现 host 仍在而 ACL 先失）。测试后已将 host-index/private-index 备份还原。

## 6. 回归

- 6.1 按用户要求**跳过**。
- ✅ 6.2 1.5.1 产物/日志无致命异常；离线账号 401 为正常现象；1.21.1 启动时既有 pack_format 警告与本模组无关。新发现 2.1 的续传 `rate_limited` 缺陷除外。

## 1.21.1 附表（花费 <4 元后追加）

- ✅ 服务端启动 1.5.1、客户端 1.21.1-Fabric 0.19.3 连入（lalala）；`/img server list/set` 支持新三键（设置 4/2/10 回显并写盘）；手动开启 `imageCrypto.enabled=true` 后 `/img server reload` 自动生成 43 位 key，日志出现“图传加密已启用”，在线客户端收到 reset 提示。
- ✅ 锁定状态发送 3 张 relay 图片：客户端日志新增 3 条 `该图片已加密，请输入密钥`（每张一次）；解锁后出现 `续传图片中...`，3 张图均 `Image Type: PNG` 加载成功。
- ⚠️ 1.21.1 未重测 RDS、上传队列裁剪、索引按天清理；仅验证了基本启动/连接、配置键、加密解锁、每图提示与续传成功。测试后已恢复 1.21.1 原 `server.conf`（enabled=false，30/8/8）并停止。

## 结论

1.20.5 核心新功能大部分通过：配置迁移/热更新、QueueLimits 下发、上传/下载队列裁剪（丢最旧静默）、每图一次提示、点击预填、新文案、密钥重置、private 独立清理与 R+1 天边界。**存在一个需修复的真实缺陷：多个排队上传在解锁后同时续传，被服务端 `rate_limited` 拒绝（2.1 中 4 个仅 1 个成功）**。其余未实测项：Tab 补全、旧服务端 2.4、验证超时、在途 key reset、`密钥已验证` 无待续文案，以及 1.21.1 的 RDS/上传裁剪/索引清理。
