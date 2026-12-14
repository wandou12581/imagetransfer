package com.imagecache;

import com.imagerelay.net.MediaIds;
import net.minecraft.ChatFormatting;
import net.minecraft.network.chat.ClickEvent;
import net.minecraft.network.chat.Component;
import net.minecraft.network.chat.HoverEvent;
import net.minecraft.network.chat.MutableComponent;
import net.minecraft.network.chat.Style;

import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.atomic.AtomicLong;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * 无 ChatImage 时的“文本模式”：把聊天里的 CICode 换成 [接收]/[拒收] 按钮。
 * 每条消息生成一次性 token：第一次操作后进入终态，之后点击只提示“重复操作”。
 */
public final class TextMode {

    private static final Pattern RELAY = Pattern.compile(
            "\\[\\[CICode,[^\\]]*?url=(file:///image_relay/[0-9a-f]{64}\\.[a-z0-9]{1,5})[^\\]]*\\]\\]");
    private static final AtomicLong SEQ = new AtomicLong();

    private TextMode() {
    }

    /** 把消息里的 relay CICode 替换成按钮；没有命中就原样返回。 */
    public static Component transform(Component original) {
        String text = original.getString();
        if (text == null || !text.contains("image_relay/")) return original;
        Matcher m = RELAY.matcher(text);
        if (!m.find()) return original;

        MutableComponent out = Component.literal("");
        int last = 0;
        do {
            if (m.start() > last) {
                out.append(Component.literal(text.substring(last, m.start())));
            }
            String id = MediaIds.idOf(m.group(1));
            if (OwnImages.contains(id)) {
                out.append(Component.literal("[图片 " + id.substring(0, 8) + "（你发送的）]")
                        .withStyle(ChatFormatting.AQUA));
            } else {
                String token = Long.toHexString(SEQ.incrementAndGet()) + Integer.toHexString((int) (Math.random() * 0xFFFF));
                Handled.track(token, id);
                Handled.rememberId(token, id);
                out.append(buttons(id, token));
            }
            last = m.end();
        } while (m.find());
        if (last < text.length()) {
            out.append(Component.literal(text.substring(last)));
        }
        return out;
    }

    private static MutableComponent buttons(String id, String token) {
        String shortId = id.substring(0, 8);
        MutableComponent line = Component.literal("[图片 " + shortId + "] ").withStyle(ChatFormatting.GRAY);
        line.append(Component.literal("[接收]").withStyle(Style.EMPTY
                .withColor(ChatFormatting.GREEN)
                .withClickEvent(new ClickEvent(ClickEvent.Action.RUN_COMMAND, "/it accept " + id + " " + token))
                .withHoverEvent(new HoverEvent(HoverEvent.Action.SHOW_TEXT,
                        Component.literal("下载预览（较快）")))));
        line.append(Component.literal(" "));
        line.append(Component.literal("[原图]").withStyle(Style.EMPTY
                .withColor(ChatFormatting.AQUA)
                .withClickEvent(new ClickEvent(ClickEvent.Action.RUN_COMMAND, "/it full " + id + " " + token))
                .withHoverEvent(new HoverEvent(HoverEvent.Action.SHOW_TEXT,
                        Component.literal("下载完整原图（较慢、较大）")))));
        line.append(Component.literal(" "));
        line.append(Component.literal("[拒收]").withStyle(Style.EMPTY
                .withColor(ChatFormatting.RED)
                .withClickEvent(new ClickEvent(ClickEvent.Action.RUN_COMMAND, "/it reject " + id + " " + token))
                .withHoverEvent(new HoverEvent(HoverEvent.Action.SHOW_TEXT,
                        Component.literal("不下载这张图")))));
        return line;
    }

    /** 从一条消息里提取所有 relay 图片 id（ChatImage 模式用来决定要不要加下载按钮）。 */
    public static List<String> relayIds(String text) {
        List<String> ids = new ArrayList<>();
        if (text == null || !text.contains("image_relay/")) return ids;
        Matcher m = RELAY.matcher(text);
        while (m.find()) ids.add(MediaIds.idOf(m.group(1)));
        return ids;
    }

    /** ChatImage 模式下单独一行绿色 [下载图片]。 */
    public static Component downloadButton(String id, String token) {
        return Component.literal("[下载图片]").withStyle(Style.EMPTY
                .withColor(ChatFormatting.GREEN)
                .withClickEvent(new ClickEvent(ClickEvent.Action.RUN_COMMAND, "/it dl " + id + " " + token))
                .withHoverEvent(new HoverEvent(HoverEvent.Action.SHOW_TEXT,
                        Component.literal("下载原图并保存到本地"))));
    }

    /** 失败提示 + 可点的 [重试]，command 决定重试执行哪条命令。 */
    public static void reportErrorWithRetry(String id, String token, String why, String command) {
        var player = net.minecraft.client.Minecraft.getInstance().player;
        if (player == null) return;
        MutableComponent line = ChatPrefix.of()
                .append(Component.literal("下载失败 " + id.substring(0, 8) + "：" + why + " ")
                        .withStyle(ChatFormatting.RED));
        line.append(Component.literal("[重试]").withStyle(Style.EMPTY
                .withColor(ChatFormatting.GREEN)
                .withClickEvent(new ClickEvent(ClickEvent.Action.RUN_COMMAND, command))
                .withHoverEvent(new HoverEvent(HoverEvent.Action.SHOW_TEXT,
                        Component.literal("重新下载这张图")))));
        player.displayClientMessage(line, false);
    }

    /** 下载完成后的本地提示：路径可点开文件夹，另有[复制路径]（都是原版点击动作）。 */
    public static void reportSaved(String id, Path file, boolean alreadyCached, boolean preview) {
        var player = net.minecraft.client.Minecraft.getInstance().player;
        if (player == null) return;
        Path folder = file.getParent();
        String what = preview ? "预览" : "原图";
        MutableComponent line = ChatPrefix.of()
                .append(Component.literal(alreadyCached ? ("已缓存" + what + "：") : (what + "已下载至：")));
        // 显示时压缩路径，避免 ChatImage 把路径当图片再次解析；真实路径放在点击事件里
        line.append(Component.literal(shortPath(file.toString())).withStyle(Style.EMPTY
                .withColor(ChatFormatting.AQUA)
                .withClickEvent(new ClickEvent(ClickEvent.Action.OPEN_FILE, folder.toString()))
                .withHoverEvent(new HoverEvent(HoverEvent.Action.SHOW_TEXT,
                        Component.literal(file.toString() + "\n点击打开所在文件夹")))));
        line.append(Component.literal(" "));
        line.append(Component.literal("[复制路径]").withStyle(Style.EMPTY
                .withColor(ChatFormatting.YELLOW)
                .withClickEvent(new ClickEvent(ClickEvent.Action.COPY_TO_CLIPBOARD, file.toString()))
                .withHoverEvent(new HoverEvent(HoverEvent.Action.SHOW_TEXT,
                        Component.literal("把完整路径复制到剪贴板")))));
        player.displayClientMessage(line, false);
    }

    public static void reportRejected(String id) {        var player = net.minecraft.client.Minecraft.getInstance().player;
        if (player == null) return;
        player.displayClientMessage(ChatPrefix.of()
                .append(Component.literal("已拒收 " + id.substring(0, 8)).withStyle(ChatFormatting.GRAY)), false);
    }

    /** ChatImage 模式下“原图下载完成”的消息：前缀 + CICode（由 ChatImage 渲染成图片）+ 复制路径。 */
    public static void reportOriginalRendered(Path file, String codeUrl) {
        var player = net.minecraft.client.Minecraft.getInstance().player;
        if (player == null) return;
        MutableComponent line = ChatPrefix.of()
                .append(Component.literal("原图下载完成：").withStyle(ChatFormatting.GRAY));
        line.append(Component.literal("[[CICode,url=" + codeUrl + "]]"));
        line.append(Component.literal(" "));
        line.append(Component.literal("[复制路径]").withStyle(Style.EMPTY
                .withColor(ChatFormatting.YELLOW)
                .withClickEvent(new ClickEvent(ClickEvent.Action.COPY_TO_CLIPBOARD, file.toString()))
                .withHoverEvent(new HoverEvent(HoverEvent.Action.SHOW_TEXT,
                        Component.literal(file.toString())))));
        player.displayClientMessage(line, false);
    }

    /** 中间省略的长路径，避免 ChatImage 把带扩展名的完整路径又识别成图片。 */
    private static String shortPath(String path) {
        if (path == null || path.length() <= 42) return path;
        return path.substring(0, 14) + "…" + path.substring(path.length() - 24);
    }

    /** 点击后立即反馈，避免“点了没反应”。 */
    public static void reportDownloading(String id, boolean preview) {
        var player = net.minecraft.client.Minecraft.getInstance().player;
        if (player == null) return;
        String what = preview ? "预览" : "原图";
        String hint = preview ? "" : "（原图较慢，请稍候）";
        player.displayClientMessage(ChatPrefix.of()
                .append(Component.literal("正在下载" + what + " " + id.substring(0, 8) + "…" + hint)
                        .withStyle(ChatFormatting.YELLOW)), false);
    }

    /** 原图开始下载时的估时提示（仅在多数秒时才显示）。 */
    public static void reportEta(String id, int bytes, double seconds) {
        var player = net.minecraft.client.Minecraft.getInstance().player;
        if (player == null) return;
        String size = bytes >= 1024 * 1024
                ? String.format("%.1f MB", bytes / 1024.0 / 1024.0)
                : (bytes / 1024) + " KB";
        player.displayClientMessage(ChatPrefix.of()
                .append(Component.literal(String.format("原图 %s，预计约 %.0f 秒", size, seconds))
                        .withStyle(ChatFormatting.YELLOW)), false);
    }

    public static void reportBusy() {
        var player = net.minecraft.client.Minecraft.getInstance().player;
        if (player == null) return;
        player.displayClientMessage(ChatPrefix.of()
                .append(Component.literal("正在下载中，请稍候").withStyle(ChatFormatting.GRAY)), false);
    }

    public static void reportRetrySoon() {
        var player = net.minecraft.client.Minecraft.getInstance().player;
        if (player == null) return;
        player.displayClientMessage(ChatPrefix.of()
                .append(Component.literal("稍后再试").withStyle(ChatFormatting.GRAY)), false);
    }

    public static void reportTimeout() {
        var player = net.minecraft.client.Minecraft.getInstance().player;
        if (player == null) return;
        player.displayClientMessage(ChatPrefix.of()
                .append(Component.literal("已超时").withStyle(ChatFormatting.GRAY)), false);
    }

    public static void reportDuplicate() {
        var player = net.minecraft.client.Minecraft.getInstance().player;
        if (player == null) return;
        player.displayClientMessage(ChatPrefix.of()
                .append(Component.literal("重复操作").withStyle(ChatFormatting.GRAY)), false);
    }

    public static void reportError(String id, String why) {
        var player = net.minecraft.client.Minecraft.getInstance().player;
        if (player == null) return;
        player.displayClientMessage(ChatPrefix.of()
                .append(Component.literal("下载失败 " + id.substring(0, 8) + "：" + why)
                        .withStyle(ChatFormatting.RED)), false);
    }

    /** 拖拽进来的多张图：逐个上传后直接发送（无 ChatImage 时使用）。 */
    public static void sendPaths(List<Path> paths) {
        List<Path> images = new ArrayList<>();
        for (Path p : paths) {
            String name = p.getFileName() == null ? "" : p.getFileName().toString().toLowerCase();
            if (name.matches(".*\\.(png|jpg|jpeg|gif|webp|bmp)$")) images.add(p);
        }
        if (images.isEmpty()) return;
        if (images.size() == 1 && SkinPrompt.maybe(images.get(0), () -> uploadNext(images, 0))) return;
        uploadNext(images, 0);
    }

    private static void uploadNext(List<Path> images, int index) {
        if (index >= images.size()) return;
        MediaTransfer.upload(images.get(index), result -> {
            if (!MediaIds.isSafeId(result)) {
                var player = net.minecraft.client.Minecraft.getInstance().player;
                if (player != null) {
                    player.displayClientMessage(ChatPrefix.of()
                            .append(Component.literal("上传失败：" + result).withStyle(ChatFormatting.RED)), false);
                }
                return;
            }
            var player = net.minecraft.client.Minecraft.getInstance().player;
            if (player != null) {
                player.connection.sendChat("[[CICode,url=" + MediaIds.urlFor(result) + ",name=图片]]");
            }
            uploadNext(images, index + 1);
        });
    }
}
