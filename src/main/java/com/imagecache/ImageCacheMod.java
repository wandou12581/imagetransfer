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

    public static CacheConfig CONFIG;
    public static DiskCache CACHE;

    private static final ExecutorService IO = Executors.newSingleThreadExecutor(r -> {
        Thread t = new Thread(r, "ImageCache-IO");
        t.setDaemon(true);
        return t;
    });

    private static int ticks;

    @Override
    public void onInitializeClient() {
        if (!net.fabricmc.loader.api.FabricLoader.getInstance().isModLoaded("chatimage")) {
            LOGGER.warn("[ImageTransfer] 客户端未装 ChatImage，图片渲染/改写功能停用（服务端媒体托管不受影响）。");
            return;
        }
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
        CONFIG = CacheConfig.load(cfgFile);

        Path gameDir = FabricLoader.getInstance().getGameDir();
        com.imagerelay.Paths.migrateIfNeeded(gameDir.resolve("image-cache"),
                gameDir.resolve(CONFIG.cachePath));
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
            if (++ticks % 600 == 0 && CONFIG.enabled) {
                IO.submit(ImageCacheMod::gc);
            } else if (ticks % 100 == 0) {
                IO.submit(CACHE::save);
            }
        });        ClientLifecycleEvents.CLIENT_STOPPING.register(client -> {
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

        net.fabricmc.fabric.api.client.command.v2.ClientCommandRegistrationCallback.EVENT.register(
                (dispatcher, registryAccess) -> ImgCommand.register(dispatcher));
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
}
