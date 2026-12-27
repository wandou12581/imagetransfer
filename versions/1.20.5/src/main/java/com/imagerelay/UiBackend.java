package com.imagerelay;

import net.minecraft.ChatFormatting;
import net.minecraft.network.chat.ClickEvent;
import net.minecraft.network.chat.Component;
import net.minecraft.network.chat.HoverEvent;
import net.minecraft.network.chat.MutableComponent;
import net.minecraft.network.chat.Style;

/** 1.20.5–1.21.4 的交互组件实现（ClickEvent 类 + Action 枚举）。 */
public final class UiBackend {

    private UiBackend() {
    }

    public static MutableComponent runCommandButton(String label, ChatFormatting color,
                                                    String command, String hover) {
        Style style = Style.EMPTY
                .withColor(color)
                .withClickEvent(new ClickEvent(ClickEvent.Action.RUN_COMMAND, command));
        if (hover != null && !hover.isEmpty()) {
            style = style.withHoverEvent(new HoverEvent(HoverEvent.Action.SHOW_TEXT, Component.literal(hover)));
        }
        return Component.literal(label).withStyle(style);
    }

    public static MutableComponent copyToClipboardButton(String label, ChatFormatting color,
                                                         String text, String hover) {
        return Component.literal(label).withStyle(Style.EMPTY
                .withColor(color)
                .withClickEvent(new ClickEvent(ClickEvent.Action.COPY_TO_CLIPBOARD, text))
                .withHoverEvent(new HoverEvent(HoverEvent.Action.SHOW_TEXT, Component.literal(hover))));
    }

    public static MutableComponent suggestCommandButton(String label, ChatFormatting color,
                                                        String command, String hover) {
        Style style = Style.EMPTY
                .withColor(color)
                .withClickEvent(new ClickEvent(ClickEvent.Action.SUGGEST_COMMAND, command));
        if (hover != null && !hover.isEmpty()) {
            style = style.withHoverEvent(new HoverEvent(HoverEvent.Action.SHOW_TEXT, Component.literal(hover)));
        }
        return Component.literal(label).withStyle(style);
    }

    public static Component withOpenFile(Component component, String path) {
        return component.copy().withStyle(component.getStyle()
                .withClickEvent(new ClickEvent(ClickEvent.Action.OPEN_FILE, path)));
    }

    public static Component withHoverText(Component component, String hover) {
        return component.copy().withStyle(component.getStyle()
                .withHoverEvent(new HoverEvent(HoverEvent.Action.SHOW_TEXT, Component.literal(hover))));
    }

    public static String openFileTarget(Component component) {
        ClickEvent click = component.getStyle().getClickEvent();
        if (click != null && click.getAction() == ClickEvent.Action.OPEN_FILE) {
            return click.getValue();
        }
        return null;
    }
}
