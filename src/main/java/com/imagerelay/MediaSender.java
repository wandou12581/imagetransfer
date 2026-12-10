package com.imagerelay;

import com.imagerelay.net.MediaIds;
import com.imagerelay.net.MediaPayloads;
import net.fabricmc.fabric.api.networking.v1.ServerPlayNetworking;
import net.minecraft.server.level.ServerPlayer;

import java.util.ArrayDeque;
import java.util.Arrays;
import java.util.Deque;
import java.util.HashMap;
import java.util.Map;
import java.util.UUID;

/**
 * 媒体下载的发送调度：每 tick 按预算发块，全局桶 + 每人桶 + 轮询。
 * 预算按 20 tick/秒、1000 bit/Kbit 换算：每 tick 字节 = kbps * 1000 / 8 / 20。
 */
public final class MediaSender {

    private static final class Session {
        final ServerPlayer player;
        final String mediaId;
        final byte[] bytes;
        int offset;

        Session(ServerPlayer player, String mediaId, byte[] bytes) {
            this.player = player;
            this.mediaId = mediaId;
            this.bytes = bytes;
        }
    }

    private volatile RelayConfig cfg;
    private final Deque<Session> sessions = new ArrayDeque<>();

    public MediaSender(RelayConfig cfg) {
        this.cfg = cfg;
    }

    public void setConfig(RelayConfig cfg) {
        this.cfg = cfg;
    }

    public void send(ServerPlayer player, String mediaId, byte[] bytes) {
        if (bytes == null || bytes.length == 0) return;
        if (cfg.mediaKbpsTotal <= 0 && cfg.mediaKbpsPerViewer <= 0) {
            streamNow(player, mediaId, bytes);
            return;
        }
        sessions.addLast(new Session(player, mediaId, bytes));
    }

    private static void streamNow(ServerPlayer player, String mediaId, byte[] bytes) {
        for (int offset = 0; offset < bytes.length; offset += MediaIds.CHUNK_BYTES) {
            int len = Math.min(MediaIds.CHUNK_BYTES, bytes.length - offset);
            ServerPlayNetworking.send(player, new MediaPayloads.Data(
                    mediaId, offset, bytes.length, Arrays.copyOfRange(bytes, offset, offset + len)));
        }
    }

    /** 每 tick 调用一次。 */
    public void tick() {
        if (sessions.isEmpty()) return;
        int budget = cfg.mediaKbpsTotal > 0
                ? (int) (cfg.mediaKbpsTotal * 1000L / 8 / 20)
                : Integer.MAX_VALUE;
        Map<UUID, Integer> perPlayer = new HashMap<>();
        int n = sessions.size();
        for (int i = 0; i < n && budget > 0; i++) {
            Session s = sessions.pollFirst();
            if (s == null) break;
            if (s.player.isRemoved() || s.player.hasDisconnected()) continue;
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
            int remaining = s.bytes.length - s.offset;
            int len = Math.min(Math.min(MediaIds.CHUNK_BYTES, remaining), Math.min(budget, allowance));
            if (len <= 0) continue;
            ServerPlayNetworking.send(s.player, new MediaPayloads.Data(
                    s.mediaId, s.offset, s.bytes.length,
                    Arrays.copyOfRange(s.bytes, s.offset, s.offset + len)));
            s.offset += len;
            budget -= len;
            perPlayer.merge(uuid, len, Integer::sum);
            if (s.offset < s.bytes.length) sessions.addLast(s);
        }
    }

    public void forget(UUID player) {
        sessions.removeIf(s -> s.player.getUUID().equals(player));
    }

    public int activeCount() {
        return sessions.size();
    }
}
