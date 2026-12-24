package com.imagecache.mixin;

import com.imagecache.ChatImageButtons;
import com.imagecache.HostChat;
import com.imagecache.ImageCacheMod;
import com.imagecache.TextMode;
import net.minecraft.client.multiplayer.chat.ChatListener;
import net.minecraft.network.chat.Component;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.ModifyVariable;

/**
 * 1.20.5+ 的玩家聊天由 ChatListener 直接调三参 ChatComponent.addMessage，
 * 不经过单参 addMessage（单参只用于系统消息）。在这里处理玩家/伪装聊天：
 * 无 ChatImage 时转成文本模式按钮；有 ChatImage 时在 ChatImage 重建前登记 [下载原图] 按钮与 URL→短码映射。
 */
@Mixin(ChatListener.class)
public class ChatListenerMixin {

    @ModifyVariable(method = "showMessageToPlayer", at = @At("HEAD"), argsOnly = true)
    private Component imagecache$rewritePlayerChat(Component message) {
        if (message == null || !ImageCacheMod.enabled()) return message;
        if (!ImageCacheMod.HAS_CHATIMAGE) {
            return TextMode.transform(message);
        }
        String text = message.getString();
        HostChat.noteMessage(text);
        for (String id : TextMode.relayIds(text)) {
            ChatImageButtons.add(id);
        }
        return message;
    }
}
