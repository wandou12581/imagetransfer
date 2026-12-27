package com.imagecache;

import net.fabricmc.api.ClientModInitializer;
import net.fabricmc.fabric.api.client.networking.v1.ClientPlayNetworking;
import net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientLifecycleEvents;
import net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientTickEvents;
import net.fabricmc.loader.api.FabricLoader;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.nio.file.Path;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * ChatImage 的客户端磁盘缓存（仅客户端）。
 */
public class ImageCacheMod implements ClientModInitializer {

    public static final Logger LOGGER = LoggerFactory.getLogger("image-cache");

    public static volatile CacheConfig CONFIG;
    private static Path configPath;
    private static long lastConfigMtime;
    public static DiskCache CACHE;
    /** 客户端是否装了 ChatImage；没有时走“文本模式”（按钮接收/拒收 + 自带拖拽）。 */
    public static boolean HAS_CHATIMAGE;

    private static final ExecutorService IO = Executors.newSingleThreadExecutor(r -> {
        Thread t = new Thread(r, "ImageCache-IO");
        t.setDaemon(true);
        return t;
    });

    private static int ticks;

    @Override
    public void onInitializeClient() {
        HAS_CHATIMAGE = FabricLoader.getInstance().isModLoaded("chatimage");
        Path configDir = FabricLoader.getInstance().getConfigDir().resolve("imagetransfer");
        try {
            java.nio.file.Files.createDirectories(configDir);
        } catch (java.io.IOException e) {
            LOGGER.warn("[ImageTransfer] 配置目录创建失败: {}", e.getMessage());
        }
        Path cfgFile = configDir.resolve("client.conf");
        Path legacyCfg = FabricLoader.getInstance().getConfigDir().resolve("image-cache.conf");
        try {
            if (!java.nio.file.Files.exists(cfgFile) && java.nio.file.Files.exists(legacyCfg)) {
                java.nio.file.Files.copy(legacyCfg, cfgFile);
                java.nio.file.Files.deleteIfExists(legacyCfg);
                LOGGER.info("[ImageTransfer] 已迁移客户端配置 {} -> {}", legacyCfg, cfgFile);
            }
        } catch (java.io.IOException e) {
            LOGGER.warn("[ImageTransfer] 客户端配置迁移失败: {}", e.getMessage());
        }
        configPath = cfgFile;
        CONFIG = CacheConfig.load(cfgFile);
        rememberConfigMtime();

        Path gameDir = FabricLoader.getInstance().getGameDir();
        com.imagerelay.Paths.migrateLayout(gameDir);
        ClientCrypto.init();
        Path root = gameDir.resolve(CONFIG.cachePath);
        CACHE = new DiskCache(root, LOGGER::warn);
        CACHE.load();

        LOGGER.info("[ImageCache] 已启用：{}，上限 {} GB，保留 {} 天，单图上限 {} MB",
                CACHE.status(), CONFIG.maxTotalGB, CONFIG.ttlDays, CONFIG.maxFileMB);
        if (CONFIG.maxTotalGB > 8) {
            LOGGER.warn("[ImageCache] maxTotalGB={} 对客户端偏大（这块盘是你的 C 盘），建议改成 2~4 GB",
                    CONFIG.maxTotalGB);
        }
        if (!CONFIG.enabled) {
            LOGGER.info("[ImageCache] 配置 enabled=false，不缓存任何图片。");
        }

        ClientTickEvents.END_CLIENT_TICK.register(client -> {
            ticks++;
            if (ticks % 20 == 0) {
                Handled.tick();
                ClientCommands.cleanup();
                ChatImageButtons.cleanup();
                MediaTransfer.tick();
                HostManager.tick();
                HostChat.cleanup();
                Selftest.tick();
                SkinPrompt.tick();
                ClientCrypto.tick();
                autoReloadCheck();
            }
            if (ticks % 600 == 0 && CONFIG.enabled) {
                IO.submit(ImageCacheMod::gc);
            } else if (ticks % 100 == 0) {
                IO.submit(CACHE::save);
            }
        });

        ClientLifecycleEvents.CLIENT_STOPPING.register(client -> {
            CACHE.save();
            IO.shutdown();
        });

        // 自有媒体协议：内容 id + 24 KiB 分块，服务端托管（结构参考 AtomChat，MIT）
        // 载荷类型已在主入口注册，这里只挂 S2C 接收者
        ClientPlayNetworking.registerGlobalReceiver(com.imagerelay.net.MediaPayloads.UploadResult.TYPE,
                (payload, context) -> MediaTransfer.onUploadResult(payload));
        ClientPlayNetworking.registerGlobalReceiver(com.imagerelay.net.MediaPayloads.Data.TYPE,
                (payload, context) -> MediaTransfer.onData(payload));
        ClientPlayNetworking.registerGlobalReceiver(com.imagerelay.net.MediaPayloads.Missing.TYPE,
                (payload, context) -> MediaTransfer.onMissing(payload));
        ClientPlayNetworking.registerGlobalReceiver(com.imagerelay.net.MediaPayloads.MediaMeta.TYPE,
                (payload, context) -> MediaTransfer.onMeta(payload));
        ClientPlayNetworking.registerGlobalReceiver(com.imagerelay.net.MediaPayloads.ClientUpload.TYPE,
                (payload, context) -> ImgCommand.uploadPath(payload.path()));
        ClientPlayNetworking.registerGlobalReceiver(com.imagerelay.net.MediaPayloads.ClientConfigList.TYPE,
                (payload, context) -> printClientConfigList());
        ClientPlayNetworking.registerGlobalReceiver(com.imagerelay.net.MediaPayloads.ClientConfigSet.TYPE,
                (payload, context) -> {
                    String msg = applyConfigValue(payload.key(), payload.value());
                    var player = net.minecraft.client.Minecraft.getInstance().player;
                    if (player != null) {
                        player.displayClientMessage(
                                ChatPrefix.of().append(net.minecraft.network.chat.Component.literal(msg)), false);
                    }
                });
        ClientPlayNetworking.registerGlobalReceiver(com.imagerelay.net.MediaPayloads.ClientReload.TYPE,
                (payload, context) -> {
                    String msg = reloadConfig();
                    var player = net.minecraft.client.Minecraft.getInstance().player;
                    if (player != null) {
                        player.displayClientMessage(
                                ChatPrefix.of().append(net.minecraft.network.chat.Component.literal(msg)), false);
                    }
                });
        ClientPlayNetworking.registerGlobalReceiver(com.imagerelay.net.MediaPayloads.HostHello.TYPE,
                (payload, context) -> HostManager.onHello(payload));
        ClientPlayNetworking.registerGlobalReceiver(com.imagerelay.net.MediaPayloads.HostInfo.TYPE,
                (payload, context) -> MediaTransfer.onHostInfo(payload));
        ClientPlayNetworking.registerGlobalReceiver(com.imagerelay.net.MediaPayloads.HostLookupResp.TYPE,
                (payload, context) -> HostManager.onLookupResp(payload));
        ClientPlayNetworking.registerGlobalReceiver(com.imagerelay.net.MediaPayloads.PrivateImageNotice.TYPE,
                (payload, context) -> PrivateCommands.onNotice(payload));
        ClientPlayNetworking.registerGlobalReceiver(com.imagerelay.net.MediaPayloads.PrivateImageResult.TYPE,
                (payload, context) -> PrivateCommands.onResult(payload));
        ClientPlayNetworking.registerGlobalReceiver(com.imagerelay.net.MediaPayloads.CryptoHello.TYPE,
                (payload, context) -> ClientCrypto.onHello(payload));
        ClientPlayNetworking.registerGlobalReceiver(com.imagerelay.net.MediaPayloads.CryptoResult.TYPE,
                (payload, context) -> ClientCrypto.onResult(payload));
        ClientPlayNetworking.registerGlobalReceiver(com.imagerelay.net.MediaPayloads.KeyRequired.TYPE,
                (payload, context) -> {
                    boolean ask = MediaTransfer.onKeyRequired(payload);
                    ClientCrypto.onKeyRequired(payload.mediaId(), ask);
                });
        ClientPlayNetworking.registerGlobalReceiver(com.imagerelay.net.MediaPayloads.QueueLimits.TYPE,
                (payload, context) -> ClientCrypto.onQueueLimits(payload));
        ClientPlayNetworking.registerGlobalReceiver(com.imagerelay.net.MediaPayloads.CryptoReset.TYPE,
                (payload, context) -> ClientCrypto.onReset(payload));
        ClientPlayNetworking.registerGlobalReceiver(com.imagerelay.net.MediaPayloads.ClientResetConfig.TYPE,
                (payload, context) -> resetClientDefaults());

        net.fabricmc.fabric.api.client.command.v2.ClientCommandRegistrationCallback.EVENT.register(
                (dispatcher, registryAccess) -> {
                    ClientCommands.register(dispatcher);
                });

        net.fabricmc.fabric.api.client.networking.v1.ClientPlayConnectionEvents.JOIN.register(
                (handler, sender, client) -> {
                    Handled.clear();
                    ClientCrypto.beginSession();
                });
        net.fabricmc.fabric.api.client.networking.v1.ClientPlayConnectionEvents.DISCONNECT.register(
                (handler, client) -> {
                    HostManager.reset();
                    ClientCrypto.onDisconnect();
                });

        if (!HAS_CHATIMAGE) {
            LOGGER.info("[ImageTransfer] 客户端未装 ChatImage：进入文本模式（[接收]/[拒收] 按钮 + 自带拖拽上传）。");
        }
    }

    private static void gc() {
        try {
            int removed = CACHE.gc(CONFIG.ttlMillis(), CONFIG.maxBytes());
            if (removed > 0) {
                LOGGER.info("[ImageCache] 清理 {} 张，当前 {}", removed, CACHE.status());
            }
        } catch (Throwable t) {
            LOGGER.warn("[ImageCache] 清理失败: {}", t.toString());
        }
    }

    public static ExecutorService io() {
        return IO;
    }

    public static boolean enabled() {
        return CONFIG != null && CONFIG.enabled && CACHE != null;
    }

    /** 热重载客户端配置；返回给命令的摘要。 */
    public static String reloadConfig() {
        CacheConfig fresh = CacheConfig.load(configPath);
        String oldPath = CONFIG.cachePath;
        if (!oldPath.equals(fresh.cachePath)) {
            fresh.cachePath = oldPath;
            LOGGER.warn("[ImageCache] cachePath 改动需重启生效，继续使用 {}", oldPath);
        }
        CONFIG = fresh;
        rememberConfigMtime();
        return String.format("配置已重载：预览=%s 超时=%ds 缓存上限=%dGB 单图=%dMB",
                fresh.previewEnabled, fresh.textModeTimeoutSeconds, fresh.maxTotalGB, fresh.maxFileMB);
    }

    /** /img client RDS：客户端配置恢复默认，并清除记住的图传密钥/当前解锁状态。 */
    public static void resetClientDefaults() {
        new CacheConfig().write(configPath);
        CONFIG = CacheConfig.load(configPath);
        rememberConfigMtime();
        ClientCrypto.onClientRds();
        var player = net.minecraft.client.Minecraft.getInstance().player;
        if (player != null) {
            player.displayClientMessage(ChatPrefix.of().append(net.minecraft.network.chat.Component
                    .literal("客户端配置已恢复默认，已清除记住的图传密钥")
                    .withStyle(net.minecraft.ChatFormatting.GREEN)), false);
        }
    }

    private static void rememberConfigMtime() {
        try {
            lastConfigMtime = java.nio.file.Files.getLastModifiedTime(configPath).toMillis();
        } catch (java.io.IOException ignored) {
            lastConfigMtime = 0L;
        }
    }

    private static void autoReloadCheck() {
        if (CONFIG == null || CONFIG.autoReloadSeconds <= 0) return;
        try {
            long now = java.nio.file.Files.getLastModifiedTime(configPath).toMillis();
            if (now != lastConfigMtime) {
                LOGGER.info("[ImageCache] 检测到客户端配置变更，自动重载");
                reloadConfig();
            }
        } catch (java.io.IOException ignored) {
        }
    }

    private static final java.util.Map<String, String> CLIENT_NAMES = java.util.Map.of(
            "maxTotalGB", "缓存上限(GB)",
            "ttlDays", "缓存保留天数",
            "maxFileMB", "单图上限(MB)",
            "minFreeDiskGB", "最小剩余空间(GB)",
            "textModeTimeoutSeconds", "文本模式超时(秒)");

    private static final java.util.List<String> CLIENT_KEY_ORDER = java.util.List.of(
            "maxTotalGB", "ttlDays", "maxFileMB", "minFreeDiskGB", "textModeTimeoutSeconds");
    private static int readClientValue(String key) {
        CacheConfig c = CONFIG;
        return switch (key) {
            case "maxTotalGB" -> c.maxTotalGB;
            case "ttlDays" -> c.ttlDays;
            case "maxFileMB" -> c.maxFileMB;
            case "minFreeDiskGB" -> c.minFreeDiskGB;
            case "textModeTimeoutSeconds" -> c.textModeTimeoutSeconds;
            default -> Integer.MIN_VALUE;
        };
    }

    private static void writeClientValue(String key, int value) {
        CacheConfig c = CONFIG;
        switch (key) {
            case "maxTotalGB" -> c.maxTotalGB = value;
            case "ttlDays" -> c.ttlDays = value;
            case "maxFileMB" -> c.maxFileMB = value;
            case "minFreeDiskGB" -> c.minFreeDiskGB = value;
            case "textModeTimeoutSeconds" -> c.textModeTimeoutSeconds = value;
            default -> {
            }
        }
    }

    /** 由服务端转发的 /imagerelay client set 调用：改内存 → 写盘 → 重新加载（顺带 clamp）。 */
    public static String applyConfigValue(String key, int value) {
        int old = readClientValue(key);
        if (old == Integer.MIN_VALUE) return "未知配置项：" + key;
        writeClientValue(key, value);
        CONFIG.write(configPath);
        reloadConfig();
        int now = readClientValue(key);
        String extra = now != value ? "（超出范围，已限制为 " + now + "）" : "";
        return CLIENT_NAMES.getOrDefault(key, key) + " 已更改为 " + now + extra;
    }

    /** 打印客户端可修改的配置（/imagerelay client list 由服务端触发）。 */
    public static void printClientConfigList() {
        var player = net.minecraft.client.Minecraft.getInstance().player;
        if (player == null) return;
        player.displayClientMessage(ChatPrefix.of().append(
                net.minecraft.network.chat.Component.literal("可修改的配置：")), false);
        for (String key : CLIENT_KEY_ORDER.stream().sorted().toList()) {
            player.displayClientMessage(net.minecraft.network.chat.Component.literal(
                    "  " + CLIENT_NAMES.getOrDefault(key, key) + " (" + key + ") = " + readClientValue(key)), false);
        }
    }
}
