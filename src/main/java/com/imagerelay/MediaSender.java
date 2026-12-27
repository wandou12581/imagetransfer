package com.imagerelay;

import com.imagerelay.net.MediaIds;
import com.imagerelay.net.MediaPayloads;
import net.fabricmc.fabric.api.networking.v1.ServerPlayNetworking;
import net.minecraft.server.level.ServerPlayer;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayDeque;
import java.util.Arrays;
import java.util.Deque;
import java.util.HashMap;
import java.util.Map;
import java.util.UUID;

/**
 * 媒体下载的发送调度：每 tick 按预算发块，全局桶 + 每人桶 + 轮询。
 * 预算按 20 tick/秒、1000 bit/Kbit 换算：每 tick 字节 = kbps * 1000 / 8 / 20。
 *
 * 同一文件被多人同时下载时共享一份 byte[]（引用计数），并对会话数设上限，
 * 避免 N 个观看者各持一份图片内容。
 */
public final class MediaSender {

    /** 测试开关：true 时模拟旧版行为（每个会话各持一份 byte[]），用于 A/B 对比。 */
    private static final boolean LEGACY_COPY = Boolean.getBoolean("image_relay.legacy_sender");

    /** 每人最多排队的下载会话数。 */
    private static final int MAX_SESSIONS_PER_PLAYER = 4;
    /** 全服最多排队的下载会话数。 */
    private static final int MAX_SESSIONS_TOTAL = 128;

    private static final class Shared {
        final byte[] bytes;
        int refs;

        Shared(byte[] bytes) {
            this.bytes = bytes;
        }
    }

    private static final class Session {
        final ServerPlayer player;
        final String mediaId;
        final String sharedKey;
        final Shared shared;
        int offset;

        Session(ServerPlayer player, String mediaId, String sharedKey, Shared shared) {
            this.player = player;
            this.mediaId = mediaId;
            this.sharedKey = sharedKey;
            this.shared = shared;
        }
    }

    private volatile RelayConfig cfg;
    private final Deque<Session> sessions = new ArrayDeque<>();
    private final Map<String, Shared> shared = new HashMap<>();

    public MediaSender(RelayConfig cfg) {
        this.cfg = cfg;
    }

    public void setConfig(RelayConfig cfg) {
        this.cfg = cfg;
    }

    /**
     * 开始向玩家发送某个媒体文件。同一文件（按路径区分预览/原图）在并发下载间共享字节。
     */
    public synchronized void send(ServerPlayer player, String mediaId, Path file) {
        try {
            if (cfg.mediaKbpsTotal <= 0 && cfg.mediaKbpsPerViewer <= 0) {
                byte[] bytes = Files.readAllBytes(file);
                if (bytes.length > 0) streamNow(player, mediaId, bytes);
                return;
            }
            if (sessions.size() >= MAX_SESSIONS_TOTAL) return;
            int mine = 0;
            for (Session s : sessions) {
                if (s.player.getUUID().equals(player.getUUID())) mine++;
            }
            if (mine >= MAX_SESSIONS_PER_PLAYER) return;

            if (LEGACY_COPY) {
                byte[] bytes = Files.readAllBytes(file);
                if (bytes.length == 0) return;
                Shared sh = new Shared(bytes);
                sh.refs = 1;
                sessions.addLast(new Session(player, mediaId, null, sh));
                return;
            }
            String key = file.toAbsolutePath().toString();
            Shared sh = shared.get(key);
            if (sh == null) {
                byte[] bytes = Files.readAllBytes(file);
                if (bytes.length == 0) return;
                sh = new Shared(bytes);
                shared.put(key, sh);
            }
            sh.refs++;
            sessions.addLast(new Session(player, mediaId, key, sh));
        } catch (IOException e) {
            ImageRelay.LOGGER.warn("[ImageRelay] 读取媒体失败 {}: {}", mediaId, e.getMessage());
        }
    }

    private static void streamNow(ServerPlayer player, String mediaId, byte[] bytes) {
        for (int offset = 0; offset < bytes.length; offset += MediaIds.CHUNK_BYTES) {
            int len = Math.min(MediaIds.CHUNK_BYTES, bytes.length - offset);
            byte[] chunk = Arrays.copyOfRange(bytes, offset, offset + len);
            if (ImageRelay.CRYPTO != null && ImageRelay.CRYPTO.enabled()) {
                chunk = ImageRelay.CRYPTO.encryptFor(player,
                        "D|" + mediaId + "|" + offset + "|" + bytes.length, chunk);
                if (chunk == null) {
                    ImageRelay.CRYPTO.sendKeyRequired(player, mediaId);
                    return;
                }
            }
            ServerPlayNetworking.send(player, new MediaPayloads.Data(
                    mediaId, offset, bytes.length, chunk));
        }
    }

    /** 每 tick 调用一次。 */
    public synchronized void tick() {
        if (sessions.isEmpty()) return;
        int budget = cfg.mediaKbpsTotal > 0
                ? (int) (cfg.mediaKbpsTotal * 1000L / 8 / 20)
                : Integer.MAX_VALUE;
        Map<UUID, Integer> perPlayer = new HashMap<>();
        int n = sessions.size();
        for (int i = 0; i < n && budget > 0; i++) {
            Session s = sessions.pollFirst();
            if (s == null) break;
            if (s.player.isRemoved() || s.player.hasDisconnected()) {
                release(s);
                continue;
            }
            if (ImageRelay.CRYPTO != null && ImageRelay.CRYPTO.isLocked(s.player)) {
                release(s);
                ImageRelay.CRYPTO.sendKeyRequired(s.player, s.mediaId);
                continue;
            }
            UUID uuid = s.player.getUUID();
            int allowance;
            if (cfg.mediaKbpsPerViewer > 0) {
                int cap = (int) (cfg.mediaKbpsPerViewer * 1000L / 8 / 20);
                allowance = cap - perPlayer.getOrDefault(uuid, 0);
            } else {
                allowance = Integer.MAX_VALUE;
            }
            if (allowance <= 0) {
                sessions.addLast(s);
                continue;
            }
            int remaining = s.shared.bytes.length - s.offset;
            int len = Math.min(Math.min(MediaIds.CHUNK_BYTES, remaining), Math.min(budget, allowance));
            if (len <= 0) {
                release(s);
                continue;
            }
            byte[] chunk = Arrays.copyOfRange(s.shared.bytes, s.offset, s.offset + len);
            if (ImageRelay.CRYPTO != null && ImageRelay.CRYPTO.enabled()) {
                chunk = ImageRelay.CRYPTO.encryptFor(s.player,
                        "D|" + s.mediaId + "|" + s.offset + "|" + s.shared.bytes.length, chunk);
                if (chunk == null) {
                    release(s);
                    ImageRelay.CRYPTO.sendKeyRequired(s.player, s.mediaId);
                    continue;
                }
            }
            ServerPlayNetworking.send(s.player, new MediaPayloads.Data(
                    s.mediaId, s.offset, s.shared.bytes.length, chunk));
            s.offset += len;
            budget -= len;
            perPlayer.merge(uuid, len, Integer::sum);
            if (s.offset < s.shared.bytes.length) {
                sessions.addLast(s);
            } else {
                release(s);
            }
        }
    }

    public synchronized void forget(UUID player) {
        sessions.removeIf(s -> {
            if (s.player.getUUID().equals(player)) {
                release(s);
                return true;
            }
            return false;
        });
    }

    public int activeCount() {
        return sessions.size();
    }

    private void release(Session s) {
        Shared sh = s.shared;
        if (sh == null) return;
        sh.refs--;
        if (sh.refs <= 0 && s.sharedKey != null) {
            shared.remove(s.sharedKey, sh);
        }
    }
}
