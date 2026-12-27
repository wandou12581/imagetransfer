package com.imagerelay;

import com.imagerelay.crypto.CryptoUtil;
import com.imagerelay.net.MediaPayloads;
import net.fabricmc.fabric.api.networking.v1.ServerPlayNetworking;
import net.minecraft.ChatFormatting;
import net.minecraft.network.chat.Component;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerPlayer;

import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

/** 图传应用层加密：只加密客户端↔服务端的图片字节；挑战-HMAC 解锁，按连接派生会话密钥。 */
public final class ImageCryptoService {

    public static final int PROTOCOL_VERSION = 1;
    public static final String CRYPTO_ERROR = "图传密钥已失效，请重新输入密钥";

    private static final class Session {
        String challenge;
        byte[] sessionKey;
        boolean unlocked;
    }

    private volatile RelayConfig cfg;
    private volatile MinecraftServer server;
    private final Map<UUID, Session> sessions = new ConcurrentHashMap<>();
    private volatile boolean lastEnabled;
    private volatile String lastKey;

    public ImageCryptoService(RelayConfig cfg) {
        this.cfg = cfg;
        this.lastEnabled = cfg.imageCryptoEnabled;
        this.lastKey = cfg.imageCryptoKey == null ? "" : cfg.imageCryptoKey;
    }

    public void bind(MinecraftServer server) {
        this.server = server;
    }

    public boolean enabled() {
        RelayConfig c = cfg;
        return c != null && c.imageCryptoEnabled;
    }

    public boolean keyValid() {
        RelayConfig c = cfg;
        return c != null && CryptoUtil.decodeKey(c.imageCryptoKey) != null;
    }

    public String keyText() {
        RelayConfig c = cfg;
        return c == null || c.imageCryptoKey == null ? "" : c.imageCryptoKey.trim();
    }

    /** 配置重载/密钥重置/ RDS 后调用；若启用状态或密钥变化则让所有在线会话失效并通知新客户端。 */
    public synchronized void reload(RelayConfig fresh) {
        this.cfg = fresh;
        boolean en = fresh.imageCryptoEnabled;
        String key = fresh.imageCryptoKey == null ? "" : fresh.imageCryptoKey;
        if (lastEnabled != en || !lastKey.equals(key)) {
            lastEnabled = en;
            lastKey = key;
            if (en) {
                ImageRelay.LOGGER.info("[ImageTransfer] 图传加密已启用：仅游戏服图片通道加密（AES-256-GCM；客户端↔服务端图片字节，图床外链、聊天/元数据、磁盘不加密）");
            }
            broadcastReset();
        }
    }

    public void onJoin(ServerPlayer player) {
        UUID uuid = player.getUUID();
        if (!enabled()) {
            sessions.remove(uuid);
            if (canHello(player)) {
                send(player, new MediaPayloads.CryptoHello(PROTOCOL_VERSION, false, ""));
            }
            return;
        }
        Session s = newSession();
        sessions.put(uuid, s);
        if (canHello(player)) {
            send(player, new MediaPayloads.CryptoHello(PROTOCOL_VERSION, true, s.challenge));
        } else {
            player.sendSystemMessage(ChatPrefix.of().append(Component.literal(
                    "服务器已启用图传加密，请联系管理员更新相关插件").withStyle(ChatFormatting.YELLOW)));
        }
    }

    public void onQuit(UUID uuid) {
        if (uuid != null) sessions.remove(uuid);
    }

    private static boolean canHello(ServerPlayer p) {
        try {
            return ServerPlayNetworking.canSend(p, MediaPayloads.CryptoHello.TYPE);
        } catch (Throwable t) {
            return false;
        }
    }

    private static Session newSession() {
        Session s = new Session();
        s.challenge = CryptoUtil.encodeB64(CryptoUtil.randomBytes(32));
        return s;
    }

    public void onProof(ServerPlayer player, MediaPayloads.CryptoProof msg) {
        if (player == null) return;
        Session s = sessions.computeIfAbsent(player.getUUID(), k -> newSession());
        if (!enabled()) {
            result(player, false, "disabled");
            return;
        }
        byte[] key = CryptoUtil.decodeKey(cfg.imageCryptoKey);
        if (key == null) {
            result(player, false, "server_error");
            return;
        }
        if (s.challenge == null) s.challenge = CryptoUtil.encodeB64(CryptoUtil.randomBytes(32));
        String got = msg == null || msg.proof() == null ? "" : msg.proof();
        if (CryptoUtil.verifyProof(key, player.getUUID(), s.challenge, got)) {
            s.sessionKey = CryptoUtil.sessionKey(key, player.getUUID(), s.challenge);
            s.unlocked = true;
            result(player, true, "");
        } else {
            s.sessionKey = null;
            s.unlocked = false;
            result(player, false, "wrong_key");
        }
    }

    private void result(ServerPlayer player, boolean ok, String error) {
        try {
            if (ServerPlayNetworking.canSend(player, MediaPayloads.CryptoResult.TYPE)) {
                send(player, new MediaPayloads.CryptoResult(ok, error == null ? "" : error));
            }
        } catch (Throwable ignored) {
        }
    }

    private static void send(ServerPlayer p, net.minecraft.network.protocol.common.custom.CustomPacketPayload payload) {
        try {
            ServerPlayNetworking.send(p, payload);
        } catch (Throwable ignored) {
        }
    }

    public boolean isUnlocked(UUID uuid) {
        if (!enabled()) return true;
        Session s = uuid == null ? null : sessions.get(uuid);
        return s != null && s.unlocked && s.sessionKey != null;
    }

    public boolean isLocked(ServerPlayer player) {
        return player != null && enabled() && !isUnlocked(player.getUUID());
    }

    /** 给新客户端发 KeyRequired；旧客户端返回 false，由调用方按旧 Missing 处理。 */
    public boolean sendKeyRequired(ServerPlayer player, String mediaId) {
        if (player == null) return false;
        try {
            if (!ServerPlayNetworking.canSend(player, MediaPayloads.KeyRequired.TYPE)) return false;
            send(player, new MediaPayloads.KeyRequired(mediaId == null ? "" : mediaId));
            return true;
        } catch (Throwable t) {
            return false;
        }
    }

    public byte[] encryptFor(ServerPlayer player, String aad, byte[] data) {
        if (!enabled()) return data;
        Session s = player == null ? null : sessions.get(player.getUUID());
        if (s == null || !s.unlocked || s.sessionKey == null) return null;
        return CryptoUtil.encrypt(s.sessionKey, aad, data);
    }

    public byte[] decryptFrom(ServerPlayer player, String aad, byte[] packed) {
        if (!enabled()) return packed;
        Session s = player == null ? null : sessions.get(player.getUUID());
        if (s == null || !s.unlocked || s.sessionKey == null) return null;
        return CryptoUtil.decrypt(s.sessionKey, aad, packed);
    }

    /** 密钥重置/关闭：在线新客户端会话失效并收到新 challenge；在途上传取消。 */
    private synchronized void broadcastReset() {
        MinecraftServer srv = server;
        if (srv == null) return;
        boolean en = enabled();
        for (ServerPlayer p : srv.getPlayerList().getPlayers()) {
            Session s = sessions.computeIfAbsent(p.getUUID(), k -> newSession());
            s.challenge = CryptoUtil.encodeB64(CryptoUtil.randomBytes(32));
            s.sessionKey = null;
            s.unlocked = false;
            try {
                if (ServerPlayNetworking.canSend(p, MediaPayloads.CryptoReset.TYPE)) {
                    send(p, new MediaPayloads.CryptoReset(en, en ? s.challenge : ""));
                }
            } catch (Throwable ignored) {
            }
        }
        if (ImageRelay.MEDIA != null) ImageRelay.MEDIA.cancelUploads(CRYPTO_ERROR);
    }

    /** 给单个新客户端发一个新的 challenge（测试/重连兜底用）。 */
    public void resendHello(ServerPlayer player) {
        Session s = sessions.computeIfAbsent(player.getUUID(), k -> newSession());
        if (canHello(player)) send(player, new MediaPayloads.CryptoHello(PROTOCOL_VERSION, enabled(), enabled() ? s.challenge : ""));
    }

    /** /img client RDS：让该玩家本次连接回到未解锁状态，并下发新的 challenge。 */
    public void lockPlayer(ServerPlayer player) {
        if (player == null) return;
        Session s = sessions.computeIfAbsent(player.getUUID(), k -> newSession());
        s.challenge = CryptoUtil.encodeB64(CryptoUtil.randomBytes(32));
        s.sessionKey = null;
        s.unlocked = false;
        if (canHello(player)) {
            send(player, new MediaPayloads.CryptoHello(PROTOCOL_VERSION, enabled(), enabled() ? s.challenge : ""));
        }
    }
}
