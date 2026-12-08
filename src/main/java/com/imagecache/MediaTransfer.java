package com.imagecache;

import com.imagerelay.net.MediaIds;
import com.imagerelay.net.MediaPayloads;
import io.github.kituin.ChatImageCode.FileImageHandler;
import net.fabricmc.fabric.api.client.networking.v1.ClientPlayNetworking;
import net.minecraft.client.Minecraft;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.Consumer;

/**
 * 客户端的媒体上传/拉取状态机（协议结构与 AtomChat 一致，MIT）。
 */
public final class MediaTransfer {

    private static final Minecraft MC = Minecraft.getInstance();

    private static final Map<UUID, Consumer<String>> UPLOAD_CALLBACKS = new ConcurrentHashMap<>();
    private static final Map<String, FetchState> FETCHES = new ConcurrentHashMap<>();

    private MediaTransfer() {
    }

    /** 上传失败原因或成功后的 mediaId 都通过回调给主线程。 */
    public static void upload(Path file, Consumer<String> callback) {
        ImageCacheMod.io().submit(() -> {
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
            long max = (long) ImageCacheMod.CONFIG.maxFileMB * 1024 * 1024;
            if (bytes.length <= 0 || bytes.length > max) {
                MC.execute(() -> callback.accept("too_large"));
                return;
            }
            UUID uploadId = UUID.randomUUID();
            UPLOAD_CALLBACKS.put(uploadId, callback);
            String fileName = file.getFileName().toString();
            MC.execute(() -> sendUpload(uploadId, fileName, bytes));
        });
    }

    private static void sendUpload(UUID uploadId, String name, byte[] bytes) {
        try {
            ClientPlayNetworking.send(new MediaPayloads.UploadStart(uploadId, name, bytes.length));
            for (int offset = 0; offset < bytes.length; offset += MediaIds.CHUNK_BYTES) {
                int len = Math.min(MediaIds.CHUNK_BYTES, bytes.length - offset);
                ClientPlayNetworking.send(new MediaPayloads.UploadChunk(
                        uploadId, offset, Arrays.copyOfRange(bytes, offset, offset + len)));
            }
            ClientPlayNetworking.send(new MediaPayloads.UploadFinish(uploadId));
        } catch (Throwable t) {
            ImageCacheMod.LOGGER.warn("[ImageCache] 上传发送失败: {}", t.toString());
            Consumer<String> cb = UPLOAD_CALLBACKS.remove(uploadId);
            if (cb != null) cb.accept("send_failed");
        }
    }

    public static void onUploadResult(MediaPayloads.UploadResult result) {
        Consumer<String> cb = UPLOAD_CALLBACKS.remove(result.uploadId());
        if (cb == null) return;
        String id = result.mediaId();
        if (id == null || id.isEmpty()) {
            cb.accept("error:" + (result.error() == null ? "" : result.error()));
        } else {
            cb.accept(id);
        }
    }

    /** 向服务端要一张图；拿到完整字节后交给 ChatImage 渲染，并写入本地缓存。 */
    public static void fetch(String mediaId, String url) {
        FETCHES.computeIfAbsent(mediaId, k -> new FetchState(url));
        try {
            ClientPlayNetworking.send(new MediaPayloads.Fetch(mediaId));
        } catch (Throwable t) {
            ImageCacheMod.LOGGER.warn("[ImageCache] 请求图片失败: {}", t.toString());
        }
    }

    public static void onData(MediaPayloads.Data data) {
        FetchState state = FETCHES.get(data.mediaId());
        if (state == null) return;
        if (!state.accept(data)) {
            FETCHES.remove(data.mediaId());
            return;
        }
        if (state.complete()) {
            FETCHES.remove(data.mediaId());
            byte[] bytes = state.bytes();
            String url = state.url();
            MC.execute(() -> {
                try {
                    FileImageHandler.loadFile(bytes, url);
                } catch (Throwable t) {
                    ImageCacheMod.LOGGER.warn("[ImageCache] 渲染失败 {}: {}", url, t.toString());
                }
                ImageCacheMod.io().submit(() -> ImageCacheMod.CACHE.write(
                        url, bytes,
                        (long) ImageCacheMod.CONFIG.maxFileMB * 1024 * 1024,
                        (long) ImageCacheMod.CONFIG.minFreeDiskGB * 1024 * 1024 * 1024));
            });
        }
    }

    public static void onMissing(MediaPayloads.Missing missing) {
        FETCHES.remove(missing.mediaId());
        ImageCacheMod.LOGGER.warn("[ImageCache] 服务端没有这张图: {}", missing.mediaId());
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
                if (data.totalBytes() <= 0 || data.totalBytes() > 64 * 1024 * 1024) return false;
                buffer = new byte[data.totalBytes()];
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
