# 图片传输（Image Transfer）1.1.0

> **代码由 AI 编写。** 媒体传输协议参考并复刻自 [AtomChat](https://github.com/NoWordz/AtomChat-Mod)（MIT），
> 渲染借 [ChatImage](https://github.com/kitUIN/ChatImage)（MIT）。本仓库保留相应署名与许可。

一个 jar 同时是服务端和客户端：服务端按内容 id 把图片落盘托管，客户端把本地图片上传成短链并在聊天栏里显示、缓存。

- **服务端**：内容寻址存储 + 按 tick 预算出站限速，只走游戏连接，不开 HTTP 端口；
- **客户端**：拖拽 / 粘贴 / 手打路径都能发，发送前自动上传成 `file:///image_relay/<id>.<ext>`；
- **渲染**：装了 ChatImage 时借它内联显示；没装时进入“文本模式”，用按钮接收/拒收。

## 安装

| 端 | 装什么 |
|---|---|
| 服务端 | 本模组（一个 jar） |
| 客户端 | 本模组 + ChatImage（可选；装了体验更好） |
| 原版客户端 | 能进服，看到 `[[CICode,url=file:///image_relay/…]]` 文本（服务端会私聊提示安装） |

单人和“对局域网开放”时，开世界的玩家 JVM 就是服务端，不需要额外装服。

## 两种客户端模式

### A. 装了 ChatImage（推荐）

![img](https://raw.githubusercontent.com/wandou12581/imagetransfer/refs/heads/1.0.0/img/img.png)
- 图片消息内联显示**预览图**（约 100–200 KB），hover/GIF/查看器都由 ChatImage 负责；
- 每条图片消息后有一行绿色 **`[下载图片]`**，点了才下载原图；
- 下载完成后显示：

  ```
  [图传] 原图下载完成： [图片] [复制路径]
  ```

  原图以 CICode 形式重新渲染一次，`[复制路径]` 复制真实缓存路径；
- 失败会提示原因并带 `[重试]`；成功后再点显示「重复操作」。

### B. 没装 ChatImage（文本模式）

收到的图片消息变成：

```
[图片 xxxxxxxx] [接收] [原图] [拒收]
```
![txt](https://raw.githubusercontent.com/wandou12581/imagetransfer/refs/heads/1.0.0/img/txt.png)

- `[接收]`：下载预览，提示「预览已下载至 <路径>」（路径可点开文件夹，旁边 `[复制路径]`）；
- `[原图]`：下载完整原图（会提示预计耗时）；
- `[拒收]`：不下载；

![txt2](https://raw.githubusercontent.com/wandou12581/imagetransfer/refs/heads/1.0.0/img/txt2.gif)

- 三个按钮共享一条消息的状态：第一次操作后进入终态，再点任意按钮都是灰色「重复操作」；
- 失败/超时保持可重试，失败提示带 `[重试]`，重试 1.5 秒冷却；
- 自己发的图显示 `[图片 xxxxxxxx（你发送的）]`，不弹按钮；
- 没装 ChatImage 也能**拖拽图片进聊天窗口**直接发送。

## 传图方式

![upload](https://raw.githubusercontent.com/wandou12581/imagetransfer/refs/heads/1.0.0/img/upload.gif)
1. **拖拽**图片文件进聊天窗口；
2. **Ctrl+V** 粘贴（ChatImage 提供的入口）；
3. 手打/粘贴 CICode 里的本地路径；
4. `/imagetransfer upload <绝对路径>`（简写 `/img upload <路径>`）。

四种都会在发送前被拦下：读文件 → 上传（顺带生成预览）→ 替换成短链 → 再发出。
上传中显示「上传中 N/M」；失败红色提示且整条消息不发。

## 目录布局

```
<游戏/服务端目录>/imagetransfer/
    server/
        media/            服务端内容库（文件名 = 内容 id）
        media/previews/   预览图（随原图清理）
        relay/            旧 ChatImage 兼容中转（data / pinned / parts / index.json）
    client/
        cache/            客户端磁盘缓存（data / index.json）
config/imagetransfer/
    server.conf           服务端配置
    client.conf           客户端配置
```

旧目录（`image-relay/`、`image-relay-media/`、`image-cache/`、`imagetransfer/{media,relay,cache}`）启动时自动迁移；旧的 `imagerelay.conf` / `image-cache.conf` 会复制到新位置后删除。

## 命令

### 游戏内（无需 OP）

```
/imagetransfer upload <绝对路径>     上传并发一张图（简写 /img upload <路径>）
/imagetransfer client set <key> <value>
/imagetransfer client list
/imagetransfer client reload
```

按钮内部使用 `/it accept|full|reject|dl <id> <token>`，玩家一般不需要手打。

### 服务端（权限 2，同样可用简写 /img）

```
/imagetransfer status                              查看旧中转状态
/imagetransfer gc                                  手动清理旧中转
/imagetransfer pin <url>                           把某张图标记为 pinned
/imagetransfer selftest                            旧中转自检
/imagetransfer reload                              重载 server.conf
/imagetransfer server set <key> <value>            在线修改服务端配置
/imagetransfer server list                         列出可热改的服务端配置
/imagetransfer server reload                       重载 server.conf
```

> 提示：`/imagetransfer` 与 `/img` 是同一棵命令树；客户端动作（upload / client *）不需要 OP，服务端动作（server * / status / gc / pin / selftest）需要权限 2。

## 可在线修改的配置

### 客户端（5 项，无需 OP）

| key | 显示名 |
|---|---|
| `maxTotalGB` | 缓存上限(GB) |
| `ttlDays` | 缓存保留天数 |
| `maxFileMB` | 单图上限(MB) |
| `minFreeDiskGB` | 最小剩余空间(GB) |
| `textModeTimeoutSeconds` | 文本模式超时(秒) |

### 服务端（12 项，权限 2）

| key | 显示名 |
|---|---|
| `maxImageMB` | 单图上限(MB) |
| `mediaKbpsTotal` | 媒体总出口限速(Kbps) |
| `mediaKbpsPerViewer` | 媒体单人限速(Kbps) |
| `ttlDays` | 图片保存天数 |
| `maxTotalGB` | 磁盘容量上限(GB) |
| `maxChunksPerImage` | 单图分块上限 |
| `serverToClientKbps` | 中转单人限速(Kbps) |
| `perPlayerTotalKbps` | 玩家总限速(Kbps) |
| `globalKbps` | 全服总限速(Kbps) |
| `chunkBytes` | 分块字节数 |
| `maxSendsPerMinute` | 每分钟上传次数 |
| `concurrentUploadsPerPlayer` | 每人并发上传数 |

- 键名支持 Tab 补全；越界会 clamp 并提示实际生效值；
- `client set/list` 由服务端转发给发起者客户端执行，不需要 OP；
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
S2C image_relay:client_reload / client_config_set / client_config_list
```

- `mediaId = <64 位 hex sha256>.<ext>`（扩展名由魔数判定：png/jpg/gif/webp/bmp）；
- 分块 24 KiB，落盘 `tmp` + 原子移动，同一张图只存一份；
- 清理：512 MB + 7 天（按 mtime，访问不续期）；
- 每玩家 1.5 秒上传冷却（预览上传豁免）、最多 4 个并发、超时/断线自动回收。

## 从源码构建

需要 JDK 21 和两个仅编译期依赖（不入库，见 `libs/README.txt`）：

```
libs/ChatImage-1.4.7+1.21+fabric.jar
libs/ChatImageCode-0.12.2.jar
```

```bash
./gradlew build
# 产物：build/libs/ImageTransfer-1.1.0.jar
```

## 已知限制

1. 预览只对 >1280px 的图缩小尺寸；小图预览只是重新压缩（字节更小，像素不变）；
2. WebP 预览依赖发送端 ImageIO 能否解码，失败则只传原图；
3. ChatImage 模式依赖 ChatImage 1.4.7 的内部行为（`loadFile`/`sendToServer`），升级 ChatImage 可能失效；
4. 服务端媒体 TTL 固定 7 天 / 512 MB，暂不可配；
5. `autoReloadSeconds` 目前只当开关（>0 即每秒检查 mtime），未严格按秒数节流；
6. 旧版 ChatImage 兼容中转仍保留，与 `chatimage` 服务端二选一；
7. 外接图床只有 `MediaSource` 接口与注释配置，尚未实现。

## 许可

MIT。第三方组件：AtomChat（MIT）、ChatImage（MIT），协议/渲染思路来源已在注释与本文标注。
