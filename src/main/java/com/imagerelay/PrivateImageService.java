package com.imagerelay;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import com.google.gson.reflect.TypeToken;
import com.imagerelay.host.HostIndex;
import com.imagerelay.net.MediaIds;
import com.imagerelay.net.MediaPayloads;
import net.fabricmc.fabric.api.networking.v1.ServerPlayNetworking;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerPlayer;

import java.io.IOException;
import java.lang.reflect.Type;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/** 私发图片：只通知目标玩家；relay 媒体的下载与图床短码的 HostLookup 按所有者/接收者限制。 */
public final class PrivateImageService {

    public static final class Share {
        public String owner;
        public List<String> recipients = new ArrayList<>();
        public long createdAt;

        public Share() {
        }

        Share(UUID owner, UUID recipient, long createdAt) {
            this.owner = owner.toString();
            this.recipients.add(recipient.toString());
            this.createdAt = createdAt;
        }
    }

    private static final class Data {
        Map<String, Share> media = new LinkedHashMap<>();
        Map<String, Share> shortCodes = new LinkedHashMap<>();
    }

    private static final Gson GSON = new GsonBuilder().setPrettyPrinting().create();
    private static final Type DATA_TYPE = new TypeToken<Data>() {
    }.getType();

    private final Path file;
    private final Map<String, Share> mediaShares = new HashMap<>();
    private final Map<String, Share> shortShares = new HashMap<>();
    private volatile MinecraftServer server;
    private int pruneCounter;

    public PrivateImageService(Path gameDir) {
        this.file = Paths.serverRoot(gameDir).resolve("private-index.json");
        load();
    }

    public void bind(MinecraftServer server) {
        this.server = server;
    }

    public void shutdown() {
        save();
    }

    private synchronized void load() {
        if (!Files.exists(file)) return;
        try {
            Data data = GSON.fromJson(Files.readString(file, StandardCharsets.UTF_8), DATA_TYPE);
            if (data == null) return;
            if (data.media != null) mediaShares.putAll(data.media);
            if (data.shortCodes != null) shortShares.putAll(data.shortCodes);
        } catch (Exception e) {
            ImageRelay.LOGGER.warn("[ImageTransfer] 读取私发索引失败: {}", e.getMessage());
        }
    }

    private synchronized void save() {
        try {
            Path parent = file.getParent();
            if (parent != null) Files.createDirectories(parent);
            Data data = new Data();
            data.media = new LinkedHashMap<>(mediaShares);
            data.shortCodes = new LinkedHashMap<>(shortShares);
            Path tmp = file.resolveSibling(file.getFileName() + ".tmp");
            Files.writeString(tmp, GSON.toJson(data, DATA_TYPE), StandardCharsets.UTF_8);
            try {
                Files.move(tmp, file, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
            } catch (IOException atomicFailed) {
                Files.move(tmp, file, StandardCopyOption.REPLACE_EXISTING);
            }
        } catch (IOException e) {
            ImageRelay.LOGGER.warn("[ImageTransfer] 写入私发索引失败: {}", e.getMessage());
        }
    }

    public synchronized boolean canView(UUID player, String mediaId) {
        if (player == null || mediaId == null) return true;
        Share share = mediaShares.get(mediaId);
        if (share == null) return true;
        return allowed(share, player);
    }

    public synchronized boolean canLookup(UUID player, String shortCode) {
        if (player == null || shortCode == null) return true;
        Share share = shortShares.get(shortCode);
        if (share == null) return true;
        return allowed(share, player);
    }

    private static boolean allowed(Share share, UUID player) {
        String p = player.toString();
        if (p.equals(share.owner)) return true;
        return share.recipients != null && share.recipients.contains(p);
    }

    public synchronized void prune(long cutoff) {
        boolean changed = false;
        for (var it = mediaShares.entrySet().iterator(); it.hasNext(); ) {
            Share s = it.next().getValue();
            if (s.createdAt > 0 && s.createdAt < cutoff) {
                it.remove();
                changed = true;
            }
        }
        for (var it = shortShares.entrySet().iterator(); it.hasNext(); ) {
            Share s = it.next().getValue();
            if (s.createdAt > 0 && s.createdAt < cutoff) {
                it.remove();
                changed = true;
            }
        }
        if (changed) save();
    }

    /** 服务端定时清理：host-index 保留 R 天，private ACL 多留 1 天，避免外链索引还在而 ACL 先消失。 */
    public synchronized void tick(long now, int indexRetentionDays) {
        if (indexRetentionDays <= 0) return;
        if (++pruneCounter % 1200 != 0) return;
        long cutoff = now - (indexRetentionDays + 1L) * 24L * 3600L * 1000L;
        prune(cutoff);
    }

    public synchronized void send(ServerPlayer sender, MediaPayloads.PrivateImageSend msg) {
        MinecraftServer srv = server;
        if (sender == null || msg == null || srv == null) return;
        String targetName = msg.targetName() == null ? "" : msg.targetName().trim();
        String mediaId = msg.mediaId() == null ? "" : msg.mediaId();
        String shortCode = msg.shortCode() == null ? "" : msg.shortCode();
        String messageText = msg.messageText() == null ? "" : msg.messageText();
        ServerPlayer target = findPlayer(srv, targetName);
        if (target == null) {
            fail(sender, targetName, "玩家不在线");
            return;
        }
        if (target.getUUID().equals(sender.getUUID())) {
            fail(sender, targetName, "不能发给自己");
            return;
        }
        if (!MediaIds.isSafeId(mediaId)) {
            fail(sender, targetName, "图片来源无效");
            return;
        }
        try {
            if (!ServerPlayNetworking.canSend(target, MediaPayloads.PrivateImageNotice.TYPE)) {
                fail(sender, targetName, "对方客户端不支持私发图片");
                return;
            }
        } catch (Throwable t) {
            fail(sender, targetName, "对方客户端不支持私发图片");
            return;
        }
        long now = System.currentTimeMillis();
        if (!shortCode.isEmpty()) {
            HostIndex.Entry entry = ImageRelay.HOST == null ? null : ImageRelay.HOST.hostEntry(shortCode);
            UUID owner = ImageRelay.MEDIA == null ? null : ImageRelay.MEDIA.ownerOf(mediaId);
            if (entry == null || !mediaId.equals(entry.mediaId) || !sender.getUUID().equals(owner)) {
                fail(sender, targetName, "图片来源无效");
                return;
            }
        } else {
            UUID owner = ImageRelay.MEDIA == null ? null : ImageRelay.MEDIA.ownerOf(mediaId);
            if (!sender.getUUID().equals(owner)) {
                fail(sender, targetName, "图片来源无效");
                return;
            }
        }
        Share share = mediaShares.get(mediaId);
        if (share == null) {
            share = new Share(sender.getUUID(), target.getUUID(), now);
            mediaShares.put(mediaId, share);
        } else if (share.recipients == null) {
            share.recipients = new ArrayList<>();
            share.recipients.add(target.getUUID().toString());
        } else if (!share.recipients.contains(target.getUUID().toString())) {
            share.recipients.add(target.getUUID().toString());
        }
        if (!shortCode.isEmpty()) shortShares.put(shortCode, share);
        save();
        try {
            ServerPlayNetworking.send(target, new MediaPayloads.PrivateImageNotice(
                    sender.getName().getString(), messageText));
        } catch (Throwable t) {
            fail(sender, targetName, "发送失败");
            return;
        }
        try {
            ServerPlayNetworking.send(sender, new MediaPayloads.PrivateImageResult(true, targetName, ""));
        } catch (Throwable ignored) {
        }
    }

    private void fail(ServerPlayer sender, String targetName, String reason) {
        try {
            ServerPlayNetworking.send(sender, new MediaPayloads.PrivateImageResult(false, targetName,
                    reason == null ? "" : reason));
        } catch (Throwable ignored) {
        }
    }

    private static ServerPlayer findPlayer(MinecraftServer srv, String name) {
        if (name == null || name.isEmpty()) return null;
        ServerPlayer p = srv.getPlayerList().getPlayerByName(name);
        if (p != null) return p;
        for (ServerPlayer candidate : srv.getPlayerList().getPlayers()) {
            if (candidate.getGameProfile().getName().equalsIgnoreCase(name)) return candidate;
        }
        return null;
    }
}
