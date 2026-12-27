package com.imagerelay;

import com.imagerelay.net.MediaPayloads;
import com.imagerelay.host.ImageHostService;
import com.imagerelay.crypto.CryptoUtil;
import net.fabricmc.api.ModInitializer;
import net.fabricmc.fabric.api.command.v2.CommandRegistrationCallback;
import net.fabricmc.fabric.api.event.lifecycle.v1.ServerLifecycleEvents;
import net.fabricmc.fabric.api.event.lifecycle.v1.ServerTickEvents;
import net.fabricmc.fabric.api.networking.v1.PayloadTypeRegistry;
import net.fabricmc.fabric.api.networking.v1.ServerPlayConnectionEvents;
import net.fabricmc.fabric.api.networking.v1.ServerPlayNetworking;
import net.fabricmc.loader.api.FabricLoader;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerPlayer;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.nio.file.Path;

/**
 * 图片传输（Image Transfer）：一个 jar 同时包含服务端与客户端。
 *
 * <ul>
 *   <li>服务端：内容寻址的媒体托管（{@code image_transfer:media_*}）+ 旧的 ChatImage 兼容中转；</li>
 *   <li>客户端：借 ChatImage 渲染、磁盘缓存、发送前改写（见 {@code com.imagecache}）。</li>
 * </ul>
 */
public class ImageRelay implements ModInitializer {

    public static final Logger LOGGER = LoggerFactory.getLogger("image-transfer");
    public static final String MOD_ID = "image_transfer";

    public static RelayConfig CONFIG;
    /** 旧的 ChatImage 兼容中转；装了 chatimage 服务端或主动关闭时为 null。 */
    public static RelayStore STORE;
    public static MediaStore MEDIA;
    public static SkinStore SKINS;
    public static ImageHostService HOST;
    public static PrivateImageService PRIVATE;
    public static ImageCryptoService CRYPTO;
    static TransferManager TRANSFERS;
    private static net.minecraft.server.MinecraftServer SERVER;

    private static Path configPath;

    @Override
    public void onInitialize() {
        Path gameDir = FabricLoader.getInstance().getGameDir();
        Path configDir = FabricLoader.getInstance().getConfigDir().resolve("imagetransfer");
        try {
            java.nio.file.Files.createDirectories(configDir);
        } catch (java.io.IOException e) {
            LOGGER.warn("[ImageTransfer] 配置目录创建失败: {}", e.getMessage());
        }
        configPath = configDir.resolve("server.conf");
        Path legacyConfig = FabricLoader.getInstance().getConfigDir().resolve("imagerelay.conf");
        migrateConfig(legacyConfig, configPath);
        CONFIG = RelayConfig.load(configPath);
        rememberConfigMtime();

        // 旧目录迁移（服务端/客户端分目录）
        Paths.migrateLayout(gameDir);

        HOST = new ImageHostService(CONFIG, gameDir);
        PRIVATE = new PrivateImageService(gameDir);
        CRYPTO = new ImageCryptoService(CONFIG);
        if (CONFIG.imageCryptoEnabled) {
            LOGGER.info("[ImageTransfer] 图传加密已启用：仅游戏服图片通道加密（AES-256-GCM；客户端↔服务端图片字节，图床外链、聊天/元数据、磁盘不加密）");
        }

        // ---- 媒体托管（自家协议，和 chatimage:* 不冲突，始终启用）----
        MEDIA = new MediaStore(CONFIG, gameDir);
        SKINS = new SkinStore(CONFIG, gameDir);
        MediaPayloads.registerCodecs();
        ServerPlayNetworking.registerGlobalReceiver(MediaPayloads.UploadStart.TYPE, (payload, context) -> {
            ServerPlayer player = context.player();
            run(player.getServer(), () -> MEDIA.onStart(player, payload));
        });
        ServerPlayNetworking.registerGlobalReceiver(MediaPayloads.UploadChunk.TYPE, (payload, context) -> {
            ServerPlayer player = context.player();
            run(player.getServer(), () -> MEDIA.onChunk(player, payload));
        });
        ServerPlayNetworking.registerGlobalReceiver(MediaPayloads.UploadFinish.TYPE, (payload, context) -> {
            ServerPlayer player = context.player();
            run(player.getServer(), () -> MEDIA.onFinish(player, payload));
        });
        ServerPlayNetworking.registerGlobalReceiver(MediaPayloads.Fetch.TYPE, (payload, context) -> {
            ServerPlayer player = context.player();
            run(player.getServer(), () -> MEDIA.onFetch(player, payload));
        });
        ServerPlayNetworking.registerGlobalReceiver(MediaPayloads.PreviewRequest.TYPE, (payload, context) -> {
            ServerPlayer player = context.player();
            run(player.getServer(), () -> MEDIA.onPreview(player, payload));
        });
        ServerPlayNetworking.registerGlobalReceiver(MediaPayloads.SkinUpload.TYPE, (payload, context) -> {
            ServerPlayer player = context.player();
            run(player.getServer(), () -> onSkinUpload(player, payload));
        });
        ServerPlayNetworking.registerGlobalReceiver(MediaPayloads.HostNoPreview.TYPE, (payload, context) -> {
            ServerPlayer player = context.player();
            run(player.getServer(), () -> HOST.noPreview(player, payload));
        });
        ServerPlayNetworking.registerGlobalReceiver(MediaPayloads.HostLookup.TYPE, (payload, context) -> {
            ServerPlayer player = context.player();
            run(player.getServer(), () -> HOST.lookup(player, payload));
        });
        ServerPlayNetworking.registerGlobalReceiver(MediaPayloads.UploadOptions.TYPE, (payload, context) -> {
            ServerPlayer player = context.player();
            run(player.getServer(), () -> MEDIA.onUploadOptions(payload));
        });
        ServerPlayNetworking.registerGlobalReceiver(MediaPayloads.PrivateImageSend.TYPE, (payload, context) -> {
            ServerPlayer player = context.player();
            run(player.getServer(), () -> PRIVATE.send(player, payload));
        });
        ServerPlayNetworking.registerGlobalReceiver(MediaPayloads.CryptoProof.TYPE, (payload, context) -> {
            ServerPlayer player = context.player();
            run(player.getServer(), () -> CRYPTO.onProof(player, payload));
        });

        // ---- 旧的 ChatImage 兼容中转：只在没有 chatimage 服务端且开启时注册 ----
        boolean legacy = CONFIG.enabled;
        if (FabricLoader.getInstance().isModLoaded("chatimage")) {
            LOGGER.warn("[ImageTransfer] 检测到 chatimage 服务端，旧版兼容中转停用（媒体托管不受影响）。");
            legacy = false;
        }
        if (legacy) {
            STORE = new RelayStore(CONFIG, gameDir);
            TRANSFERS = new TransferManager(CONFIG);
            PayloadTypeRegistry.playC2S().register(Payloads.FileChunk.TYPE, Payloads.FileChunk.CODEC);
            PayloadTypeRegistry.playC2S().register(Payloads.FileChunkLegacy.TYPE, Payloads.FileChunkLegacy.CODEC);
            PayloadTypeRegistry.playC2S().register(Payloads.FileInfo.TYPE, Payloads.FileInfo.CODEC);
            PayloadTypeRegistry.playS2C().register(Payloads.FileInfo.TYPE, Payloads.FileInfo.CODEC);
            PayloadTypeRegistry.playS2C().register(Payloads.DownloadChunk.TYPE, Payloads.DownloadChunk.CODEC);
            ServerPlayNetworking.registerGlobalReceiver(Payloads.FileChunk.TYPE, (payload, context) -> {
                ServerPlayer player = context.player();
                run(player.getServer(), () -> STORE.ingest(player, payload.json()));
            });
            ServerPlayNetworking.registerGlobalReceiver(Payloads.FileChunkLegacy.TYPE, (payload, context) -> {
                ServerPlayer player = context.player();
                run(player.getServer(), () -> STORE.ingest(player, payload.json()));
            });
            ServerPlayNetworking.registerGlobalReceiver(Payloads.FileInfo.TYPE, (payload, context) -> {
                ServerPlayer player = context.player();
                run(player.getServer(), () -> STORE.request(player, payload.message()));
            });
        }

        ServerLifecycleEvents.SERVER_STARTED.register(server -> {
            SERVER = server;
            HOST.bind(server);
            PRIVATE.bind(server);
            CRYPTO.bind(server);
            MEDIA.bind(server);
            if (STORE != null) STORE.bind(server, TRANSFERS);
        });
        ServerTickEvents.END_SERVER_TICK.register(server -> {
            HOST.tick();
            MEDIA.tick();
            if (PRIVATE != null) PRIVATE.tick(System.currentTimeMillis(), CONFIG.indexRetentionDays);
            if (STORE != null) {
                STORE.tick();
                TRANSFERS.tick(server);
            }
            if (++tickCounter % 20 == 0) {
                autoReloadCheck();
                if (SKINS != null) SKINS.gcIfDue();
            }
        });
        ServerPlayConnectionEvents.DISCONNECT.register((handler, server) -> {
            HOST.onPlayerQuit(handler.player.getUUID());
            CRYPTO.onQuit(handler.player.getUUID());
            MEDIA.forgetPlayer(handler.player.getUUID());
            if (STORE != null) STORE.onPlayerQuit(handler.player.getUUID());
        });
        ServerPlayConnectionEvents.JOIN.register((handler, sender, server) -> {
            HOST.sendHello(handler.player);
            CRYPTO.onJoin(handler.player);
            sendQueueLimits(handler.player);
        });
        ServerLifecycleEvents.SERVER_STOPPING.register(server -> {
            HOST.shutdown();
            PRIVATE.shutdown();
            if (STORE != null) STORE.shutdown();
            SERVER = null;
        });

        CommandRegistrationCallback.EVENT.register((dispatcher, registryAccess, environment) ->
                RelayCommand.register(dispatcher));

        LOGGER.info("[ImageTransfer] 已启用：媒体托管 {}，旧版中转={}，单图上限 {} MB",
                Paths.media(gameDir),
                STORE != null, CONFIG.maxImageMB);
    }

    /** 旧配置迁移：新文件不存在而旧文件存在 → 复制内容到新路径并删掉旧文件（键名未变，值保留）。 */
    private static void migrateConfig(Path oldFile, Path newFile) {
        try {
            if (java.nio.file.Files.exists(newFile) || !java.nio.file.Files.exists(oldFile)) return;
            java.nio.file.Files.copy(oldFile, newFile);
            java.nio.file.Files.deleteIfExists(oldFile);
            LOGGER.info("[ImageTransfer] 已迁移配置文件 {} -> {}", oldFile, newFile);
        } catch (java.io.IOException e) {
            LOGGER.warn("[ImageTransfer] 配置迁移失败: {}", e.getMessage());
        }
    }

    /** 把包回调切到服务端主线程（网络线程里不能写盘/碰世界状态）。 */
    private static void run(MinecraftServer server, Runnable task) {
        if (server == null) return;
        if (server.isSameThread()) {
            task.run();
        } else {
            server.execute(task);
        }
    }

    /** 热重载；返回给命令用的结果说明。 */
    public static String reloadConfig() {
        RelayConfig fresh = RelayConfig.load(configPath);
        String oldPath = CONFIG.storagePath;
        int oldTotal = CONFIG.mediaKbpsTotal;
        int oldPer = CONFIG.mediaKbpsPerViewer;
        CONFIG = fresh;
        if (STORE != null) STORE.setConfig(fresh);
        if (TRANSFERS != null) TRANSFERS.setConfig(fresh);
        if (MEDIA != null) MEDIA.setConfig(fresh);
        if (SKINS != null) SKINS.setConfig(fresh);
        if (HOST != null) {
            HOST.setConfig(fresh);
            HOST.broadcastHello();
        }
        if (CRYPTO != null) CRYPTO.reload(fresh);
        broadcastQueueLimits();
        rememberConfigMtime();
        String extra = fresh.storagePath.equals(oldPath) ? "" : "（storagePath 已改动，需重启生效）";
        return String.format("配置已重载：mediaKbpsTotal %d→%d，perViewer %d→%d，maxImageMB=%d%s",
                oldTotal, fresh.mediaKbpsTotal, oldPer, fresh.mediaKbpsPerViewer,
                fresh.maxImageMB, extra);
    }

    private static long lastConfigMtime;
    private static int tickCounter;

    private static void rememberConfigMtime() {
        try {
            lastConfigMtime = java.nio.file.Files.getLastModifiedTime(configPath).toMillis();
        } catch (java.io.IOException ignored) {
            lastConfigMtime = 0L;
        }
    }

    /** 自动重载（服务端）：autoReloadSeconds>0 时按文件 mtime 检查。 */
    private static void autoReloadCheck() {
        if (CONFIG == null || CONFIG.autoReloadSeconds <= 0) return;
        try {
            long now = java.nio.file.Files.getLastModifiedTime(configPath).toMillis();
            if (now != lastConfigMtime) {
                LOGGER.info("[ImageTransfer] 检测到配置变更，自动重载");
                reloadConfig();
            }
        } catch (java.io.IOException ignored) {
        }
    }

    public static boolean pinByUrl(String url) {
        return STORE != null && STORE.pinByUrl(url);
    }

    /** /img server key reset：生成新的 32 字节密钥并写回 server.conf；不改变启用状态。 */
    public static String resetCryptoKey() {
        CONFIG.imageCryptoKey = CryptoUtil.generateKey();
        CONFIG.write(configPath);
        reloadConfig();
        LOGGER.info("[ImageTransfer] 服务器图传密钥已重置，旧密钥已失效");
        return "服务器图传密钥已重置，旧密钥已失效";
    }

    /** /img server RDS：整个 server.conf 恢复默认（1.5.7 起图传加密开启并使用内置默认密钥）。 */
    public static String resetServerDefaults() {
        RelayConfig fresh = new RelayConfig();
        fresh.imageCryptoDefaultOnMigrated = true;
        fresh.write(configPath);
        reloadConfig();
        LOGGER.info("[ImageTransfer] 服务端配置已恢复默认（图传加密开启，使用内置默认密钥）");
        return "服务端配置已恢复默认（图传加密开启，使用内置默认密钥）";
    }

    /** 给新客户端下发服务端管理的排队上限；旧客户端忽略。 */
    public static void sendQueueLimits(ServerPlayer player) {
        if (player == null || CONFIG == null) return;
        try {
            if (ServerPlayNetworking.canSend(player, MediaPayloads.QueueLimits.TYPE)) {
                ServerPlayNetworking.send(player,
                        new MediaPayloads.QueueLimits(CONFIG.queueMaxUpload, CONFIG.queueMaxDownload));
            }
        } catch (Throwable ignored) {
        }
    }

    public static void broadcastQueueLimits() {
        net.minecraft.server.MinecraftServer srv = SERVER;
        if (srv == null) return;
        for (ServerPlayer p : srv.getPlayerList().getPlayers()) sendQueueLimits(p);
    }

    /** 配置项中文名（用于提示与 list）。 */
    public static final java.util.Map<String, String> SERVER_KEY_NAMES = java.util.Map.ofEntries(
            java.util.Map.entry("maxImageMB", "单图上限(MB)"),
            java.util.Map.entry("mediaKbpsTotal", "媒体总出口限速(Kbps)"),
            java.util.Map.entry("mediaKbpsPerViewer", "媒体单人限速(Kbps)"),
            java.util.Map.entry("ttlDays", "图片保存天数"),
            java.util.Map.entry("maxTotalGB", "磁盘容量上限(GB)"),
            java.util.Map.entry("maxChunksPerImage", "单图分块上限"),
            java.util.Map.entry("serverToClientKbps", "中转单人限速(Kbps)"),
            java.util.Map.entry("perPlayerTotalKbps", "玩家总限速(Kbps)"),
            java.util.Map.entry("globalKbps", "全服总限速(Kbps)"),
            java.util.Map.entry("chunkBytes", "分块字节数"),
            java.util.Map.entry("maxSendsPerMinute", "每分钟上传次数"),
            java.util.Map.entry("concurrentUploadsPerPlayer", "每人并发上传数"),
            java.util.Map.entry("skinMaxKB", "皮肤文件上限(KB)"),
            java.util.Map.entry("skinUploadCooldownSeconds", "皮肤上传冷却(秒)"),
            java.util.Map.entry("skinTokenMinutes", "皮肤切换有效期(分钟)"),
            java.util.Map.entry("skinTtlDays", "皮肤保留天数"),
            java.util.Map.entry("skinMaxTotalMB", "皮肤总容量上限(MB)"),
            java.util.Map.entry("imageHost.timeoutMs", "图床单次超时(毫秒)"),
            java.util.Map.entry("imageHost.maxAttempts", "图床重试次数"),
            java.util.Map.entry("imageHost.retryBackoffMs", "图床重试退避(毫秒)"),
            java.util.Map.entry("imageHost.publishTimeoutSeconds", "图床发布等待(秒)"),
            java.util.Map.entry("imageHost.queueCapacity", "图床发布队列容量"),
            java.util.Map.entry("indexRetentionDays", "索引保留天数"),
            java.util.Map.entry("queueMaxUpload", "每人排队上传上限"),
            java.util.Map.entry("queueMaxDownload", "每人排队下载上限"));

    public static final java.util.Map<String, String> CLIENT_KEY_NAMES = java.util.Map.of(
            "maxTotalGB", "缓存上限(GB)",
            "ttlDays", "缓存保留天数",
            "maxFileMB", "单图上限(MB)",
            "minFreeDiskGB", "最小剩余空间(GB)",
            "textModeTimeoutSeconds", "文本模式超时(秒)");

    /** 客户端可设置的键（/imagerelay client set）。 */
    public static final java.util.Set<String> CLIENT_KEYS = java.util.Set.of(
            "maxTotalGB", "ttlDays", "maxFileMB", "minFreeDiskGB", "textModeTimeoutSeconds");

    /** 服务端可设置的键（/imagerelay server set）。 */
    public static final java.util.Set<String> SERVER_KEYS = java.util.Set.of(
            "maxImageMB", "mediaKbpsTotal", "mediaKbpsPerViewer",
            "ttlDays", "maxTotalGB", "maxChunksPerImage",
            "serverToClientKbps", "perPlayerTotalKbps", "globalKbps",
            "chunkBytes", "maxSendsPerMinute", "concurrentUploadsPerPlayer",
            "skinMaxKB", "skinUploadCooldownSeconds", "skinTokenMinutes",
            "skinTtlDays", "skinMaxTotalMB",
            "imageHost.timeoutMs", "imageHost.maxAttempts", "imageHost.retryBackoffMs",
            "imageHost.publishTimeoutSeconds", "imageHost.queueCapacity",
            "indexRetentionDays", "queueMaxUpload", "queueMaxDownload");

    /** 修改一个服务端配置并立即生效（写盘 + 重新加载 + 下发调度器）。 */
    public static String setConfigValue(String key, int value) {
        RelayConfig c = CONFIG;
        int old;
        switch (key) {
            case "maxImageMB" -> { old = c.maxImageMB; c.maxImageMB = value; }
            case "mediaKbpsTotal" -> { old = c.mediaKbpsTotal; c.mediaKbpsTotal = value; }
            case "mediaKbpsPerViewer" -> { old = c.mediaKbpsPerViewer; c.mediaKbpsPerViewer = value; }
            case "ttlDays" -> { old = c.ttlDays; c.ttlDays = value; }
            case "maxTotalGB" -> { old = c.maxTotalGB; c.maxTotalGB = value; }
            case "maxChunksPerImage" -> { old = c.maxChunksPerImage; c.maxChunksPerImage = value; }
            case "serverToClientKbps" -> { old = c.serverToClientKbps; c.serverToClientKbps = value; }
            case "perPlayerTotalKbps" -> { old = c.perPlayerTotalKbps; c.perPlayerTotalKbps = value; }
            case "globalKbps" -> { old = c.globalKbps; c.globalKbps = value; }
            case "chunkBytes" -> { old = c.chunkBytes; c.chunkBytes = value; }
            case "maxSendsPerMinute" -> { old = c.maxSendsPerMinute; c.maxSendsPerMinute = value; }
            case "concurrentUploadsPerPlayer" -> { old = c.concurrentUploadsPerPlayer; c.concurrentUploadsPerPlayer = value; }
            case "skinMaxKB" -> { old = c.skinMaxKB; c.skinMaxKB = value; }
            case "skinUploadCooldownSeconds" -> { old = c.skinUploadCooldownSeconds; c.skinUploadCooldownSeconds = value; }
            case "skinTokenMinutes" -> { old = c.skinTokenMinutes; c.skinTokenMinutes = value; }
            case "skinTtlDays" -> { old = c.skinTtlDays; c.skinTtlDays = value; }
            case "skinMaxTotalMB" -> { old = c.skinMaxTotalMB; c.skinMaxTotalMB = value; }
            case "imageHost.timeoutMs" -> { old = c.imageHostTimeoutMs; c.imageHostTimeoutMs = value; }
            case "imageHost.maxAttempts" -> { old = c.imageHostMaxAttempts; c.imageHostMaxAttempts = value; }
            case "imageHost.retryBackoffMs" -> { old = c.imageHostRetryBackoffMs; c.imageHostRetryBackoffMs = value; }
            case "imageHost.publishTimeoutSeconds" -> { old = c.imageHostPublishTimeoutSeconds; c.imageHostPublishTimeoutSeconds = value; }
            case "imageHost.queueCapacity" -> { old = c.imageHostQueueCapacity; c.imageHostQueueCapacity = value; }
            case "indexRetentionDays" -> { old = c.indexRetentionDays; c.indexRetentionDays = value; }
            case "queueMaxUpload" -> { old = c.queueMaxUpload; c.queueMaxUpload = value; }
            case "queueMaxDownload" -> { old = c.queueMaxDownload; c.queueMaxDownload = value; }
            default -> {
                return "未知配置项：" + key;
            }
        }
        try {
            c.write(configPath);
        } catch (Exception e) {
            return "写入配置失败：" + e.getMessage();
        }
        reloadConfig();
        int now = readServerValue(key);
        String extra = now != value ? "（超出范围，已限制为 " + now + "）" : "";
        return SERVER_KEY_NAMES.getOrDefault(key, key) + " 已更改为 " + now + extra;
    }

    private static int readServerValue(String key) {
        RelayConfig c = CONFIG;
        return switch (key) {
            case "maxImageMB" -> c.maxImageMB;
            case "mediaKbpsTotal" -> c.mediaKbpsTotal;
            case "mediaKbpsPerViewer" -> c.mediaKbpsPerViewer;
            case "ttlDays" -> c.ttlDays;
            case "maxTotalGB" -> c.maxTotalGB;
            case "maxChunksPerImage" -> c.maxChunksPerImage;
            case "serverToClientKbps" -> c.serverToClientKbps;
            case "perPlayerTotalKbps" -> c.perPlayerTotalKbps;
            case "globalKbps" -> c.globalKbps;
            case "chunkBytes" -> c.chunkBytes;
            case "maxSendsPerMinute" -> c.maxSendsPerMinute;
            case "concurrentUploadsPerPlayer" -> c.concurrentUploadsPerPlayer;
            case "skinMaxKB" -> c.skinMaxKB;
            case "skinUploadCooldownSeconds" -> c.skinUploadCooldownSeconds;
            case "skinTokenMinutes" -> c.skinTokenMinutes;
            case "skinTtlDays" -> c.skinTtlDays;
            case "skinMaxTotalMB" -> c.skinMaxTotalMB;
            case "imageHost.timeoutMs" -> c.imageHostTimeoutMs;
            case "imageHost.maxAttempts" -> c.imageHostMaxAttempts;
            case "imageHost.retryBackoffMs" -> c.imageHostRetryBackoffMs;
            case "imageHost.publishTimeoutSeconds" -> c.imageHostPublishTimeoutSeconds;
            case "imageHost.queueCapacity" -> c.imageHostQueueCapacity;
            case "indexRetentionDays" -> c.indexRetentionDays;
            case "queueMaxUpload" -> c.queueMaxUpload;
            case "queueMaxDownload" -> c.queueMaxDownload;
            default -> -1;
        };
    }

    /** /imagerelay server list：返回每一项的当前值。 */
    public static java.util.List<String> listServerValues() {
        java.util.List<String> out = new java.util.ArrayList<>();
        for (String key : SERVER_KEYS.stream().sorted().toList()) {
            out.add(SERVER_KEY_NAMES.getOrDefault(key, key) + " (" + key + ") = " + readServerValue(key));
        }
        return out;
    }

    /** 收到客户端上传的皮肤：校验落盘，然后只给上传者发一条带切换按钮的消息。 */
    private static void onSkinUpload(ServerPlayer player, MediaPayloads.SkinUpload payload) {
        if (CRYPTO != null) {
            if (CRYPTO.isLocked(player)) {
                if (!CRYPTO.sendKeyRequired(player, "skin")) {
                    player.sendSystemMessage(ChatPrefix.of().append(net.minecraft.network.chat.Component
                            .literal("服务器已启用图传加密，请联系管理员更新相关插件")
                            .withStyle(net.minecraft.ChatFormatting.YELLOW)));
                }
                return;
            }
        }
        byte[] plain = payload.data();
        if (CRYPTO != null && CRYPTO.enabled()) {
            plain = CRYPTO.decryptFrom(player, "S|" + payload.name(), payload.data());
            if (plain == null) {
                player.sendSystemMessage(ChatPrefix.of().append(net.minecraft.network.chat.Component
                        .literal("上传失败: 图传密钥已失效，请重新输入密钥")
                        .withStyle(net.minecraft.ChatFormatting.RED)));
                return;
            }
        }
        String error = SKINS.save(player, payload.name(), plain);
        if (error != null) {
            player.sendSystemMessage(ChatPrefix.of().append(
                    net.minecraft.network.chat.Component.literal(error)
                            .withStyle(net.minecraft.ChatFormatting.RED)));
            return;
        }
        SkinStore.Page page = SKINS.page(player.getUUID(), 1);
        if (page.items().isEmpty()) {
            player.sendSystemMessage(ChatPrefix.of().append(
                    net.minecraft.network.chat.Component.literal("皮肤已保存，但索引为空，请重试")
                            .withStyle(net.minecraft.ChatFormatting.RED)));
            return;
        }
        SkinStore.Entry entry = page.items().get(0);
        String token = SKINS.newToken(player.getUUID(), entry);

        var line = ChatPrefix.of().append(net.minecraft.network.chat.Component
                .literal("皮肤已上传").withStyle(net.minecraft.ChatFormatting.GREEN));
        if (SkinTailor.available()) {
            line.append(net.minecraft.network.chat.Component.literal(" "));
            line.append(button("[使用classic皮肤]", net.minecraft.ChatFormatting.GOLD,
                    "/imagetransfer skin use " + token + " classic", "点击切换皮肤（宽臂 Steve）"));
            line.append(net.minecraft.network.chat.Component.literal(" "));
            line.append(button("[使用slim皮肤]", net.minecraft.ChatFormatting.AQUA,
                    "/imagetransfer skin use " + token + " slim", "点击切换皮肤（细臂 Alex）"));
        } else {
            line.append(net.minecraft.network.chat.Component
                    .literal("（服务器未安装 FabricTailor）").withStyle(net.minecraft.ChatFormatting.RED));
        }
        player.sendSystemMessage(line);
    }

    private static net.minecraft.network.chat.MutableComponent button(String label,
            net.minecraft.ChatFormatting color, String command, String hover) {
        return Ui.runCommandButton(label, color, command, hover);
    }
}
