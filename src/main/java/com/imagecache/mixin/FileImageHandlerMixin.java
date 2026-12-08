package com.imagecache.mixin;

import com.imagecache.CacheHooks;
import io.github.kituin.ChatImageCode.FileImageHandler;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/**
 * ChatImage 所有“拿到图片字节”的路径最后都会走 loadFile(byte[], url)
 * （包括服务端分块合并后的结果），在这里把字节落盘。
 */
@Mixin(value = FileImageHandler.class, remap = false)
public class FileImageHandlerMixin {

    @Inject(method = "loadFile([BLjava/lang/String;)V", at = @At("HEAD"), remap = false)
    private static void imagecache$capture(byte[] input, String url, CallbackInfo ci) {
        CacheHooks.captureIfEligible(url, input);
    }
}
