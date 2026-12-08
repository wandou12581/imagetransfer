package com.imagecache.mixin;

import com.imagecache.CacheHooks;
import io.github.kituin.chatimage.integration.ChatImageClientAdapter;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

import java.io.File;

/**
 * 拦 ChatImage 的「本机没有这个文件 → 准备向服务器要」分支：
 * 命中磁盘缓存就直接回放，不再发 file_info。
 */
@Mixin(value = ChatImageClientAdapter.class, remap = false)
public class ChatImageClientAdapterMixin {

    @Inject(method = "sendToServer", at = @At("HEAD"), cancellable = true, remap = false)
    private void imagecache$useDiskCache(String url, File file, boolean isToServer, CallbackInfo ci) {
        if (isToServer) {
            return; // 本机有源文件（自己发的图），不缓存也不拦截
        }
        if (CacheHooks.tryReplayFromDisk(url)) {
            ci.cancel();
        }
    }
}
