package com.imagecache;

import com.imagerelay.net.MediaIds;
import com.imagerelay.net.MediaPayloads;
import io.github.kituin.ChatImageCode.FileImageHandler;
import net.fabricmc.fabric.api.client.networking.v1.ClientPlayNetworking;
import net.minecraft.client.Minecraft;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Deque;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.Consumer;

/**
 * 客户端媒体上传/下载状态机（协议结构参考 AtomChat，MIT）。
 * 下载：串行队列 + 按 id 合并请求 + 成功/失败回调；默认先取预览，缺预览自动回落原图。
 */
public final class MediaTransfer {

    private static final Minecraft MC = Minecraft.getInstance();

    private static final Map<UUID, Consumer<String>> UPLOAD_CALLBACKS = new ConcurrentHashMap<>();
    private static final Map<UUID, Long> UPLOAD_CREATED = new ConcurrentHashMap<>();
    private static final Map<String, FetchState> FETCHES = new ConcurrentHashMap<>();

    private static final Deque<Req> QUEUE = new ArrayDeque<>();
    private static Req current;
    private static long currentSince;
    private static final long FETCH_TIMEOUT_MS = 30_000L;

    /** 一次下载请求（同 id+preview 会合并，多个界面/消息共用一次网络下载）。 */
    private static final class Req {
        final String id;
        final String url;
        final boolean preview;
        final boolean saveOnly;
        final List<Runnable> oks = new ArrayList<>();
        final List<Consumer<String>> fails = new ArrayList<>();

        Req(String id, String url, boolean preview, boolean saveOnly) {
            this.id = id;
            this.url = url;
            this.preview = preview;
            this.saveOnly = saveOnly;
        }
    }

    private MediaTransfer() {
    }

    // ---------------------------------------------------------------- 上传

    public static void upload(Path file, Consumer<String> callback) {
        boolean withPreview = ImageCacheMod.CONFIG == null || ImageCacheMod.CONFIG.previewEnabled;
        upload(file, withPreview, callback);
    }

    public static void upload(Path file, boolean withPreview, Consumer<String> callback) {
        ImageCacheMod.io().submit(() -> {
            long max = (long) ImageCacheMod.CONFIG.maxFileMB * 1024 * 1024;
            try {
                long size = Files.size(file);
                if (size <= 0 || size > max) {
                    MC.execute(() -> callback.accept("too_large"));
                    return;
                }
            } catch (IOException e) {
                ImageCacheMod.LOGGER.warn("[ImageCache] 读取文件失败 {}: {}", file, e.getMessage());
                MC.execute(() -> callback.accept("io"));
                return;
            }
            byte[] bytes;
            try {
                bytes = Files.readAllBytes(file);
            } catch (IOException e) {
                ImageCacheMod.LOGGER.warn("[ImageCache] 读取文件失败 {}: {}", file, e.getMessage());
                MC.execute(() -> callback.accept("io"));
                return;
            }
            String ext = MediaIds.extensionOf(bytes);
            if (ext == null) {
                MC.execute(() -> callback.accept("not_image"));
                return;
            }
            byte[] preview = null;
            if (withPreview) {
                int minKB = ImageCacheMod.CONFIG.previewMinKB;
                if (bytes.length >= minKB * 1024L) {
                    preview = Previewer.make(bytes, ImageCacheMod.CONFIG.previewMaxEdge,
                            ImageCacheMod.CONFIG.previewQuality);
                    if (preview != null && preview.length >= bytes.length) preview = null;
                }
            }
            byte[] finalPreview = preview;
            if (finalPreview != null) {
                ImageCacheMod.LOGGER.info("[ImageCache] 已生成预览 {} KB（原图 {} KB）",
                        finalPreview.length / 1024, bytes.length / 1024);
            }
            UUID uploadId = UUID.randomUUID();
            UPLOAD_CALLBACKS.put(uploadId, id -> {
                if (MediaIds.isSafeId(id)) {
                    OwnImages.add(id);
                    if (finalPreview != null) {
                        UUID previewId = UUID.randomUUID();
                        previewCallback(previewId, id);
                        MC.execute(() -> sendUpload(previewId, "preview", finalPreview, true, id));
                    }
                }
                callback.accept(id);
            });
            UPLOAD_CREATED.put(uploadId, System.currentTimeMillis());
            String fileName = file.getFileName().toString();
            MC.execute(() -> sendUpload(uploadId, fileName, bytes, false, ""));
        });
    }

    private static void previewCallback(UUID previewUpload, String parentId) {
        UPLOAD_CREATED.put(previewUpload, System.currentTimeMillis());
        UPLOAD_CALLBACKS.put(previewUpload, id -> {
            if (MediaIds.isSafeId(id)) {
                ImageCacheMod.LOGGER.info("[ImageCache] 预览上传成功 {}", parentId);
            } else {
                ImageCacheMod.LOGGER.warn("[ImageCache] 预览上传失败 {}: {}", parentId, id);
            }
        });
    }

    private static void sendUpload(UUID uploadId, String name, byte[] bytes, boolean preview, String parentId) {
        try {
            ClientPlayNetworking.send(new MediaPayloads.UploadStart(uploadId, name, bytes.length, preview, parentId));
            for (int offset = 0; offset < bytes.length; offset += MediaIds.CHUNK_BYTES) {
                int len = Math.min(MediaIds.CHUNK_BYTES, bytes.length - offset);
                ClientPlayNetworking.send(new MediaPayloads.UploadChunk(
                        uploadId, offset, Arrays.copyOfRange(bytes, offset, offset + len)));
            }
            ClientPlayNetworking.send(new MediaPayloads.UploadFinish(uploadId));
        } catch (Throwable t) {
            ImageCacheMod.LOGGER.warn("[ImageCache] 上传发送失败: {}", t.toString());
            UPLOAD_CREATED.remove(uploadId);
            Consumer<String> cb = UPLOAD_CALLBACKS.remove(uploadId);
            if (cb != null) cb.accept("send_failed");
        }
    }

    public static void onUploadResult(MediaPayloads.UploadResult result) {
        UPLOAD_CREATED.remove(result.uploadId());
        Consumer<String> cb = UPLOAD_CALLBACKS.remove(result.uploadId());
        if (cb == null) return;
        String id = result.mediaId();
        if (id == null || id.isEmpty()) {
            cb.accept("error:" + (result.error() == null ? "" : result.error()));
        } else {
            cb.accept(id);
        }
    }

    // ---------------------------------------------------------------- 下载

    /** ChatImage 模式：识别到 relay url 时调用。 */
    public static void fetch(String mediaId, String url) {
        submit(mediaId, url, false, null, null);
    }

    public static void fetchPreview(String mediaId, String url) {
        submit(mediaId, url, true, null, null);
    }

    /** 文本模式：带成功/失败回调。 */
    public static void submit(String id, String url, boolean preview, Runnable ok, Consumer<String> fail) {
        submit0(new Req(id, url, preview, false), ok, fail);
    }

    /** ChatImage 模式：只下载存盘，不调用 loadFile 渲染。 */
    public static void submitSave(String id, String url, Runnable ok, Consumer<String> fail) {
        submit0(new Req(id, url, false, true), ok, fail);
    }

    private static void submit0(Req req, Runnable ok, Consumer<String> fail) {
        if (req.id == null || req.id.isEmpty()) return;
        Req existing = find(req.id, req.preview, req.saveOnly);
        if (existing != null) {
            if (ok != null) existing.oks.add(ok);
            if (fail != null) existing.fails.add(fail);
            return;
        }
        if (ok != null) req.oks.add(ok);
        if (fail != null) req.fails.add(fail);
        QUEUE.addLast(req);
        pump();
    }

    private static Req find(String id, boolean preview, boolean saveOnly) {
        if (current != null && current.id.equals(id) && current.preview == preview
                && current.saveOnly == saveOnly) return current;
        for (Req r : QUEUE) {
            if (r.id.equals(id) && r.preview == preview && r.saveOnly == saveOnly) return r;
        }
        return null;
    }

    private static void pump() {
        if (current != null) return;
        Req req = QUEUE.pollFirst();
        if (req == null) return;
        current = req;
        currentSince = System.currentTimeMillis();
        FETCHES.put(req.id, new FetchState(req.url));
        try {
            if (req.preview) {
                ClientPlayNetworking.send(new MediaPayloads.PreviewRequest(req.id));
            } else {
                ClientPlayNetworking.send(new MediaPayloads.Fetch(req.id));
            }
        } catch (Throwable t) {
            ImageCacheMod.LOGGER.warn("[ImageCache] 请求图片失败: {}", t.toString());
            failCurrent("send_failed");
        }
    }

    private static void finish() {
        if (current != null) FETCHES.remove(current.id);
        current = null;
        pump();
    }

    /** 每秒调用：下载卡住时放弃并通知失败。 */
    public static void tick() {
        long now = System.currentTimeMillis();
        // 上传回调兜底超时：服务端不回包（断线/丢包）时清理残留，避免 map 无限增长
        for (var it = UPLOAD_CREATED.entrySet().iterator(); it.hasNext(); ) {
            var e = it.next();
            if (now - e.getValue() < 60_000L) continue;
            it.remove();
            Consumer<String> cb = UPLOAD_CALLBACKS.remove(e.getKey());
            if (cb != null) MC.execute(() -> cb.accept("timeout"));
        }
        if (current == null) return;
        if (now - currentSince < FETCH_TIMEOUT_MS) return;
        ImageCacheMod.LOGGER.warn("[ImageCache] 下载超时: {}", current.id);
        failCurrent("timeout");
    }

    private static void failCurrent(String reason) {
        Req req = current;
        current = null;
        if (req != null) {
            FETCHES.remove(req.id);
            for (Consumer<String> f : req.fails) {
                try {
                    f.accept(reason);
                } catch (Throwable ignored) {
                }
            }
        }
        pump();
    }

    /** 服务端在开始发送前给的元信息：用于估时。 */
    public static void onMeta(MediaPayloads.MediaMeta meta) {
        if (meta == null) return;
        if (meta.preview()) return;
        if (meta.totalBytes() <= 0 || meta.kbpsPerViewer() <= 0) return;
        double seconds = meta.totalBytes() / (meta.kbpsPerViewer() * 1000.0 / 8.0);
        if (seconds >= 3 && !ImageCacheMod.HAS_CHATIMAGE) {
            TextMode.reportEta(meta.mediaId(), meta.totalBytes(), seconds);
        }
    }

    public static void onData(MediaPayloads.Data data) {
        FetchState state = FETCHES.get(data.mediaId());
        if (state == null) return;
        if (!state.accept(data)) {
            failCurrent("invalid");
            return;
        }
        if (!state.complete()) return;
        byte[] bytes = state.bytes();
        String url = state.url();
        Req req = current;
        boolean preview = req != null && req.preview;
        boolean saveOnly = req != null && req.saveOnly;
        finish();
        if (!ImageCacheMod.HAS_CHATIMAGE || saveOnly) {
            String key = preview ? url + "#preview" : url;
            ImageCacheMod.io().submit(() -> {
                boolean stored = ImageCacheMod.CACHE.write(key, bytes,
                        (long) ImageCacheMod.CONFIG.maxFileMB * 1024 * 1024,
                        (long) ImageCacheMod.CONFIG.minFreeDiskGB * 1024 * 1024 * 1024);
                Path file = stored ? ImageCacheMod.CACHE.fileFor(key) : null;
                MC.execute(() -> {
                    if (stored && file != null) {
                        if (!ImageCacheMod.HAS_CHATIMAGE) {
                            TextMode.reportSaved(data.mediaId(), file, false, preview);
                        }
                        if (req != null) {
                            for (Runnable r : req.oks) {
                                try {
                                    r.run();
                                } catch (Throwable ignored) {
                                }
                            }
                        }
                    } else if (req != null) {
                        String why = stored ? "cache_write" : "disk_full";
                        for (Consumer<String> f : req.fails) f.accept(why);
                    }
                });
            });
            return;
        }
        MC.execute(() -> {
            try {
                FileImageHandler.loadFile(bytes, url);
            } catch (Throwable t) {
                ImageCacheMod.LOGGER.warn("[ImageCache] 渲染失败 {}: {}", url, t.toString());
            }
            if (!preview) {
                ImageCacheMod.io().submit(() -> ImageCacheMod.CACHE.write(
                        url, bytes,
                        (long) ImageCacheMod.CONFIG.maxFileMB * 1024 * 1024,
                        (long) ImageCacheMod.CONFIG.minFreeDiskGB * 1024 * 1024 * 1024));
            }
            if (req != null) {
                for (Runnable r : req.oks) {
                    try {
                        r.run();
                    } catch (Throwable ignored) {
                    }
                }
            }
        });
    }

    public static void onMissing(MediaPayloads.Missing missing) {
        Req req = current;
        if (req == null || !req.id.equals(missing.mediaId())) return;
        if (req.preview) {
            // 没有预览 → 同一个请求回落原图
            current = null;
            FETCHES.remove(req.id);
            Req fallback = new Req(req.id, req.url, false, req.saveOnly);
            fallback.oks.addAll(req.oks);
            fallback.fails.addAll(req.fails);
            QUEUE.addFirst(fallback);
            pump();
            return;
        }
        failCurrent("missing");
    }

    private static final class FetchState {
        private final String url;
        private byte[] buffer;
        private int got;

        FetchState(String url) {
            this.url = url;
        }

        String url() {
            return url;
        }

        boolean accept(MediaPayloads.Data data) {
            if (buffer == null) {
                int total = data.totalBytes();
                if (total <= 0 || total > 64 * 1024 * 1024) return false;
                buffer = new byte[total];
            }
            int offset = data.offset();
            byte[] chunk = data.data();
            if (offset < 0 || chunk == null || offset + chunk.length > buffer.length) return false;
            System.arraycopy(chunk, 0, buffer, offset, chunk.length);
            got += chunk.length;
            return true;
        }

        boolean complete() {
            return buffer != null && got >= buffer.length;
        }

        byte[] bytes() {
            return buffer;
        }
    }
}
