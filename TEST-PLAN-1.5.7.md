# ImageTransfer 1.5.7 测试清单与结果（加密默认开启 + 内置公开默认密钥）

- 版本：1.5.7；范围：服务端/客户端内置同一公开默认密钥（43 位 Base64URL）、加密默认开启、旧 server.conf 一次性强制开启、RDS 恢复默认开启+默认密钥、客户端 `client.conf.imageCryptoKey` 强制覆盖自愈、记住密钥失败回落默认密钥。
- 构建：`gradlew buildAll` 成功；产物 `ImageTransfer-1.20.5+1.20.6-fabric-1.5.7.jar`（378,966 字节）、`ImageTransfer-1.21+1.21.1-fabric-1.5.7.jar`（378,987 字节）；已复制到 `dist/`，旧 1.5.6 jar 留在 `dist/old/`。1.5.7 已部署到 1.20.5/1.21.1 两台测试服与两个客户端 mods。

## 1.20.5 服务端（真实启动 + RCON，2026-12-27 23:00–23:02）
- [x] 旧配置（`imageCrypto.enabled=false`、key 为空、无迁移标记）启动 1.5.7：
  - 日志 `已迁移旧配置：图传加密默认开启（使用内置默认密钥）` + `图传加密已启用`；
  - 配置变为 `enabled=true`、`key=内置默认密钥`、`imageCrypto.defaultOnMigrated=true`，注释包含默认密钥。
- [x] 迁移后手动设 `enabled=false` 并 `/img server reload`：保持 `false`，不被再次强制打开。
- [x] 迁移后 `enabled=true` + 空 key，reload：WARN `imageCrypto.key 为空，已回退内置默认密钥...`，配置 key 回到内置默认值。
- [x] 旧配置（无迁移标记、`enabled=false`、合法自定义 key），reload：日志 `已迁移旧配置：图传加密默认开启（保留已有合法密钥）`，配置启用且自定义 key 原样保留。
- [x] `/img server key reset`：回执“服务器图传密钥已重置，旧密钥已失效”；配置 enabled=true、key 变为非默认随机值、迁移标记保持 true。
- [x] `/img server RDS`：回执“服务端配置已恢复默认（图传加密开启，使用内置默认密钥）”；配置 enabled=true、key=内置默认、marker=true。

## 1.20.5 客户端（真实客户端 + 真实服务端，非仅 mock）
- 启动前故意把 `client.conf` 的 `imageCryptoKey` 改成非法/自定义值，并在 `crypto-keys.json` 给 `127.0.0.1:25565` 写入错误记住密钥：
  - [x] 启动后 `client.conf` 被强制覆盖回内置默认密钥，注释为“图传默认密钥（随模组分发，公开可见，仅用于免配对）；不要更改”。
  - [x] 进服后客户端日志先出现 `[图传] 密钥已验证`（无需 `/img key`）：先尝试错误记住密钥失败、自动清除 `127.0.0.1:25565` 条目并回落到默认密钥成功；`crypto-keys.json` mtime 更新、错误条目消失。
  - [x] 再次启动（无记住密钥）直接自动验证默认密钥成功，日志 `密钥已验证`；默认密钥验证成功不写入 `crypto-keys.json`。
- [x] 客户端在线时 `/img server key reset`（服务端生成随机密钥）：客户端收到重置提示 `服务器图传密钥已重置，请重新输入密钥 [输入密钥]`（默认密钥不匹配，不自动解锁）。
- [x] 随后 `/img server RDS`（服务端恢复内置默认密钥）：客户端自动验证默认密钥成功，日志再次出现 `密钥已验证`，无需手动输入。
- [x] 服务端 blank key 回退默认密钥后，在线客户端也自动 `密钥已验证`。

## 1.21.1 服务端（真实启动 + RCON，23:03）
- [x] 1.5.7 加载 `image_transfer 1.5.7`；旧配置 `enabled=false`、空 key、无 marker：
  - 日志 `已迁移旧配置：图传加密默认开启（使用内置默认密钥）`、`图传加密已启用`；
  - 配置 `enabled=true`、key=默认、marker=true。
- [x] `/img server RDS`：回执“服务端配置已恢复默认（图传加密开启，使用内置默认密钥）”；配置 enabled=true、key=默认、marker=true。
- [ ] 1.21.1 客户端自动验证未单独启动实测（客户端状态机与 1.20.5 共用同一 `ClientCrypto`/`CacheConfig` 源码；1.21.1 编译与资源打包通过）。

## 风险/已知边界
- 默认密钥在 `server.conf` 注释、`client.conf`、jar 常量里都是公开可见的，仅用于免配对；需要保密请 `/img server key reset`。
- 旧客户端无法自动使用默认密钥，默认开启加密后旧客户端只能正常游玩不能图传（README 已更新）。
- 旧配置合法自定义密钥保留；如果服务端使用自定义随机密钥，客户端默认密钥不匹配时仍走原提示/手动 `/img key` 流程。
- 测试后：两台测试服/客户端 RCON 关闭或进程已停，1.20.5/1.21.1 server.conf、server.properties、1.20.5 client.conf 与 crypto-keys.json 均已恢复备份；无残留服务器/客户端进程（Gradle daemon 已停）。1.5.7 未提交/未推送。
