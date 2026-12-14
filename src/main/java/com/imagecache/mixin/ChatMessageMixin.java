package com.imagecache.mixin;

import com.imagecache.ScreenshotLink;
import net.minecraft.client.GuiMessageTag;
import net.minecraft.client.gui.components.ChatComponent;
import net.minecraft.network.chat.Component;
import net.minecraft.network.chat.MessageSignature;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.ModifyVariable;

/**
 * ChatImage 会在单参 addMessage 里重建整条消息（丢掉之前追加的节点），
 * 所以按钮要挂在三参 addMessage 上：此时 ChatImage 已经处理完。
 */
@Mixin(ChatComponent.class)
public class ChatMessageMixin {

    @ModifyVariable(method = "addMessage(Lnet/minecraft/network/chat/Component;Lnet/minecraft/network/chat/MessageSignature;Lnet/minecraft/client/GuiMessageTag;)V",
            at = @At("HEAD"), argsOnly = true)
    private Component imagecache$attachScreenshotButton(Component message) {
        return ScreenshotLink.maybeAttach(message);
    }
}
