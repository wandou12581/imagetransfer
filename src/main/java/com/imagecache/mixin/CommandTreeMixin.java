package com.imagecache.mixin;

import com.imagecache.PrivateCommands;
import com.mojang.brigadier.CommandDispatcher;
import net.minecraft.client.multiplayer.ClientPacketListener;
import net.minecraft.commands.SharedSuggestionProvider;
import net.minecraft.network.protocol.game.ClientboundCommandsPacket;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/** 往原版补全用的命令树里挂 send/relay 子命令；不注册新根，不遮蔽服务端 /img、/imagetransfer 子命令。 */
@Mixin(ClientPacketListener.class)
public class CommandTreeMixin {

    @Shadow
    private CommandDispatcher<SharedSuggestionProvider> commands;

    @Inject(method = "handleCommands", at = @At("RETURN"))
    private void imagecache$addPrivateCommandSuggestions(ClientboundCommandsPacket packet, CallbackInfo ci) {
        if (commands != null) PrivateCommands.addSuggestions(commands);
    }
}
