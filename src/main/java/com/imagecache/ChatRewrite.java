package com.imagecache;

import com.imagerelay.net.MediaIds;
import net.minecraft.client.Minecraft;
import net.minecraft.client.multiplayer.ClientPacketListener;
import net.minecraft.ChatFormatting;
import net.minecraft.network.chat.Component;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * 发送前改写：把消息里的 file:///本地路径 上传成内容 id，再替换成
 * file:///image_relay/&lt;id&gt;.&lt;ext&gt; 后重发。拖拽、粘贴、手打 CICode 统一处理。
 */
public final class ChatRewrite {

    private static final ThreadLocal<Boolean> RESENDING = ThreadLocal.withInitial(() -> Boolean.FALSE);

    private ChatRewrite() {
    }

    /**
     * @return true 表示已接管（调用方应 cancel 原发送）
     */
    public static boolean begin(ClientPacketListener listener, String message) {
        if (RESENDING.get()) return false;
        if (message == null || message.isEmpty() || message.startsWith("/")) return false;
        if (!ImageCacheMod.enabled()) return false;

        List<PathScanner.Hit> need = new ArrayList<>();
        for (PathScanner.Hit hit : PathScanner.find(message)) {
            if (ChatRewrite.isRelayUrl(hit.raw())) continue;
            Path file = Path.of(hit.path());
            if (!Files.isRegularFile(file) || !isImageFile(file)) continue; // 不是图/文件不在 → 原样保留
            need.add(hit);
        }
        if (need.isEmpty()) return false;

        if (need.size() == 1) {
            Path only = Path.of(need.get(0).path());
            if (SkinPrompt.maybe(only, () -> uploadAll(listener, message, need, 0, new HashMap<>()))) {
                return true;
            }
        }

        uploadAll(listener, message, need, 0, new HashMap<>());
        return true;
    }

    /** 只读前 12 字节判断是不是支持的图片，避免把文本里提到的 file:/// 当成图。 */
    private static boolean isImageFile(Path file) {
        try (var in = Files.newInputStream(file)) {
            byte[] head = in.readNBytes(12);
            return MediaIds.extensionOf(head) != null;
        } catch (Exception e) {
            return false;
        }
    }

    private static void uploadAll(ClientPacketListener listener, String message,
                                  List<PathScanner.Hit> hits, int index,
                                  Map<PathScanner.Hit, UploadOutcome> replaced) {
        Minecraft mc = Minecraft.getInstance();
        if (index >= hits.size()) {
            resend(listener, apply(message, replaced));
            return;
        }
        PathScanner.Hit hit = hits.get(index);
        if (mc.player != null) {
            mc.player.displayClientMessage(
                    ChatPrefix.of().append(Component.literal("上传中 " + (index + 1) + "/" + hits.size() + " …")
                            .withStyle(ChatFormatting.YELLOW)), true);
        }
        MediaTransfer.upload(Path.of(hit.path()), outcome -> {
            if (outcome == null || !outcome.ok) {
                fail("上传失败(" + (outcome == null ? "error" : outcome.error) + ")");
                return;
            }
            replaced.put(hit, outcome);
            uploadAll(listener, message, hits, index + 1, replaced);
        });
    }

    private static String apply(String message, Map<PathScanner.Hit, UploadOutcome> replaced) {
        StringBuilder sb = new StringBuilder(message);
        List<Map.Entry<PathScanner.Hit, UploadOutcome>> entries = new ArrayList<>(replaced.entrySet());
        entries.sort(Comparator.comparingInt((Map.Entry<PathScanner.Hit, UploadOutcome> e) ->
                e.getKey().start()).reversed());
        for (Map.Entry<PathScanner.Hit, UploadOutcome> e : entries) {
            PathScanner.Hit hit = e.getKey();
            UploadOutcome outcome = e.getValue();
            boolean inCode = message.lastIndexOf("[[CICode", hit.start()) > message.lastIndexOf("]]", hit.start());
            String replacement;
            if (inCode) {
                replacement = outcome.isHost() ? outcome.urlValue() : MediaIds.urlFor(outcome.mediaId);
            } else {
                replacement = outcome.isHost() ? outcome.chatText() : MediaIds.urlFor(outcome.mediaId);
            }
            sb.replace(hit.start(), hit.end(), replacement);
        }
        return sb.toString();
    }

    private static void resend(ClientPacketListener listener, String text) {
        RESENDING.set(Boolean.TRUE);
        try {
            listener.sendChat(text);
        } finally {
            RESENDING.set(Boolean.FALSE);
        }
    }

    private static void fail(String reason) {
        Minecraft mc = Minecraft.getInstance();
        if (mc.player != null) {
            mc.player.displayClientMessage(
                    ChatPrefix.of().append(Component.literal(reason + "，本条消息未发送")
                            .withStyle(ChatFormatting.RED)), false);
        }
    }

    public static boolean isRelayUrl(String raw) {
        return MediaIds.idOf(raw) != null;
    }
}
