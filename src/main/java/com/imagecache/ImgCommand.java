package com.imagecache;

import com.imagerelay.net.MediaIds;
import net.minecraft.client.Minecraft;
import net.minecraft.ChatFormatting;
import net.minecraft.network.chat.Component;

import java.nio.file.Path;
import java.util.function.Consumer;

/** 上传一个本地路径的图片并自动把 CICode 发到聊天栏（由 /imagetransfer upload 转发触发）。 */
public final class ImgCommand {

    private ImgCommand() {
    }

    public static void uploadPath(String raw) {
        uploadPath(raw, null, false);
    }

    /** 带结果回调：result 为安全 id 表示成功，否则是错误文本。 */
    public static void uploadPath(String raw, Consumer<UploadOutcome> onResult) {
        uploadPath(raw, onResult, false);
    }

    private static void uploadPath(String raw, Consumer<UploadOutcome> onResult, boolean skipSkin) {
        if (raw == null) return;
        raw = raw.trim();
        if (raw.length() > 1 && raw.startsWith("\"") && raw.endsWith("\"")) {
            raw = raw.substring(1, raw.length() - 1);
        }
        var player = Minecraft.getInstance().player;
        if (player == null) return;
        Path file = Path.of(raw);
        final String resumeRaw = raw;
        if (!skipSkin && SkinPrompt.maybe(file, () -> uploadPath(resumeRaw, onResult, true))) return;
        player.displayClientMessage(ChatPrefix.of()
                .append(Component.literal("上传中… " + file.getFileName()).withStyle(ChatFormatting.YELLOW)), false);
        MediaTransfer.upload(file, outcome -> {
            finish(outcome);
            if (onResult != null) onResult.accept(outcome);
        });
    }

    /** 上传结果回调（主线程）。 */
    public static void finish(UploadOutcome outcome) {
        var player = Minecraft.getInstance().player;
        if (player == null) return;
        if (outcome == null || !outcome.ok) {
            player.displayClientMessage(ChatPrefix.of()
                    .append(Component.literal("上传失败: " + (outcome == null ? "error" : outcome.error))
                            .withStyle(ChatFormatting.RED)), false);
            return;
        }
        player.connection.sendChat(outcome.chatText());
        player.displayClientMessage(ChatPrefix.of()
                .append(Component.literal("已发送 " + outcome.mediaId.substring(0, 8) + "…")
                        .withStyle(ChatFormatting.GREEN)), false);
    }
}
