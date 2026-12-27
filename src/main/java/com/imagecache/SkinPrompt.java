package com.imagecache;

import com.imagerelay.SkinPng;
import com.imagerelay.net.MediaPayloads;
import net.fabricmc.fabric.api.client.networking.v1.ClientPlayNetworking;
import net.minecraft.ChatFormatting;
import net.minecraft.client.Minecraft;
import net.minecraft.network.chat.Component;
import net.minecraft.network.chat.Style;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ThreadLocalRandom;

/**
 * 客户端皮肤识别：尺寸命中 64×64/128×128 时先问“按皮肤处理/按图片发送”，
 * 选择前不发送任何内容。
 */
public final class SkinPrompt {

    private record Pending(Path file, Runnable resume, long at) {
    }

    private static final Map<String, Pending> PENDING = new ConcurrentHashMap<>();
    private static final long TTL_MS = 5 * 60_000L;

    private SkinPrompt() {
    }

    /** @return true 表示已接管（调用方不要再上传/发送）。 */
    public static boolean maybe(Path file, Runnable resume) {
        CacheConfig cfg = ImageCacheMod.CONFIG;
        if (cfg == null || !cfg.skinDetectEnabled) return false;
        int[] dims = readDims(file);
        if (dims == null) return false;
        String token = Long.toHexString(ThreadLocalRandom.current().nextLong() & 0x7fffffffffffffffL);
        PENDING.put(token, new Pending(file, resume, System.currentTimeMillis()));
        Minecraft mc = Minecraft.getInstance();
        mc.execute(() -> {
            if (mc.player == null) return;
            var line = ChatPrefix.of().append(Component.literal(
                    "检测到皮肤文件（" + dims[0] + "×" + dims[1] + "）："));
            line.append(Component.literal(" "));
            line.append(button("[按皮肤处理]", ChatFormatting.AQUA, "/it skin " + token,
                    "上传为皮肤，可用于切换"));
            line.append(Component.literal(" "));
            line.append(button("[按图片发送]", ChatFormatting.GREEN, "/it image " + token,
                    "当作普通图片发送"));
            mc.player.displayClientMessage(line, false);
        });
        return true;
    }

    /** 玩家选择“按皮肤处理”。 */
    public static void useSkin(String token) {
        Pending p = PENDING.remove(token);
        Minecraft mc = Minecraft.getInstance();
        if (p == null || mc.player == null) {
            if (mc.player != null) {
                mc.player.displayClientMessage(ChatPrefix.of().append(
                        Component.literal("这张皮肤的提示已过期").withStyle(ChatFormatting.RED)), false);
            }
            return;
        }
        if (ClientCrypto.isLocked()) {
            Path skinFile = p.file();
            ClientCrypto.queueUpload(() -> uploadSkinFile(skinFile));
            ClientCrypto.requestKey(true, true);
            return;
        }
        uploadSkinFile(p.file());
    }

    private static void uploadSkinFile(Path file) {
        Minecraft mc = Minecraft.getInstance();
        ImageCacheMod.io().submit(() -> {
            try {
                byte[] bytes = Files.readAllBytes(file);
                String name = file.getFileName().toString();
                if (ClientCrypto.isEnabled()) {
                    bytes = ClientCrypto.encrypt("S|" + name, bytes);
                    if (bytes == null) {
                        mc.execute(() -> {
                            if (mc.player != null) {
                                mc.player.displayClientMessage(ChatPrefix.of().append(
                                        Component.literal("上传失败: 图传密钥已失效，请重新输入密钥")
                                                .withStyle(ChatFormatting.RED)), false);
                            }
                        });
                        return;
                    }
                }
                final byte[] sendBytes = bytes;
                final String sendName = name;
                Minecraft.getInstance().execute(() -> ClientPlayNetworking.send(
                        new MediaPayloads.SkinUpload(sendName, sendBytes)));
                mc.execute(() -> {
                    if (mc.player != null) {
                        mc.player.displayClientMessage(ChatPrefix.of().append(
                                Component.literal("皮肤上传中…").withStyle(ChatFormatting.YELLOW)), false);
                    }
                });
            } catch (Exception e) {
                mc.execute(() -> {
                    if (mc.player != null) {
                        mc.player.displayClientMessage(ChatPrefix.of().append(
                                Component.literal("读取皮肤失败：" + e.getMessage())
                                        .withStyle(ChatFormatting.RED)), false);
                    }
                });
            }
        });
    }

    /** 玩家选择“按图片发送”：恢复原本的上传流程。 */
    public static void useImage(String token) {
        Pending p = PENDING.remove(token);
        if (p == null) {
            Minecraft mc = Minecraft.getInstance();
            if (mc.player != null) {
                mc.player.displayClientMessage(ChatPrefix.of().append(
                        Component.literal("这张图片的提示已过期").withStyle(ChatFormatting.RED)), false);
            }
            return;
        }
        Minecraft.getInstance().execute(p.resume());
    }

    public static void tick() {
        long now = System.currentTimeMillis();
        PENDING.entrySet().removeIf(e -> now - e.getValue().at() > TTL_MS);
    }

    private static int[] readDims(Path file) {
        try (var in = Files.newInputStream(file)) {
            byte[] head = in.readNBytes(8192);
            int[] dims = SkinPng.dims(head);
            if (dims == null || SkinPng.isAnimated(head)) return null;
            return dims;
        } catch (Exception e) {
            return null;
        }
    }

    private static Component button(String label, ChatFormatting color, String command, String hover) {
        return com.imagerelay.Ui.runCommandButton(label, color, command, hover);
    }
}
