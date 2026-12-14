package com.imagecache.mixin;

import com.imagecache.ScreenshotLink;
import net.minecraft.client.Screenshot;
import net.minecraft.network.chat.Component;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.ModifyVariable;

import java.util.function.Consumer;

/** 原版截图：从 Consumer 里拿组件，记下截图路径（不改组件，ChatImage 之后会重建）。 */
@Mixin(Screenshot.class)
public class ScreenshotMixin {

    @ModifyVariable(method = "_grab", at = @At("HEAD"), argsOnly = true)
    private static Consumer<Component> imagecache$wrapConsumer(Consumer<Component> consumer) {
        return component -> {
            ScreenshotLink.note(component);
            consumer.accept(component);
        };
    }
}
