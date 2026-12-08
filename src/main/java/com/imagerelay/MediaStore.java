package com.imagerelay;

import com.imagerelay.net.MediaIds;
import com.imagerelay.net.MediaPayloads;
import com.imagerelay.net.MediaUploadBuffer;
import net.fabricmc.fabric.api.networking.v1.ServerPlayNetworking;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerPlayer;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.Arrays;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

/**
 * 服务端媒体托管：内容寻址落盘 + 按需回传（设计参考 AtomChat，MIT）。
 * 只走游戏连接，不开 HTTP 端口。
 */
public final class MediaStore {

    private static final int MAX_PENDING_PER_PLAYER = 4;
    private static final long STALE_UPLOAD_MS = 60_000L;
    private static final long RETENTION_MS = 7L * 24 * 3600 * 1000;
    private static final long MAX_STORE_BYTES = 512L * 1024 * 1024;

    private static final class Pending {
        final MediaUploadBuffer buffer;
        final long startedAt;

        Pending(MediaUploadBuffer buffer, long startedAt) {
            this.buffer = buffer;
            this.startedAt = startedAt;
        }
    }

    private final RelayConfig cfg;
    private final Path gameDir;
    private final Map<UUID, Map<UUID, Pending>> uploads = new ConcurrentHashMap<>();
    private final Map<UUID, Long> lastUpload = new ConcurrentHashMap<>();
    private Path mediaDir;
    private MinecraftServer server;

    public MediaStore(RelayConfig cfg, Path gameDir) {
        this.cfg = cfg;
        this.gameDir = gameDir;
    }

    public void bind(MinecraftServer server) {
        this.server = server;
        this.mediaDir = Paths.media(gameDir);
        try {
            Files.createDirectories(mediaDir);
        } catch (IOException e) {
            ImageRelay.LOGGER.warn("[ImageRelay] 媒体目录创建失败: {}", e.getMessage());
        }
        ImageRelay.LOGGER.info("[ImageRelay] 媒体托管就绪 {}", mediaDir);
    }

    public Path dir() {
        return mediaDir;
    }

    // ---------------------------------------------------------------- 上传

    public void onStart(ServerPlayer player, MediaPayloads.UploadStart msg) {
        if (msg.uploadId() == null) return;
        long now = System.currentTimeMillis();
        Map<UUID, Pending> existing = uploads.get(player.getUUID());
        if (existing != null && existing.size() >= MAX_PENDING_PER_PLAYER) {
            result(player, msg.uploadId(), "", "busy");
            return;
        }
        Long last = lastUpload.get(player.getUUID());
        if (last != null && now - last < 1500L) {
            result(player, msg.uploadId(), "", "rate_limited");
            return;
        }
        long maxBytes = (long) cfg.maxImageMB * 1024 * 1024;
        if (msg.totalBytes() <= 0 || msg.totalBytes() > maxBytes) {
            result(player, msg.uploadId(), "", "too_large");
            return;
        }
        lastUpload.put(player.getUUID(), now);
        uploads.computeIfAbsent(player.getUUID(), k -> new ConcurrentHashMap<>())
                .put(msg.uploadId(), new Pending(new MediaUploadBuffer(msg.totalBytes(), (int) maxBytes), now));
    }

    public void onChunk(ServerPlayer player, MediaPayloads.UploadChunk msg) {
        Pending pending = pending(player.getUUID(), msg.uploadId());
        if (pending == null) return;
        if (!pending.buffer.write(msg.offset(), msg.data())) {
            remove(player.getUUID(), msg.uploadId());
            result(player, msg.uploadId(), "", "invalid");
        }
    }

    public void onFinish(ServerPlayer player, MediaPayloads.UploadFinish msg) {
        Pending pending = remove(player.getUUID(), msg.uploadId());
        if (pending == null) return;
        if (!pending.buffer.isComplete()) {
            result(player, msg.uploadId(), "", "incomplete");
            return;
        }
        byte[] content = pending.buffer.bytes();
        MinecraftServer srv = player.getServer();
        if (srv == null) return;
        srv.execute(() -> store(player, msg.uploadId(), content));
    }

    private void store(ServerPlayer player, UUID uploadId, byte[] content) {
        String ext = MediaIds.extensionOf(content);
        if (ext == null) {
            result(player, uploadId, "", "not_image");
            return;
        }
        String mediaId = MediaIds.idFor(content, ext);
        try {
            Path file = mediaDir.resolve(mediaId);
            if (!Files.exists(file)) {
                Path tmp = mediaDir.resolve(mediaId + ".tmp");
                Files.write(tmp, content);
                Files.move(tmp, file, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
            }
            prune();
            ImageRelay.LOGGER.info("[ImageRelay] 入库媒体 {} ({} 字节)", mediaId, content.length);
            result(player, uploadId, mediaId, "");
        } catch (IOException e) {
            ImageRelay.LOGGER.warn("[ImageRelay] 媒体写盘失败: {}", e.getMessage());
            result(player, uploadId, "", "io");
        }
    }

    // ---------------------------------------------------------------- 下载

    public void onFetch(ServerPlayer player, MediaPayloads.Fetch msg) {
        String mediaId = msg.mediaId();
        if (!MediaIds.isSafeId(mediaId)) {
            missing(player, mediaId);
            return;
        }
        MinecraftServer srv = player.getServer();
        if (srv == null) return;
        srv.execute(() -> stream(player, mediaId));
    }

    private void stream(ServerPlayer player, String mediaId) {
        try {
            Path file = mediaDir.resolve(mediaId);
            if (!Files.isRegularFile(file)) {
                missing(player, mediaId);
                return;
            }
            byte[] bytes = Files.readAllBytes(file);
            if (bytes.length == 0 || bytes.length > cfg.maxImageBytes()) {
                missing(player, mediaId);
                return;
            }
            for (int offset = 0; offset < bytes.length; offset += MediaIds.CHUNK_BYTES) {
                int len = Math.min(MediaIds.CHUNK_BYTES, bytes.length - offset);
                ServerPlayNetworking.send(player, new MediaPayloads.Data(
                        mediaId, offset, bytes.length, Arrays.copyOfRange(bytes, offset, offset + len)));
            }
        } catch (IOException e) {
            missing(player, mediaId);
        }
    }

    // ---------------------------------------------------------------- 维护

    public void tick() {
        long now = System.currentTimeMillis();
        for (Map.Entry<UUID, Map<UUID, Pending>> e : uploads.entrySet()) {
            e.getValue().entrySet().removeIf(en -> now - en.getValue().startedAt > STALE_UPLOAD_MS);
            if (e.getValue().isEmpty()) uploads.remove(e.getKey());
        }
    }

    public void forgetPlayer(UUID uuid) {
        uploads.remove(uuid);
        lastUpload.remove(uuid);
    }

    private void prune() {
        try {
            long now = System.currentTimeMillis();
            long total = 0;
            java.util.List<Path> files = new java.util.ArrayList<>();
            try (var walk = Files.list(mediaDir)) {
                walk.filter(Files::isRegularFile).forEach(files::add);
            }
            for (Path p : files) {
                long age = now - Files.getLastModifiedTime(p).toMillis();
                if (age > RETENTION_MS) {
                    Files.deleteIfExists(p);
                    continue;
                }
                total += Files.size(p);
            }
            if (total <= MAX_STORE_BYTES) return;
            files.sort(java.util.Comparator.comparingLong(p -> {
                try {
                    return Files.getLastModifiedTime(p).toMillis();
                } catch (IOException ex) {
                    return Long.MAX_VALUE;
                }
            }));
            for (Path p : files) {
                if (total <= MAX_STORE_BYTES) break;
                total -= Files.size(p);
                Files.deleteIfExists(p);
            }
        } catch (IOException ignored) {
        }
    }

    private Pending pending(UUID player, UUID uploadId) {
        if (player == null || uploadId == null) return null;
        Map<UUID, Pending> map = uploads.get(player);
        return map == null ? null : map.get(uploadId);
    }

    private Pending remove(UUID player, UUID uploadId) {
        if (player == null || uploadId == null) return null;
        Map<UUID, Pending> map = uploads.get(player);
        if (map == null) return null;
        Pending p = map.remove(uploadId);
        if (map.isEmpty()) uploads.remove(player, map);
        return p;
    }

    private void result(ServerPlayer player, UUID uploadId, String mediaId, String error) {
        if (uploadId == null) return;
        ServerPlayNetworking.send(player, new MediaPayloads.UploadResult(uploadId, mediaId, error));
    }

    private void missing(ServerPlayer player, String mediaId) {
        ServerPlayNetworking.send(player, new MediaPayloads.Missing(mediaId == null ? "" : mediaId));
    }
}
