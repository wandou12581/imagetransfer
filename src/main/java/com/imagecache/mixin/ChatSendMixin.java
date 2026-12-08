package com.imagecache.mixin;

import com.imagecache.ChatRewrite;
import net.minecraft.client.multiplayer.ClientPacketListener;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/**
 * 在聊天真正发出前拦截：把本地图片路径上传成内容 id 再重发。
 * 拖拽 / 粘贴 / 手打 CICode 三种入口都会经过这里。
 */
@Mixin(ClientPacketListener.class)
public class ChatSendMixin {

    @Inject(method = "sendChat", at = @At("HEAD"), cancellable = true)
    private void imagecache$rewrite(String message, CallbackInfo ci) {
        if (ChatRewrite.begin((ClientPacketListener) (Object) this, message)) {
            ci.cancel();
        }
    }
}
