package com.imagecache;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import com.google.gson.reflect.TypeToken;
import com.imagerelay.crypto.CryptoUtil;
import com.imagerelay.net.MediaPayloads;
import net.fabricmc.fabric.api.client.networking.v1.ClientPlayNetworking;
import net.fabricmc.loader.api.FabricLoader;
import net.minecraft.ChatFormatting;
import net.minecraft.client.Minecraft;
import net.minecraft.network.chat.Component;
import net.minecraft.network.chat.MutableComponent;

import java.lang.reflect.Type;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.ArrayDeque;
import java.util.Deque;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.UUID;

/** 客户端图传加密状态：按需输入 /img key、默认记住、解锁后继续排队的下载/上传。 */
public final class ClientCrypto {

    private static final Gson GSON = new GsonBuilder().setPrettyPrinting().create();
    private static final Type MAP_TYPE = new TypeToken<LinkedHashMap<String, String>>() {
    }.getType();
    private static final long PROOF_TIMEOUT_MS = 8000L;

    private static Path keysFile;
    private static final Map<String, String> STORED = new LinkedHashMap<>();
    private static boolean serverEnabled;
    private static boolean unlocked;
    private static String challenge = "";
    private static byte[] sessionKey;
    private static boolean proofWaiting;
    private static long proofSentAt;
    private static boolean manualAttempt;
    private static boolean attemptIsDefault;
    private static boolean resetFallbackPending;
    private static byte[] attemptKey;
    private static boolean prompted;
    private static int queueMaxUpload = 8;
    private static int queueMaxDownload = 8;
    /** 排队续传的原图之间至少间隔 2 秒（服务端上传冷却 1.5 秒 + 余量）。 */
    private static final long UPLOAD_DRAIN_GAP_MS = 2000L;
    private static long nextUploadDrainAt;
    private static boolean uploadDrainScheduled;
    private static final Deque<Runnable> PENDING_UPLOADS = new ArrayDeque<>();

    private ClientCrypto() {
    }

    public static synchronized void init() {
        keysFile = FabricLoader.getInstance().getGameDir().resolve("imagetransfer/client/crypto-keys.json");
        STORED.clear();
        if (keysFile != null && Files.isRegularFile(keysFile)) {
            try {
                Map<String, String> m = GSON.fromJson(Files.readString(keysFile, StandardCharsets.UTF_8), MAP_TYPE);
                if (m != null) STORED.putAll(m);
            } catch (Exception e) {
                ImageCacheMod.LOGGER.warn("[ImageCache] 读取已记住图传密钥失败: {}", e.getMessage());
            }
        }
    }

    private static synchronized void saveKeys() {
        if (keysFile == null) return;
        try {
            Path parent = keysFile.getParent();
            if (parent != null) Files.createDirectories(parent);
            Path tmp = keysFile.resolveSibling(keysFile.getFileName() + ".tmp");
            Files.writeString(tmp, GSON.toJson(STORED, MAP_TYPE), StandardCharsets.UTF_8);
            try {
                Files.move(tmp, keysFile, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
            } catch (Exception atomicFailed) {
                Files.move(tmp, keysFile, StandardCopyOption.REPLACE_EXISTING);
            }
        } catch (Exception e) {
            ImageCacheMod.LOGGER.warn("[ImageCache] 保存图传密钥失败: {}", e.getMessage());
        }
    }

    public static String serverId() {
        try {
            var server = Minecraft.getInstance().getCurrentServer();
            if (server != null) {
                String ip = server.ip;
                if (ip != null && !ip.isEmpty()) return ip;
            }
        } catch (Throwable ignored) {
        }
        return Minecraft.getInstance().getSingleplayerServer() != null ? "singleplayer" : "unknown";
    }

    public static synchronized boolean isEnabled() {
        return serverEnabled;
    }

    public static synchronized boolean isUnlocked() {
        return serverEnabled && unlocked && sessionKey != null;
    }

    public static synchronized boolean isLocked() {
        return serverEnabled && !isUnlocked();
    }

    public static synchronized void beginSession() {
        serverEnabled = false;
        unlocked = false;
        challenge = "";
        sessionKey = null;
        proofWaiting = false;
        manualAttempt = false;
        attemptIsDefault = false;
        resetFallbackPending = false;
        attemptKey = null;
        prompted = false;
        queueMaxUpload = 8;
        queueMaxDownload = 8;
        nextUploadDrainAt = 0L;
        uploadDrainScheduled = false;
        PENDING_UPLOADS.clear();
    }

    public static synchronized void onDisconnect() {
        beginSession();
    }

    public static synchronized void onHello(MediaPayloads.CryptoHello hello) {
        if (hello == null) return;
        serverEnabled = hello.enabled();
        challenge = hello.challenge() == null ? "" : hello.challenge();
        unlocked = false;
        sessionKey = null;
        proofWaiting = false;
        manualAttempt = false;
        attemptIsDefault = false;
        resetFallbackPending = false;
        attemptKey = null;
        prompted = false;
        if (serverEnabled) {
            String stored = STORED.get(serverId());
            if (stored != null && !stored.isEmpty()) {
                if (!sendProof(stored, false, false)) tryDefaultProof();
            } else {
                tryDefaultProof();
            }
        } else {
            nextUploadDrainAt = 0L;
            MediaTransfer.resumeAfterUnlock();
            drainUploads();
        }
    }

    public static synchronized void onReset(MediaPayloads.CryptoReset reset) {
        if (reset == null) return;
        boolean wasEnabled = serverEnabled;
        serverEnabled = reset.enabled();
        challenge = reset.challenge() == null ? "" : reset.challenge();
        unlocked = false;
        sessionKey = null;
        proofWaiting = false;
        manualAttempt = false;
        attemptIsDefault = false;
        resetFallbackPending = false;
        attemptKey = null;
        prompted = false;
        clearStoredKey(serverId());
        if (wasEnabled || serverEnabled) MediaTransfer.onCryptoReset();
        nextUploadDrainAt = 0L;
        if (serverEnabled) {
            resetFallbackPending = true;
            if (!tryDefaultProof()) {
                resetFallbackPending = false;
                showResetPrompt();
                prompted = true;
            }
        } else {
            MediaTransfer.resumeAfterUnlock();
            drainUploads();
        }
    }

    public static synchronized void onKeyRequired(String mediaId) {
        onKeyRequired(mediaId, true);
    }

    public static synchronized void onKeyRequired(String mediaId, boolean askPrompt) {
        serverEnabled = true;
        if (proofWaiting) return;
        unlocked = false;
        sessionKey = null;
        proofWaiting = false;
        manualAttempt = false;
        attemptIsDefault = false;
        resetFallbackPending = false;
        attemptKey = null;
        if (askPrompt) requestKey(false, true);
    }

    public static synchronized void onResult(MediaPayloads.CryptoResult result) {
        if (result == null || !proofWaiting) return;
        proofWaiting = false;
        boolean manual = manualAttempt;
        boolean fromDefault = attemptIsDefault;
        boolean resetFallback = resetFallbackPending;
        byte[] key = attemptKey;
        attemptKey = null;
        manualAttempt = false;
        attemptIsDefault = false;
        resetFallbackPending = false;
        if (result.ok()) {
            if (key == null || challenge == null || challenge.isEmpty()) {
                if (manual) msg("图传密钥不正确，请重试", ChatFormatting.RED);
                else if (resetFallback) {
                    showResetPrompt();
                    prompted = true;
                }
                return;
            }
            UUID uuid = playerUuid();
            if (uuid == null) {
                if (manual) msg("图传密钥不正确，请重试", ChatFormatting.RED);
                else if (resetFallback) {
                    showResetPrompt();
                    prompted = true;
                }
                return;
            }
            sessionKey = CryptoUtil.sessionKey(key, uuid, challenge);
            unlocked = true;
            String keyText = CryptoUtil.encodeB64(key);
            if (!fromDefault) {
                STORED.put(serverId(), keyText);
                saveKeys();
            }
            boolean hadPending = MediaTransfer.hasPendingWork() || !PENDING_UPLOADS.isEmpty();
            if (fromDefault) {
                ImageCacheMod.LOGGER.info("[ImageCache] 图传默认密钥验证成功{}",
                        hadPending ? "，继续排队传输" : "");
            } else if (hadPending) {
                msg("续传图片中...", ChatFormatting.GREEN);
            } else {
                msg("密钥已验证", ChatFormatting.GREEN);
            }
            MediaTransfer.resumeAfterUnlock();
            nextUploadDrainAt = 0L;
            drainUploads();
        } else {
            String err = result.error() == null ? "" : result.error();
            if (manual) {
                switch (err) {
                    case "disabled" -> msg("服务器未启用图传加密", ChatFormatting.YELLOW);
                    case "wrong_key" -> msg("图传密钥不正确，请重试", ChatFormatting.RED);
                    case "server_error" -> msg("服务器图传密钥配置错误，请联系管理员", ChatFormatting.RED);
                    default -> msg("密钥验证超时，请重试", ChatFormatting.RED);
                }
            } else {
                // 自动尝试旧记住密钥失败：静默清除旧密钥，等下一次图片/上传时再提示
                clearStoredKey(serverId());
                unlocked = false;
                sessionKey = null;
                attemptKey = null;
                if (fromDefault) {
                    ImageCacheMod.LOGGER.info("[ImageCache] 图传默认密钥验证失败（{}）{}", err,
                            resetFallback ? "，提示玩家重新输入密钥" : "，保持未解锁");
                    if (resetFallback) {
                        showResetPrompt();
                        prompted = true;
                    }
                } else {
                    // 记住的旧密钥失败：自动回落到内置默认密钥再试一次
                    ImageCacheMod.LOGGER.info("[ImageCache] 记住的图传密钥验证失败（{}），自动回落默认密钥", err);
                    if (!tryDefaultProof() && resetFallback) {
                        showResetPrompt();
                        prompted = true;
                    }
                }
            }
        }
    }

    public static synchronized void submitKey(String keyText) {
        String key = keyText == null ? "" : keyText.trim();
        if (key.isEmpty()) {
            msg("用法：/img key <密钥>", ChatFormatting.RED);
            return;
        }
        if (!serverEnabled) {
            msg("服务器未启用图传加密", ChatFormatting.YELLOW);
            return;
        }
        byte[] kb = CryptoUtil.decodeKey(key);
        if (kb == null) {
            msg("密钥格式无效：需要 43 位 Base64URL 字符串", ChatFormatting.RED);
            return;
        }
        if (challenge == null || challenge.isEmpty()) {
            msg("密钥验证超时，请重试", ChatFormatting.RED);
            return;
        }
        resetFallbackPending = false;
        sendProof(key, true, false);
    }

    private static String defaultCryptoKey() {
        CacheConfig c = ImageCacheMod.CONFIG;
        String key = c == null || c.imageCryptoKey == null ? "" : c.imageCryptoKey.trim();
        return CryptoUtil.isValidKey(key) ? key : "";
    }

    private static boolean tryDefaultProof() {
        String key = defaultCryptoKey();
        return !key.isEmpty() && sendProof(key, false, true);
    }

    private static synchronized boolean sendProof(String keyText, boolean manual, boolean fromDefault) {
        UUID uuid = playerUuid();
        byte[] kb = CryptoUtil.decodeKey(keyText);
        if (uuid == null || kb == null || challenge == null || challenge.isEmpty()) {
            if (manual) msg("密钥验证超时，请重试", ChatFormatting.RED);
            return false;
        }
        try {
            ClientPlayNetworking.send(new MediaPayloads.CryptoProof(CryptoUtil.proof(kb, uuid, challenge)));
            attemptKey = kb;
            manualAttempt = manual;
            attemptIsDefault = fromDefault;
            proofWaiting = true;
            proofSentAt = System.currentTimeMillis();
            return true;
        } catch (Throwable t) {
            if (manual) msg("密钥验证超时，请重试", ChatFormatting.RED);
            return false;
        }
    }

    private static UUID playerUuid() {
        var player = Minecraft.getInstance().player;
        return player == null ? null : player.getUUID();
    }

    private static void clearStoredKey(String server) {
        if (server == null) return;
        if (STORED.remove(server) != null) saveKeys();
    }

    public static synchronized void clearAllRememberedKeys() {
        STORED.clear();
        saveKeys();
    }

    public static synchronized void requestKey(boolean upload, boolean force) {
        if (!serverEnabled || unlocked) return;
        if (proofWaiting && !force) return;
        prompted = true;
        var player = Minecraft.getInstance().player;
        if (player == null) return;
        String text = upload ? "发送图片需要先输入密钥 " : "该图片已加密，请输入密钥 ";
        MutableComponent line = ChatPrefix.of()
                .append(Component.literal(text).withStyle(ChatFormatting.YELLOW))
                .append(com.imagerelay.Ui.suggestCommandButton("[输入密钥]", ChatFormatting.GREEN,
                        "/img key ", "在聊天栏输入图传密钥"));
        player.displayClientMessage(line, false);
    }

    private static void showResetPrompt() {
        var player = Minecraft.getInstance().player;
        if (player == null) return;
        MutableComponent line = ChatPrefix.of()
                .append(Component.literal("服务器图传密钥已重置，请重新输入密钥 ").withStyle(ChatFormatting.YELLOW))
                .append(com.imagerelay.Ui.suggestCommandButton("[输入密钥]", ChatFormatting.GREEN,
                        "/img key ", "在聊天栏输入图传密钥"));
        player.displayClientMessage(line, false);
    }

    public static synchronized void tick() {
        long now = System.currentTimeMillis();
        if (proofWaiting) {
            if (now - proofSentAt > PROOF_TIMEOUT_MS) {
                proofWaiting = false;
                boolean manual = manualAttempt;
                boolean resetFallback = resetFallbackPending;
                manualAttempt = false;
                attemptIsDefault = false;
                resetFallbackPending = false;
                attemptKey = null;
                if (manual) msg("密钥验证超时，请重试", ChatFormatting.RED);
                else if (resetFallback) {
                    ImageCacheMod.LOGGER.info("[ImageCache] 图传默认密钥验证超时，提示玩家重新输入密钥");
                    showResetPrompt();
                    prompted = true;
                }
            }
        }
        if ((!serverEnabled || isUnlocked()) && !PENDING_UPLOADS.isEmpty()
                && !uploadDrainScheduled && now >= nextUploadDrainAt) {
            drainUploads();
        }
    }

    public static synchronized byte[] encrypt(String aad, byte[] plain) {
        if (!serverEnabled) return plain;
        if (!unlocked || sessionKey == null) return null;
        return CryptoUtil.encrypt(sessionKey, aad, plain);
    }

    public static synchronized byte[] decrypt(String aad, byte[] packed) {
        if (!serverEnabled) return packed;
        if (!unlocked || sessionKey == null) return null;
        return CryptoUtil.decrypt(sessionKey, aad, packed);
    }

    public static synchronized void queueUpload(Runnable task) {
        if (task == null) return;
        while (PENDING_UPLOADS.size() >= Math.max(1, queueMaxUpload)) PENDING_UPLOADS.pollFirst();
        PENDING_UPLOADS.addLast(task);
    }

    public static synchronized int queueMaxUpload() {
        return queueMaxUpload;
    }

    public static synchronized int queueMaxDownload() {
        return queueMaxDownload;
    }

    /** 服务端下发的排队上限：立即生效并静默裁掉超出的最旧排队任务。 */
    public static synchronized void onQueueLimits(MediaPayloads.QueueLimits limits) {
        if (limits == null) return;
        queueMaxUpload = Math.max(1, Math.min(64, limits.maxUpload()));
        queueMaxDownload = Math.max(1, Math.min(64, limits.maxDownload()));
        while (PENDING_UPLOADS.size() > queueMaxUpload) PENDING_UPLOADS.pollFirst();
        MediaTransfer.trimDownloadQueue(queueMaxDownload);
    }

    public static synchronized boolean hasQueuedUploads() {
        return !PENDING_UPLOADS.isEmpty();
    }

    /** 续传调度窗口内（还有排队任务、已调度、或距上一张启动不足 2 秒），新上传也进同一队列避免撞冷却。 */
    public static synchronized boolean isUploadDrainWindow() {
        return !PENDING_UPLOADS.isEmpty() || uploadDrainScheduled
                || System.currentTimeMillis() < nextUploadDrainAt;
    }

    public static synchronized void drainUploads() {
        if (serverEnabled && !isUnlocked()) return;
        if (uploadDrainScheduled) return;
        long now = System.currentTimeMillis();
        if (now < nextUploadDrainAt) return;
        if (PENDING_UPLOADS.isEmpty()) return;
        uploadDrainScheduled = true;
        var mc = Minecraft.getInstance();
        mc.execute(() -> {
            Runnable task;
            synchronized (ClientCrypto.class) {
                uploadDrainScheduled = false;
                if (serverEnabled && !isUnlocked()) return;
                if (PENDING_UPLOADS.isEmpty()) return;
                long now2 = System.currentTimeMillis();
                if (now2 < nextUploadDrainAt) return;
                task = PENDING_UPLOADS.pollFirst();
                nextUploadDrainAt = now2 + UPLOAD_DRAIN_GAP_MS;
            }
            try {
                task.run();
            } catch (Throwable t) {
                ImageCacheMod.LOGGER.warn("[ImageCache] 续传上传失败: {}", t.toString());
            }
            // 队列里还有下一张时，由客户端 tick 在间隔到点后继续调度。
        });
    }

    public static synchronized void onClientRds() {
        clearAllRememberedKeys();
        unlocked = false;
        sessionKey = null;
        proofWaiting = false;
        manualAttempt = false;
        attemptIsDefault = false;
        resetFallbackPending = false;
        attemptKey = null;
        prompted = false;
        MediaTransfer.onCryptoReset();
    }

    private static void msg(String text, ChatFormatting color) {
        var player = Minecraft.getInstance().player;
        if (player == null) return;
        player.displayClientMessage(ChatPrefix.of()
                .append(Component.literal(text).withStyle(color)), false);
    }
}
