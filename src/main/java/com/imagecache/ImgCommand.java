package com.imagecache;

import com.imagerelay.net.MediaIds;
import com.mojang.brigadier.CommandDispatcher;
import com.mojang.brigadier.arguments.StringArgumentType;
import net.fabricmc.fabric.api.client.command.v2.ClientCommandManager;
import net.fabricmc.fabric.api.client.command.v2.FabricClientCommandSource;
import net.minecraft.client.Minecraft;
import net.minecraft.ChatFormatting;
import net.minecraft.network.chat.Component;

import java.nio.file.Path;

/** 客户端命令：/img &lt;本地图片绝对路径&gt; —— 上传后自动把 CICode 发到聊天栏。 */
public final class ImgCommand {

    private ImgCommand() {
    }

    public static void register(CommandDispatcher<FabricClientCommandSource> dispatcher) {
        dispatcher.register(ClientCommandManager.literal("img")
                .then(ClientCommandManager.argument("path", StringArgumentType.greedyString())
                        .executes(ctx -> {
                            String raw = StringArgumentType.getString(ctx, "path").trim();
                            if (raw.length() > 1 && raw.startsWith("\"") && raw.endsWith("\"")) {
                                raw = raw.substring(1, raw.length() - 1);
                            }
                            Path file = Path.of(raw);
                            ctx.getSource().sendFeedback(Component.literal("[图片缓存] 上传中… " + file.getFileName()));
                            MediaTransfer.upload(file, ImgCommand::finish);
                            return 1;
                        })));
    }

    /** 上传结果回调（主线程）。 */
    public static void finish(String result) {
        var player = Minecraft.getInstance().player;
        if (player == null) return;
        if (!MediaIds.isSafeId(result)) {
            player.displayClientMessage(Component.literal("[图片缓存] 上传失败: " + result).withStyle(ChatFormatting.RED), false);
            return;
        }
        String text = "[[CICode,url=" + MediaIds.urlFor(result) + ",name=图片]]";
        player.connection.sendChat(text);
        player.displayClientMessage(Component.literal("[图片缓存] 已发送 " + result.substring(0, 8) + "…").withStyle(ChatFormatting.GREEN), false);
    }
}
