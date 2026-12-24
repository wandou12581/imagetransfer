package com.imagecache;

import io.github.kituin.ChatImageCode.FileImageHandler;
import net.minecraft.client.Minecraft;

import java.nio.file.Files;
import java.nio.file.Path;

/**
 * ChatImage 模式：原图下载完成后，把它作为一条“原图”消息显示出来。
 * 做法：先把字节注入 ChatImage（url 带 ?full 变体，避开预览的去重），
 * 再在聊天栏发一条含 CICode 的本地消息，让它解析成图片。
 */
public final class ChatImageOriginal {

    private ChatImageOriginal() {
    }

    public static void show(String id, String baseUrl, Runnable after) {
        DiskCache cache = ImageCacheMod.CACHE;
        Path file = cache == null ? null : cache.fileFor(baseUrl);
        if (file == null) {
            if (after != null) after.run();
            return;
        }
        ImageCacheMod.io().submit(() -> {
            byte[] bytes;
            try {
                bytes = Files.readAllBytes(file);
            } catch (Exception e) {
                ImageCacheMod.LOGGER.warn("[ImageCache] 读取原图失败 {}: {}", file, e.toString());
                Minecraft.getInstance().execute(() -> {
                    if (after != null) after.run();
                });
                return;
            }
            Minecraft.getInstance().execute(() -> {
                String codeUrl = "file:///image_relay/full/" + id;
                try {
                    FileImageHandler.loadFile(bytes, codeUrl);
                    // ChatImage 在 Windows 上会把 url 规范化成 \image_relay\full\<id>，两种 key 都注入一份
                    FileImageHandler.loadFile(bytes, "\\image_relay\\full\\" + id);
                } catch (Throwable t) {
                    ImageCacheMod.LOGGER.warn("[ImageCache] 原图注入失败 {}: {}", codeUrl, t.toString());
                }
                TextMode.reportOriginalRendered(file, codeUrl);
                if (after != null) after.run();
            });
        });
    }

    /** 原图不可用时，把缓存里的服务端预览作为一条“预览”消息显示出来。 */
    public static void showPreview(String id, String baseUrl, Runnable after) {
        DiskCache cache = ImageCacheMod.CACHE;
        Path file = cache == null ? null : cache.fileFor(baseUrl + "#preview");
        if (file == null) {
            if (after != null) after.run();
            return;
        }
        ImageCacheMod.io().submit(() -> {
            byte[] bytes;
            try {
                bytes = Files.readAllBytes(file);
            } catch (Exception e) {
                ImageCacheMod.LOGGER.warn("[ImageCache] 读取预览失败 {}: {}", file, e.toString());
                Minecraft.getInstance().execute(() -> {
                    if (after != null) after.run();
                });
                return;
            }
            Minecraft.getInstance().execute(() -> {
                String codeUrl = "file:///image_relay/preview/" + id;
                try {
                    FileImageHandler.loadFile(bytes, codeUrl);
                    FileImageHandler.loadFile(bytes, "\\image_relay\\preview\\" + id);
                } catch (Throwable t) {
                    ImageCacheMod.LOGGER.warn("[ImageCache] 预览注入失败 {}: {}", codeUrl, t.toString());
                }
                TextMode.reportPreviewRendered(file, codeUrl);
                if (after != null) after.run();
            });
        });
    }
}
