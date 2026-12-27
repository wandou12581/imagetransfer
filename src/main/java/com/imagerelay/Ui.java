package com.imagerelay;

import net.minecraft.ChatFormatting;
import net.minecraft.network.chat.Component;
import net.minecraft.network.chat.MutableComponent;

/**
 * 稳定的交互组件构造入口：所有按钮/悬浮/点击都在这里构造，
 * 具体实现放在各 MC 版本的 {@link UiBackend} 里（1.21.5+ 组件 API 变了只需换后端）。
 */
public final class Ui {

    private Ui() {
    }

    /** 可点击执行命令的按钮组件。 */
    public static MutableComponent runCommandButton(String label, ChatFormatting color,
                                                    String command, String hover) {
        return UiBackend.runCommandButton(label, color, command, hover);
    }

    /** 可点击复制到剪贴板的按钮组件。 */
    public static MutableComponent copyToClipboardButton(String label, ChatFormatting color,
                                                         String text, String hover) {
        return UiBackend.copyToClipboardButton(label, color, text, hover);
    }

    /** 可点击把命令预填到聊天栏的按钮（不直接发送）。 */
    public static MutableComponent suggestCommandButton(String label, ChatFormatting color,
                                                        String command, String hover) {
        return UiBackend.suggestCommandButton(label, color, command, hover);
    }

    /** 给已有组件加“点击打开文件/文件夹”的点击事件（保留原样式）。 */
    public static Component withOpenFile(Component component, String path) {
        return UiBackend.withOpenFile(component, path);
    }

    /** 给已有组件加悬浮文字（保留原样式）。 */
    public static Component withHoverText(Component component, String hover) {
        return UiBackend.withHoverText(component, hover);
    }

    /** 读取组件自身 OPEN_FILE 点击事件的目标路径；没有返回 null。 */
    public static String openFileTarget(Component component) {
        return UiBackend.openFileTarget(component);
    }
}
