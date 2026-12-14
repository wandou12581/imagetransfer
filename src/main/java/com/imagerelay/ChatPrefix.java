package com.imagerelay;

import net.minecraft.ChatFormatting;
import net.minecraft.network.chat.Component;
import net.minecraft.network.chat.MutableComponent;

/** 统一的消息前缀：[图传] 灰白色。 */
public final class ChatPrefix {

    private ChatPrefix() {
    }

    public static MutableComponent of() {
        return Component.literal("[图传] ").withStyle(ChatFormatting.GRAY);
    }
}
