package com.imagecache.mixin;

import com.imagecache.HostChat;
import io.github.kituin.ChatImageCode.ChatImageFrame;
import io.github.kituin.ChatImageCode.ClientStorage;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/** ChatImage 加载 http 外链失败时（轮询/超时/文件过大）通知本模组补 [重试]。 */
@Mixin(value = ClientStorage.class, remap = false)
public class ChatImageErrorMixin {

    @Inject(method = "AddImageError(Ljava/lang/String;Lio/github/kituin/ChatImageCode/ChatImageFrame$FrameError;)V",
            at = @At("HEAD"), remap = false)
    private static void imagecache$onHttpError(String url, ChatImageFrame.FrameError error, CallbackInfo ci) {
        HostChat.onPreviewLoadFailed(url);
    }
}
