# ImageTransfer 1.5.2 测试清单与结果（续传上传冷却修复）

- 构建：`ImageTransfer-1.20.5+1.20.6-fabric-1.5.2.jar` / `ImageTransfer-1.21+1.21.1-fabric-1.5.2.jar`
- 修复：`ClientCrypto.drainUploads` 从“一口气执行全部排队任务”改为每次只启动一张，相邻启动至少间隔 2 秒（服务端冷却 1.5 秒 + 余量）；续传调度窗口内手动上传也进入同一队列，避免插队撞冷却。队列上限/丢最旧静默/首张立即开始/`续传图片中...` 不变。
- 环境：1.20.5 测试服 + lalala 客户端（经 25567 捕获代理）；`queueMaxUpload=4`；服务端 `imageCrypto.enabled=true`。

## 用例与结果
- [x] 1. 未解锁连续发 6 次 `/img relay t1..t6`（Q=4）：客户端 6 条“发送图片需要先输入密钥”提示；队列裁剪丢 t1/t2，保留 t3–t6（与旧行为一致）。
- [x] 2. 输入正确密钥解锁：出现 `[图传] 续传图片中...`；首张 t3 立即开始。
- [x] 3. 解锁后调度窗口内立即手动再发 `/img relay t7`：t7 也进入同一队列，没有插队撞冷却。
- [x] 4. 代理抓包 `media_upload_start`/`result`：
  - t3 23:25:59 成功
  - t4 23:26:01 成功
  - t5 23:26:04 成功
  - t6 23:26:06 成功
  - t7 23:26:09 成功
  - 相邻启动间隔 2–3 秒；**全部 error=""，无 rate_limited**。
- [x] 5. 客户端日志 5 条“已发送 f6017219…”；**没有 `上传失败: error:rate_limited`**。
- [x] 6. 服务端日志 5 次 `入库媒体`（全部成功）。
- [x] 7. `buildAll` 通过；1.5.2 已部署 1.20.5 测试环境，并同步替换 1.21.1 服/客户端的 1.5.2 jar。
- [x] 8. **1.21.1 运行复测（Q=4）通过**：`imageCrypto.enabled` 临时开启 + `/img server reload` 自动生成 key；锁定状态发 6 次 `/img relay t1..t6`，客户端 6 条密钥提示；解锁后发 t7。抓包 `media_upload_start/result`：t3 23:31:53、t4 23:31:56、t5 23:31:59、t6 23:32:02、t7 23:32:05，间隔约 3 秒、全部 `error=""`；客户端日志 1 条 `续传图片中...` + 5 条 `已发送`，无 `上传失败/rate_limited`；服务端 5 次 `入库媒体`。1.21.1 配置已恢复（30/8/8、imageCrypto.enabled=false、key 空），服务器/客户端/25569 捕获代理均已停止，无残留 Java。
- [ ] 未重测：Q=8 的 10 个上传、多皮肤排队撞皮肤冷却。
- 测试后：1.20.5 与 1.21.1 服务器/客户端/代理均停止并恢复配置（1.20.5：Q=8、imageCrypto.enabled=true、enable-rcon=false；1.21.1：30/8/8、imageCrypto.enabled=false、key 空），无残留 Java；Gradle daemon 已停。1.5.2 未提交/未推送。
