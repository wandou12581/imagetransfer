package com.imagecache.mixin;

import com.imagecache.PrivateCommands;
import net.minecraft.client.multiplayer.ClientPacketListener;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/** /img send、/img relay、/imagetransfer send/relay 在客户端本地处理，不发给服务端命令解析。 */
@Mixin(ClientPacketListener.class)
public class CommandSendMixin {

    @Inject(method = "sendCommand", at = @At("HEAD"), cancellable = true)
    private void imagecache$privateCommand(String command, CallbackInfo ci) {
        if (PrivateCommands.handleCommand(command)) ci.cancel();
    }
}
