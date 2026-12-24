package com.imagecache.mixin;

import com.imagecache.ChatImageButtons;
import com.imagecache.HostChat;
import com.imagecache.ImageCacheMod;
import com.imagecache.ScreenshotLink;
import com.imagecache.TextMode;
import net.minecraft.client.gui.components.ChatComponent;
import net.minecraft.network.chat.Component;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.ModifyVariable;

/**
 * 无 ChatImage 时把 CICode 换成按钮；有 ChatImage 时补一行 [下载原图]。
 * 另外给原版「截图已保存」消息追加 [发送截图]。
 */
@Mixin(ChatComponent.class)
public class TextChatMixin {

    @ModifyVariable(method = "addMessage(Lnet/minecraft/network/chat/Component;)V",
            at = @At("HEAD"), argsOnly = true)
    private Component imagecache$rewriteIncoming(Component message) {
        if (!ImageCacheMod.HAS_CHATIMAGE) {
            message = TextMode.transform(message);
        } else if (ImageCacheMod.enabled()) {
            HostChat.noteMessage(message.getString());
            for (String id : TextMode.relayIds(message.getString())) {
                ChatImageButtons.add(id);
            }
        }
        return message;
    }
}
