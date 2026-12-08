package com.imagerelay;

import com.google.gson.Gson;
import net.fabricmc.fabric.api.networking.v1.ServerPlayNetworking;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerPlayer;

import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.channels.FileChannel;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.util.ArrayList;
import java.util.Base64;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/**
 * 出站限速：令牌桶 + 按 tick 分摊，每会话一块一块发。
 */
public final class TransferManager {

    private static final Gson GSON = new Gson();

    /** 发给客户端的块结构，字段名必须与 ChatImage 的 ChatImageIndex 一致。 */
    private static final class OutBlock {
        @SuppressWarnings("unused")
        final int index;
        @SuppressWarnings("unused")
        final int total;
        @SuppressWarnings("unused")
        final String url;
        @SuppressWarnings("unused")
        final String bytes;

        OutBlock(int index, int total, String url, String bytes) {
            this.index = index;
            this.total = total;
            this.url = url;
            this.bytes = bytes;
        }
    }

    private static final class Session {
        final UUID player;
        final String url;
        final Path file;
        final long size;
        final int total;
        final int step;
        final double rate;
        int next;
        double tokens;
        boolean slowStartDone;
        boolean dead;
        FileChannel channel;

        Session(UUID player, String url, Path file, long size, int step, int total, double rate) {
            this.player = player;
            this.url = url;
            this.file = file;
            this.size = size;
            this.step = step;
            this.total = total;
            this.rate = rate;
            this.tokens = rate;
        }
    }

    private RelayConfig cfg;
    private final List<Session> sessions = new ArrayList<>();
    private final Map<UUID, double[]> playerTokens = new HashMap<>();
    private double globalTokens;
    private int cursor;

    public TransferManager(RelayConfig cfg) {
        this.cfg = cfg;
    }

    public void setConfig(RelayConfig cfg) {
        this.cfg = cfg;
    }

    public int pending() {
        return sessions.size();
    }

    public void clear() {
        for (Session s : sessions) close(s);
        sessions.clear();
    }

    public void enqueue(ServerPlayer player, String url, Path file, long size) {
        if (size <= 0) return;
        for (Session s : sessions) {
            if (s.player.equals(player.getUUID()) && s.url.equals(url)) return; // 已在队列
        }
        int step = cfg.chunkBytes;
        int total = (int) ((size + step - 1) / step);
        double rate = cfg.bytesPerTick(cfg.serverToClientKbps);
        sessions.add(new Session(player.getUUID(), url, file, size, step, total, rate));
    }

    public void tick(MinecraftServer server) {
        if (sessions.isEmpty()) return;
        double globalRate = cfg.bytesPerTick(cfg.globalKbps);
        if (globalRate > 0) {
            globalTokens = Math.min(globalRate * 4, globalTokens + globalRate);
        } else {
            globalTokens = Double.MAX_VALUE;
        }

        int n = sessions.size();
        double playerRate = cfg.bytesPerTick(cfg.perPlayerTotalKbps);
        for (double[] b : playerTokens.values()) {
            b[1] = playerRate;
            b[0] = playerRate > 0 ? Math.min(playerRate * 4, b[0] + playerRate) : Double.MAX_VALUE;
        }
        for (int i = 0; i < n; i++) {
            int idx = (cursor + i) % n;
            if (idx >= sessions.size()) break;
            Session s = sessions.get(idx);
            ServerPlayer player = server.getPlayerList().getPlayer(s.player);
            if (player == null) {
                s.dead = true;
                close(s);
                continue;
            }
            sendAvailable(player, s);
        }
        cursor = (cursor + 1) % Math.max(1, sessions.size());
        sessions.removeIf(s -> s.dead || s.next >= s.total);
    }

    private void sendAvailable(ServerPlayer player, Session s) {
        if (s.rate > 0) {
            s.tokens = Math.min(s.rate * 4, s.tokens + s.rate);
        } else {
            s.tokens = Double.MAX_VALUE;
        }
        double[] bucket = playerTokens.computeIfAbsent(s.player,
                k -> new double[]{cfg.bytesPerTick(cfg.perPlayerTotalKbps), cfg.bytesPerTick(cfg.perPlayerTotalKbps)});

        while (s.next < s.total) {
            long pos = (long) s.next * s.step;
            int len = (int) Math.min(s.step, s.size - pos);
            if (len <= 0) break;
            long cost = (long) len / 3 * 4 + 96L + s.url.length();

            boolean free = !s.slowStartDone && cfg.slowStart;
            if (!free) {
                if (s.tokens < cost || bucket[0] < cost || globalTokens < cost) break;
                s.tokens -= cost;
                bucket[0] -= cost;
                globalTokens -= cost;
            } else {
                s.slowStartDone = true;
            }

            byte[] data = read(s, pos, len);
            if (data == null) {
                s.dead = true;
                close(s);
                break;
            }
            String b64 = Base64.getEncoder().encodeToString(data);
            String json = GSON.toJson(new OutBlock(s.next + 1, s.total, s.url, b64));
            ServerPlayNetworking.send(player, new Payloads.DownloadChunk(json));
            s.next++;
            if (free) break; // 慢启动只免一块
        }
        if (s.next >= s.total) close(s);
    }

    private byte[] read(Session s, long pos, int len) {
        try {
            if (s.channel == null) {
                s.channel = FileChannel.open(s.file, StandardOpenOption.READ);
            }
            ByteBuffer buf = ByteBuffer.allocate(len);
            long p = pos;
            while (buf.hasRemaining()) {
                int n = s.channel.read(buf, p);
                if (n < 0) break;
                p += n;
            }
            return buf.array();
        } catch (IOException e) {
            ImageRelay.LOGGER.warn("[ImageRelay] 读取图片失败 {}: {}", s.file, e.getMessage());
            return null;
        }
    }

    private static void close(Session s) {
        if (s.channel != null) {
            try {
                s.channel.close();
            } catch (IOException ignored) {
            }
            s.channel = null;
        }
    }

    public void onPlayerQuit(UUID uuid) {
        for (Session s : sessions) {
            if (s.player.equals(uuid)) {
                close(s);
                s.dead = true;
            }
        }
        sessions.removeIf(s -> s.dead);
        playerTokens.remove(uuid);
    }
}
