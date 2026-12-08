# 图片传输（Image Transfer）

> **代码由 AI 编写。** 媒体传输协议参考并复刻自 [AtomChat](https://github.com/NoWordz/AtomChat-Mod)（MIT），
> 协议文件已注明来源；渲染借 [ChatImage](https://github.com/kitUIN/ChatImage)（MIT）的客户端渲染。

一个 jar 同时是服务端和客户端：

- **服务端**：按内容 id 落盘托管图片，只走游戏连接，不开 HTTP 端口；
- **客户端**：拖拽/粘贴/手打路径都能发，发送前自动上传成 `file:///image_relay/<id>.<ext>` 短链，
  收到图后交给 ChatImage 渲染，并写入本地磁盘缓存。

## 安装

| 端 | 装 |
|---|---|
| 服务端 | 本模组（一个 jar） |
| 客户端 | 本模组 + **ChatImage**（必需，负责渲染） |
| 原版客户端 | 能进服，看到的是 `[[CICode,url=file:///image_relay/…]]` 文本 |

## 目录布局（0.3.0-beta 起统一为小写）

```
<游戏/服务端目录>/imagetransfer/
    media/      服务端内容库（文件名 = 内容 id）
    relay/      旧 ChatImage 兼容中转（data / pinned / parts / index.json）
    cache/      客户端磁盘缓存（data / index.json）
```

> 旧版本的 `image-relay/`、`image-relay-media/`、`image-cache/` 会在启动时**自动迁移**并删除旧目录；
> 旧的配置文件 `imagerelay.conf` / `image-cache.conf` 也会复制到新位置后删除旧文件。

## 配置

```
config/imagetransfer/server.conf    单图上限、旧版中转的配额/限速等
config/imagetransfer/client.conf    缓存目录、上限、TTL
```

## 传图方式

1. **拖拽**图片文件进聊天窗口，回车；
2. **Ctrl+V** 粘贴图片（ChatImage 提供入口）；
3. 手打/粘贴 `CICode` 里的本地路径；
4. `/img <绝对路径>` 直接上传并发送。

四种都会在**发送前**拦下来：读文件 → 上传 → 路径替换成短链 → 再发出。
上传期间左下角显示「上传中 N/M」；失败（文件过大、找不到、上传出错）用**红色**提示，整条消息不发。
成功时绿色提示「已发送 …」。

## 协议（独立通道，不和 `chatimage:*` 冲突）

```
C2S image_relay:media_upload_start / _chunk / _finish  →  S2C media_upload_result(mediaId)
C2S image_relay:media_fetch(mediaId)                    →  S2C media_data… 或 media_missing
```

- `mediaId = <64 位 hex sha256>.<ext>`，扩展名由魔数判定（png/jpg/gif/webp/bmp）；
- 分块 24 KiB；落盘 `imagetransfer/media/<id>`，同图只存一份，`tmp` + 原子改名；
- 清理：512 MB 上限 + 7 天；单图上限走 `server.conf` 的 `maxImageMB`；
- 每玩家 1.5 秒上传冷却、最多 4 个并发、超时/断线自动回收。

## 命令

```
/imagerelay status | gc | reload | pin <url>     （权限 2，服务端）
/img <本地图片绝对路径>                            （客户端）
```

## 已知限制

1. 下载没有令牌桶限速（24 KiB 块一次性连发）；
2. 没有压缩预览，传的是原图（上限 `maxImageMB`）；
3. 上传异步，回车后要等上传完成才真正发出，期间不建议再发第二条；
4. 客户端没装 ChatImage 时，渲染与发送改写自动停用（不会崩溃，只保留服务端能力）；
5. 旧版 ChatImage 兼容中转仍保留，与 `chatimage` 服务端二选一。
