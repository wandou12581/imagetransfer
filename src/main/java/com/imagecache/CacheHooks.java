package com.imagecache;

import io.github.kituin.ChatImageCode.FileImageHandler;
import net.minecraft.client.Minecraft;

import java.io.File;

/**
 * 混入点之间的胶水：缓存命中判断、异步读盘、主线程回放、命中后落盘。
 */
public final class CacheHooks {

    private static final ThreadLocal<Boolean> REPLAYING = ThreadLocal.withInitial(() -> Boolean.FALSE);

    private CacheHooks() {
    }

    /**
     * ChatImage 的 sendToServer(url, file, isToServer)：
     * isToServer=false 表示本机没有这个文件、准备向服务器要 —— 正是我们要拦的时机。
     *
     * @return true 表示已从磁盘缓存回放，调用方应取消原逻辑
     */
    public static boolean tryReplayFromDisk(String url) {
        // 原图变体：无论 ChatImage 传进来的是 file:///... 还是被规范化成 \image_relay\full\...，
        // 都按“url 里出现的 <64hex>.<ext>”找到本地缓存并注入，注入 key 用调用方给的原样 url
        if (url != null && url.contains("image_relay") && url.contains("full")) {
            java.util.regex.Matcher m = java.util.regex.Pattern
                    .compile("([0-9a-f]{64}\\.[a-z0-9]{1,5})").matcher(url.replace('\\', '/'));
            DiskCache cache = ImageCacheMod.CACHE;
            if (m.find() && cache != null) {
                String id = m.group(1);
                String base = "file:///image_relay/" + id;
                if (cache.has(base)) {
                    Minecraft client = Minecraft.getInstance();
                    ImageCacheMod.io().submit(() -> {
                        byte[] data = cache.read(base);
                        if (data == null) return;
                        client.execute(() -> {
                            try {
                                FileImageHandler.loadFile(data, url);
                            } catch (Throwable t) {
                                ImageCacheMod.LOGGER.warn("[ImageCache] 原图回放失败 {}: {}", url, t.toString());
                            }
                        });
                    });
                    return true;
                }
            }
        }
        // 服务端托管媒体系列：按内容 id 向服务端要，不走 ChatImage 的通道
        String mediaId = com.imagerelay.net.MediaIds.idOf(url);
        if (mediaId != null) {
            MediaTransfer.fetchPreview(mediaId, url);
            return true;
        }
        if (!eligible(url)) return false;
        DiskCache cache = ImageCacheMod.CACHE;
        if (!cache.has(url)) return false;

        Minecraft client = Minecraft.getInstance();
        ImageCacheMod.io().submit(() -> {
            byte[] data = cache.read(url);
            if (data == null) return;
            client.execute(() -> {
                REPLAYING.set(Boolean.TRUE);
                try {
                    FileImageHandler.loadFile(data, url);
                    ImageCacheMod.LOGGER.debug("[ImageCache] 命中缓存 {}（{}）", url, data.length + " B");
                } catch (Throwable t) {
                    ImageCacheMod.LOGGER.warn("[ImageCache] 缓存回放失败 {}: {}", url, t.toString());
                } finally {
                    REPLAYING.set(Boolean.FALSE);
                }
            });
        });
        return true;
    }

    /** 在 ChatImage 解码前把字节落盘（只针对"别人发的本地图"，http 和自己的图都不存）。 */
    public static void captureIfEligible(String url, byte[] bytes) {
        if (bytes == null || bytes.length == 0) return;
        if (REPLAYING.get()) return;
        if (!eligible(url)) return;
        ImageCacheMod.io().submit(() -> ImageCacheMod.CACHE.write(
                url, bytes,
                (long) ImageCacheMod.CONFIG.maxFileMB * 1024 * 1024,
                (long) ImageCacheMod.CONFIG.minFreeDiskGB * 1024 * 1024 * 1024));
    }

    private static boolean eligible(String url) {
        if (!ImageCacheMod.enabled()) return false;
        if (url == null || url.isEmpty()) return false;
        if (ImageCacheMod.CONFIG.ignoreHttp
                && (url.startsWith("http://") || url.startsWith("https://"))) {
            return false;
        }
        if (!ImageCacheMod.CONFIG.cacheServerImages) return false;
        // 本机存在同名文件 = 这是自己发的图；源文件就在本地，再存一份是浪费
        try {
            if (new File(url).exists()) return false;
        } catch (Exception ignored) {
            return false;
        }
        return true;
    }
}
