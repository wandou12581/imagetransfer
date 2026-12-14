package com.imagecache;

import net.minecraft.ChatFormatting;
import net.minecraft.network.chat.ClickEvent;
import net.minecraft.network.chat.Component;
import net.minecraft.network.chat.HoverEvent;
import net.minecraft.network.chat.MutableComponent;
import net.minecraft.network.chat.Style;
import net.minecraft.network.chat.contents.TranslatableContents;

import java.nio.file.Files;
import java.nio.file.Path;

/**
 * 截图消息处理分两步：
 * 1) Screenshot._grab 的 Consumer 里只记下路径（此时消息还没被 ChatImage 重建）；
 * 2) 在 ChatComponent 的三参 addMessage 上（ChatImage 重建之后）再把 [发送截图] 追加进去。
 * 每张截图只能发送一次：READY → SENDING → SENT。
 */
public final class ScreenshotLink {

    private enum State { NONE, READY, SENDING, SENT }

    private static volatile String lastPath;
    private static volatile long pendingAt;
    private static volatile State state = State.NONE;

    private ScreenshotLink() {
    }

    /** 步骤 1：原版截图组件进来时记路径（不改组件，ChatImage 会重建它）。 */
    public static void note(Component message) {
        String path = findScreenshotPath(message, 0);
        if (path != null) {
            lastPath = path;
            pendingAt = System.currentTimeMillis();
            state = State.READY;
        }
    }

    /** 步骤 2：消息真正进入聊天栏时（ChatImage 已处理完），追加按钮。 */
    public static Component maybeAttach(Component message) {
        if (message == null) return null;
        String path = lastPath;
        if (path == null) return message;
        if (System.currentTimeMillis() - pendingAt > 5000L) return message;
        String text = message.getString();
        if (!text.contains("截图") && !text.toLowerCase().contains("screenshot")) return message;
        if (text.contains("[发送截图]")) return message;
        pendingAt = 0L;

        MutableComponent button = Component.literal("[发送截图]").withStyle(Style.EMPTY
                .withColor(ChatFormatting.GREEN)
                .withClickEvent(new ClickEvent(ClickEvent.Action.RUN_COMMAND, "/it shot"))
                .withHoverEvent(new HoverEvent(HoverEvent.Action.SHOW_TEXT,
                        Component.literal("发送这张截图到聊天栏"))));
        return message.copy().append(Component.literal(" ")).append(button);
    }

    /** 递归查找指向 screenshots/*.png 的 OPEN_FILE（含 TranslatableContents 的参数）。 */
    private static String findScreenshotPath(Component component, int depth) {
        if (component == null || depth > 8) return null;
        ClickEvent click = component.getStyle().getClickEvent();
        if (click != null && click.getAction() == ClickEvent.Action.OPEN_FILE) {
            String value = click.getValue();
            if (value != null && value.toLowerCase().endsWith(".png") && isScreenshot(value)) {
                return value;
            }
        }
        if (component.getContents() instanceof TranslatableContents tc) {
            for (Object arg : tc.getArgs()) {
                if (arg instanceof Component child) {
                    String found = findScreenshotPath(child, depth + 1);
                    if (found != null) return found;
                }
            }
        }
        for (Component sibling : component.getSiblings()) {
            String found = findScreenshotPath(sibling, depth + 1);
            if (found != null) return found;
        }
        return null;
    }

    private static boolean isScreenshot(String value) {
        try {
            Path path = Path.of(value);
            Path parent = path.getParent();
            if (parent == null || path.getFileName() == null) return false;
            if (!Files.isRegularFile(path)) return false;
            return parent.getFileName() != null && parent.getFileName().toString().equalsIgnoreCase("screenshots");
        } catch (Exception e) {
            return false;
        }
    }

    /** /it shot：每张截图只允许发送一次。 */
    public static void sendLast() {
        var player = net.minecraft.client.Minecraft.getInstance().player;
        if (player == null) return;
        if (state == State.SENDING) {
            status(player, "正在发送这张截图…", ChatFormatting.GRAY);
            return;
        }
        if (state != State.READY || lastPath == null) {
            status(player, "这张截图已经发送过了", ChatFormatting.GRAY);
            return;
        }
        String path = lastPath;
        try {
            if (!Files.isRegularFile(Path.of(path))) {
                status(player, "截图文件不存在，可能已被删除", ChatFormatting.RED);
                state = State.NONE;
                return;
            }
        } catch (Exception e) {
            status(player, "截图路径无效", ChatFormatting.RED);
            return;
        }
        state = State.SENDING;
        ImgCommand.uploadPath(path, result -> {
            if (com.imagerelay.net.MediaIds.isSafeId(result)) {
                state = State.SENT;
            } else {
                state = State.READY;
            }
        });
    }

    private static void status(net.minecraft.client.player.LocalPlayer player, String text, ChatFormatting color) {
        player.displayClientMessage(ChatPrefix.of().append(Component.literal(text).withStyle(color)), false);
    }
}
