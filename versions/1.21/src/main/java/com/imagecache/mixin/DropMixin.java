package com.imagecache.mixin;

import com.imagecache.ImageCacheMod;
import com.imagecache.ChatPrefix;
import com.imagecache.PrivateCommands;
import com.imagecache.TextMode;
import com.imagecache.mixin.ChatScreenAccessor;
import net.minecraft.client.Minecraft;
import net.minecraft.client.MouseHandler;
import net.minecraft.client.gui.screens.ChatScreen;
import net.minecraft.ChatFormatting;
import net.minecraft.network.chat.Component;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

import java.nio.file.Path;
import java.util.List;

/**
 * 无 ChatImage 时的拖拽上传：拦 MouseHandler#onDrop（GLFW drop 回调），图片直接上传并发送。
 * 装了 ChatImage 时不动（由它的 FileDragMixin 把路径插进聊天框，再由 sendChat 改写接管）。
 */
@Mixin(MouseHandler.class)
public class DropMixin {

    @Inject(method = "onDrop", at = @At("HEAD"), cancellable = true)
    private void imagecache$onDrop(long window, List<Path> paths, int invalidCount, CallbackInfo ci) {
        if (!ImageCacheMod.enabled()) return;
        Minecraft mc = Minecraft.getInstance();
        if (!(mc.screen instanceof ChatScreen)) return;
        var box = ((ChatScreenAccessor) (Object) mc.screen).imagecache$getInput();
        PrivateCommands.DropResult dropped = PrivateCommands.handleDrop(box.getValue(), paths);
        if (dropped.handled()) {
            if (dropped.newValue() != null) box.setValue(dropped.newValue());
            if (dropped.notice() != null && mc.player != null) {
                mc.player.displayClientMessage(ChatPrefix.of().append(
                        Component.literal(dropped.notice()).withStyle(ChatFormatting.YELLOW)), false);
            }
            ci.cancel();
            return;
        }
        if (ImageCacheMod.HAS_CHATIMAGE) return;
        TextMode.sendPaths(paths);
        ci.cancel();
    }
}
