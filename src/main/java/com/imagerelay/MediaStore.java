package com.imagerelay;

import com.imagerelay.net.MediaIds;
import com.imagerelay.net.MediaPayloads;
import com.imagerelay.net.MediaUploadBuffer;
import net.fabricmc.fabric.api.networking.v1.ServerPlayNetworking;
import net.minecraft.network.chat.Component;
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
        final boolean preview;
        final String parentId;
        final boolean relayOnly;
        final boolean privateSend;

        Pending(MediaUploadBuffer buffer, long startedAt, boolean preview, String parentId,
                boolean relayOnly, boolean privateSend) {
            this.buffer = buffer;
            this.startedAt = startedAt;
            this.preview = preview;
            this.parentId = parentId;
            this.relayOnly = relayOnly;
            this.privateSend = privateSend;
        }
    }

    private volatile RelayConfig cfg;
    private final Path gameDir;
    private final Map<UUID, Map<UUID, Pending>> uploads = new ConcurrentHashMap<>();
    private final Map<UUID, Long> lastUpload = new ConcurrentHashMap<>();
    private final Map<UUID, Boolean> relayOnlyUploads = new ConcurrentHashMap<>();
    private final Map<UUID, Boolean> privateUploads = new ConcurrentHashMap<>();
    private final Map<String, UUID> mediaOwners = new ConcurrentHashMap<>();
    private Path mediaDir;
    private Path previewsDir;
    private MinecraftServer server;
    private MediaSender sender;

    public MediaStore(RelayConfig cfg, Path gameDir) {
        this.cfg = cfg;
        this.gameDir = gameDir;
    }

    public void bind(MinecraftServer server) {
        this.server = server;
        this.mediaDir = Paths.media(gameDir);
        this.previewsDir = mediaDir.resolve("previews");
        this.sender = new MediaSender(cfg);
        try {
            Files.createDirectories(mediaDir);
            Files.createDirectories(previewsDir);
        } catch (IOException e) {
            ImageRelay.LOGGER.warn("[ImageRelay] 媒体目录创建失败: {}", e.getMessage());
        }
        ImageRelay.LOGGER.info("[ImageRelay] 媒体托管就绪 {}", mediaDir);
    }

    public Path dir() {
        return mediaDir;
    }

    /** 热重载：新配置从下一个请求/下一 tick 开始生效。 */
    public void setConfig(RelayConfig cfg) {
        this.cfg = cfg;
        if (sender != null) sender.setConfig(cfg);
    }

    // ---------------------------------------------------------------- 上传

    public void onUploadOptions(MediaPayloads.UploadOptions msg) {
        if (msg == null || msg.uploadId() == null) return;
        relayOnlyUploads.put(msg.uploadId(), msg.relayOnly());
        privateUploads.put(msg.uploadId(), msg.privateSend());
    }

    public UUID ownerOf(String mediaId) {
        return mediaId == null ? null : mediaOwners.get(mediaId);
    }

    public void onStart(ServerPlayer player, MediaPayloads.UploadStart msg) {
        if (msg.uploadId() == null) return;
        if (ImageRelay.CRYPTO != null && ImageRelay.CRYPTO.isLocked(player)) {
            relayOnlyUploads.remove(msg.uploadId());
            privateUploads.remove(msg.uploadId());
            String reason = ImageCryptoService.CRYPTO_ERROR;
            try {
                if (!ServerPlayNetworking.canSend(player, MediaPayloads.KeyRequired.TYPE)) {
                    reason = "图传已加密，请联系管理员更新相关插件";
                }
            } catch (Throwable ignored) {
            }
            result(player, msg.uploadId(), "", reason);
            return;
        }
        boolean relayOnly = Boolean.TRUE.equals(relayOnlyUploads.remove(msg.uploadId()));
        boolean privateSend = Boolean.TRUE.equals(privateUploads.remove(msg.uploadId()));
        long now = System.currentTimeMillis();
        Map<UUID, Pending> existing = uploads.get(player.getUUID());
        if (existing != null && existing.size() >= MAX_PENDING_PER_PLAYER) {
            previewStartFailed(player, msg, "busy");
            result(player, msg.uploadId(), "", "busy");
            return;
        }
        // 预览紧跟着原图上传，跳过“每 1.5 秒一次”的上传冷却，否则必被自己的原图卡住
        if (!msg.preview()) {
            Long last = lastUpload.get(player.getUUID());
            if (last != null && now - last < 1500L) {
                previewStartFailed(player, msg, "rate_limited");
                result(player, msg.uploadId(), "", "rate_limited");
                return;
            }
        }
        long maxBytes = msg.preview() ? 512L * 1024 : (long) cfg.maxImageMB * 1024 * 1024;
        if (msg.totalBytes() <= 0 || msg.totalBytes() > maxBytes) {
            previewStartFailed(player, msg, "too_large");
            result(player, msg.uploadId(), "", "too_large");
            return;
        }
        String parentId = msg.preview() ? msg.parentId() : null;
        if (msg.preview() && (parentId == null || !MediaIds.isSafeId(parentId))) {
            previewStartFailed(player, msg, "invalid");
            result(player, msg.uploadId(), "", "invalid");
            return;
        }
        if (!msg.preview()) lastUpload.put(player.getUUID(), now);
        uploads.computeIfAbsent(player.getUUID(), k -> new ConcurrentHashMap<>())
                .put(msg.uploadId(), new Pending(new MediaUploadBuffer(msg.totalBytes(), (int) maxBytes),
                        now, msg.preview(), parentId, relayOnly, privateSend));
    }

    public void onChunk(ServerPlayer player, MediaPayloads.UploadChunk msg) {
        Pending pending = pending(player.getUUID(), msg.uploadId());
        if (pending == null) return;
        byte[] data = msg.data();
        if (ImageRelay.CRYPTO != null && ImageRelay.CRYPTO.enabled()) {
            data = ImageRelay.CRYPTO.decryptFrom(player, "U|" + msg.uploadId() + "|" + msg.offset(), data);
            if (data == null) {
                remove(player.getUUID(), msg.uploadId());
                result(player, msg.uploadId(), "", ImageCryptoService.CRYPTO_ERROR);
                return;
            }
        }
        if (!pending.buffer.write(msg.offset(), data)) {
            remove(player.getUUID(), msg.uploadId());
            result(player, msg.uploadId(), "", "invalid");
        }
    }

    public void onFinish(ServerPlayer player, MediaPayloads.UploadFinish msg) {
        Pending pending = remove(player.getUUID(), msg.uploadId());
        if (pending == null) return;
        if (!pending.buffer.isComplete()) {
            if (pending.preview) previewFailed(player, pending.parentId, "incomplete");
            result(player, msg.uploadId(), "", "incomplete");
            return;
        }
        byte[] content = pending.buffer.bytes();
        MinecraftServer srv = player.getServer();
        if (srv == null) return;
        srv.execute(() -> store(player, msg.uploadId(), content, pending));
    }

    private void store(ServerPlayer player, UUID uploadId, byte[] content, Pending pending) {
        String ext = MediaIds.extensionOf(content);
        if (ext == null) {
            if (pending != null && pending.preview) previewFailed(player, pending.parentId, "not_image");
            result(player, uploadId, "", "not_image");
            return;
        }
        if (pending != null && pending.preview) {
            storePreview(player, uploadId, content, ext, pending.parentId);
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
            mediaOwners.put(mediaId, player.getUUID());
            result(player, uploadId, mediaId, "");
            boolean relayOnly = pending != null && pending.relayOnly;
            boolean privateSend = pending != null && pending.privateSend;
            if (ImageRelay.HOST != null && !relayOnly) ImageRelay.HOST.begin(player, uploadId, mediaId);
            if (!privateSend) hintPlayersWithoutMod();
        } catch (IOException e) {
            ImageRelay.LOGGER.warn("[ImageRelay] 媒体写盘失败: {}", e.getMessage());
            result(player, uploadId, "", "io");
        }
    }

    /** 预览入库：存到 previews/&lt;原图id&gt;.&lt;ext&gt;，不进入内容寻址索引。 */
    private void storePreview(ServerPlayer player, UUID uploadId, byte[] content, String ext, String parentId) {
        try {
            Path file = previewsDir.resolve(parentId + "." + ext);
            Path tmp = previewsDir.resolve(parentId + "." + ext + ".tmp");
            Files.write(tmp, content);
            Files.move(tmp, file, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
            ImageRelay.LOGGER.info("[ImageRelay] 入库预览 {} ({} 字节)", parentId, content.length);
            result(player, uploadId, parentId, "");
            if (ImageRelay.HOST != null) {
                int dot = parentId.indexOf('.');
                String hash = dot > 0 ? parentId.substring(0, dot) : parentId;
                ImageRelay.HOST.previewStored(player, parentId, file, "preview-" + hash + "." + ext);
            }
        } catch (IOException e) {
            ImageRelay.LOGGER.warn("[ImageRelay] 预览写盘失败: {}", e.getMessage());
            previewFailed(player, parentId, "io");
            result(player, uploadId, "", "io");
        }
    }

    private void previewStartFailed(ServerPlayer player, MediaPayloads.UploadStart msg, String reason) {
        if (msg != null && msg.preview() && msg.parentId() != null && ImageRelay.HOST != null) {
            ImageRelay.HOST.previewFailed(player, msg.parentId(), reason);
        }
    }

    private void previewFailed(ServerPlayer player, String parentId, String reason) {
        if (parentId != null && ImageRelay.HOST != null) {
            ImageRelay.HOST.previewFailed(player, parentId, reason);
        }
    }

    // ---------------------------------------------------------------- 下载

    public void onPreview(ServerPlayer player, MediaPayloads.PreviewRequest msg) {
        String mediaId = msg.mediaId();
        if (!MediaIds.isSafeId(mediaId)) {
            missing(player, mediaId);
            return;
        }
        if (ImageRelay.CRYPTO != null && ImageRelay.CRYPTO.isLocked(player)) {
            if (!ImageRelay.CRYPTO.sendKeyRequired(player, mediaId)) missing(player, mediaId);
            return;
        }
        if (ImageRelay.PRIVATE != null && !ImageRelay.PRIVATE.canView(player.getUUID(), mediaId)) {
            missing(player, mediaId);
            return;
        }
        MinecraftServer srv = player.getServer();
        if (srv == null) return;
        srv.execute(() -> {
            Path file = findPreview(mediaId);
            if (file == null) {
                missing(player, mediaId);
                return;
            }
            try {
                long size = Files.size(file);
                if (size <= 0) {
                    missing(player, mediaId);
                    return;
                }
                ServerPlayNetworking.send(player, new MediaPayloads.MediaMeta(
                        mediaId, (int) size, cfg.mediaKbpsPerViewer, true));
                sender.send(player, mediaId, file);
            } catch (IOException e) {
                missing(player, mediaId);
            }
        });
    }

    private Path findPreview(String mediaId) {
        try (var list = Files.list(previewsDir)) {
            return list.filter(p -> {
                String n = p.getFileName().toString();
                return n.startsWith(mediaId + ".") && !n.endsWith(".tmp");
            }).findFirst().orElse(null);
        } catch (IOException e) {
            return null;
        }
    }

    public void onFetch(ServerPlayer player, MediaPayloads.Fetch msg) {
        String mediaId = msg.mediaId();
        if (!MediaIds.isSafeId(mediaId)) {
            missing(player, mediaId);
            return;
        }
        if (ImageRelay.CRYPTO != null && ImageRelay.CRYPTO.isLocked(player)) {
            if (!ImageRelay.CRYPTO.sendKeyRequired(player, mediaId)) missing(player, mediaId);
            return;
        }
        if (ImageRelay.PRIVATE != null && !ImageRelay.PRIVATE.canView(player.getUUID(), mediaId)) {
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
            long size = Files.size(file);
            if (size <= 0 || size > cfg.maxImageBytes()) {
                missing(player, mediaId);
                return;
            }
            ServerPlayNetworking.send(player, new MediaPayloads.MediaMeta(
                    mediaId, (int) size, cfg.mediaKbpsPerViewer, false));
            sender.send(player, mediaId, file);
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
        if (sender != null) sender.tick();
    }

    public void forgetPlayer(UUID uuid) {
        uploads.remove(uuid);
        lastUpload.remove(uuid);
        if (sender != null) sender.forget(uuid);
    }

    /** 密钥重置/关闭时取消全部未完成上传并通知现有客户端（旧客户端收到普通 UploadResult 错误）。 */
    public void cancelUploads(String error) {
        MinecraftServer srv = server;
        for (Map.Entry<UUID, Map<UUID, Pending>> e : uploads.entrySet()) {
            UUID playerId = e.getKey();
            ServerPlayer player = srv == null ? null : srv.getPlayerList().getPlayer(playerId);
            for (UUID uploadId : e.getValue().keySet()) {
                if (player != null) {
                    result(player, uploadId, "", error == null ? "cancelled" : error);
                }
            }
        }
        uploads.clear();
        relayOnlyUploads.clear();
        privateUploads.clear();
    }

    /** 图片入库后，给所有“客户端没装本模组”的在线玩家发一条提示（每张图都发，不节流）。 */
    private void hintPlayersWithoutMod() {
        MinecraftServer srv = server;
        if (srv == null) return;
        for (ServerPlayer p : srv.getPlayerList().getPlayers()) {
            try {
                if (ServerPlayNetworking.canSend(p, MediaPayloads.Data.TYPE)) continue;
            } catch (Throwable ignored) {
                continue;
            }
            p.sendSystemMessage(ChatPrefix.of().append(
                    Component.literal("如无法显示图片，请联系服主或管理员安装相应插件")));
        }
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
            prunePreviews(now);
        } catch (IOException ignored) {
        }
    }

    /** 预览跟随原图：原图没了或超期的预览一并删除。 */
    private void prunePreviews(long now) {
        try (var list = Files.list(previewsDir)) {
            list.forEach(p -> {
                String n = p.getFileName().toString();
                if (n.endsWith(".tmp")) {
                    try {
                        Files.deleteIfExists(p);
                    } catch (IOException ignored) {
                    }
                    return;
                }
                int dot = n.lastIndexOf('.');
                String parent = dot > 0 ? n.substring(0, dot) : n;
                try {
                    boolean orphan = !Files.exists(mediaDir.resolve(parent));
                    boolean expired = now - Files.getLastModifiedTime(p).toMillis() > RETENTION_MS;
                    if (orphan || expired) Files.deleteIfExists(p);
                } catch (IOException ignored) {
                }
            });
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
