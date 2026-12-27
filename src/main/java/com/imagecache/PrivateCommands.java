package com.imagecache;

import com.imagerelay.net.MediaPayloads;
import com.mojang.brigadier.CommandDispatcher;
import com.mojang.brigadier.arguments.StringArgumentType;
import com.mojang.brigadier.builder.LiteralArgumentBuilder;
import com.mojang.brigadier.builder.RequiredArgumentBuilder;
import com.mojang.brigadier.suggestion.SuggestionProvider;
import com.mojang.brigadier.suggestion.Suggestions;
import com.mojang.brigadier.suggestion.SuggestionsBuilder;
import com.mojang.brigadier.tree.CommandNode;
import net.fabricmc.fabric.api.client.networking.v1.ClientPlayNetworking;
import net.minecraft.ChatFormatting;
import net.minecraft.client.Minecraft;
import net.minecraft.client.multiplayer.ClientPacketListener;
import net.minecraft.client.multiplayer.PlayerInfo;
import net.minecraft.commands.SharedSuggestionProvider;
import net.minecraft.network.chat.Component;
import net.minecraft.network.chat.MutableComponent;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.regex.Pattern;

/** /img send、/img relay、/img relay send（/imagetransfer 等价）及私聊图片显示。 */
public final class PrivateCommands {

    public record DropResult(boolean handled, String newValue, String notice) {
    }

    private static final Pattern FILL_PREFIX = Pattern.compile(
            "^/(?:img|imagetransfer)\\s+(?:send\\s+\\S+|relay\\s+send\\s+\\S+|relay)\\s+$");
    private static final Pattern CANDIDATE = Pattern.compile(
            "^/(?:img|imagetransfer)\\s+(?:send|relay)(?:\\s.*)?$");
    private static final Pattern MISSING_SPACE = Pattern.compile(
            "^/(?:img|imagetransfer)\\s+(?:send\\s+\\S+|relay\\s+send\\s+\\S+|relay)$");

    private static final SuggestionProvider<SharedSuggestionProvider> PLAYERS = (ctx, builder) -> {
        ClientPacketListener conn = Minecraft.getInstance().getConnection();
        List<String> names = new ArrayList<>();
        if (conn != null) {
            for (PlayerInfo info : conn.getOnlinePlayers()) {
                if (info != null && info.getProfile() != null) names.add(info.getProfile().getName());
            }
        }
        return SharedSuggestionProvider.suggest(names, builder);
    };

    private PrivateCommands() {
    }

    // ------------------------------------------------------------ 命令执行（拦截 ClientPacketListener.sendCommand）

    /** sendCommand 收到的字符串不带开头的 /。返回 true 表示已本地处理，应取消发给服务端。 */
    public static boolean handleCommand(String command) {
        if (command == null) return false;
        String s = command.trim();
        if (s.startsWith("/")) s = s.substring(1).trim();
        String root;
        if (s.startsWith("img ")) root = "img";
        else if (s.startsWith("imagetransfer ")) root = "imagetransfer";
        else return false;
        String rest = s.substring(root.length()).trim();
        if (rest.equals("key") || rest.startsWith("key ")) {
            String key = rest.length() > 3 ? rest.substring(4).trim() : "";
            ClientCrypto.submitKey(key);
            return true;
        }
        if (rest.equals("send") || rest.startsWith("send ")) {
            String tail = rest.length() > 4 ? rest.substring(5).trim() : "";
            String[] split = splitPlayer(tail);
            if (split == null) {
                usage("/" + root + " send <玩家> <图片路径>");
                return true;
            }
            send(split[0], split[1], false, true);
            return true;
        }
        if (rest.equals("relay") || rest.startsWith("relay ")) {
            String tail = rest.length() > 5 ? rest.substring(6).trim() : "";
            if (tail.equals("send") || tail.startsWith("send ")) {
                String t2 = tail.length() > 4 ? tail.substring(5).trim() : "";
                String[] split = splitPlayer(t2);
                if (split == null) {
                    usage("/" + root + " relay send <玩家> <图片路径>");
                    return true;
                }
                send(split[0], split[1], true, true);
                return true;
            }
            if (tail.isEmpty()) {
                usage("/" + root + " relay <图片路径>");
                return true;
            }
            send("", tail, true, false);
            return true;
        }
        return false;
    }

    private static String[] splitPlayer(String s) {
        if (s == null) return null;
        String t = s.trim();
        int sp = -1;
        for (int i = 0; i < t.length(); i++) {
            if (Character.isWhitespace(t.charAt(i))) {
                sp = i;
                break;
            }
        }
        if (sp <= 0) return null;
        String player = t.substring(0, sp).trim();
        String path = t.substring(sp).trim();
        if (player.isEmpty() || path.isEmpty()) return null;
        return new String[]{player, path};
    }

    private static void usage(String text) {
        var player = Minecraft.getInstance().player;
        if (player == null) return;
        player.displayClientMessage(ChatPrefix.of()
                .append(Component.literal("用法：" + text).withStyle(ChatFormatting.RED)), false);
    }

    /** private=true 时发私聊图片；relayOnly=true 时强制服务端中继。 */
    private static void send(String target, String rawPath, boolean relayOnly, boolean privateSend) {
        var player = Minecraft.getInstance().player;
        if (player == null) return;
        Path file = parsePath(rawPath);
        if (file == null || !Files.isRegularFile(file)) {
            uploadFailed("文件不存在");
            return;
        }
        final String finalTarget = target;
        player.displayClientMessage(ChatPrefix.of()
                .append(Component.literal("上传中… " + file.getFileName()).withStyle(ChatFormatting.YELLOW)), false);
        boolean withPreview = ImageCacheMod.CONFIG == null || ImageCacheMod.CONFIG.previewEnabled;
        MediaTransfer.upload(file, withPreview, relayOnly, privateSend, outcome -> {
            if (outcome == null || !outcome.ok) {
                uploadFailed(outcome == null ? "error" : outcome.error);
                return;
            }
            if (privateSend) {
                try {
                    ClientPlayNetworking.send(new MediaPayloads.PrivateImageSend(
                            finalTarget, outcome.mediaId, outcome.shortCode, outcome.chatText()));
                } catch (Throwable t) {
                    uploadFailed("发送失败");
                }
                return;
            }
            try {
                player.connection.sendChat(outcome.chatText());
            } catch (Throwable t) {
                uploadFailed("发送失败");
                return;
            }
            player.displayClientMessage(ChatPrefix.of()
                    .append(Component.literal("已发送 " + outcome.mediaId.substring(0, 8) + "…")
                            .withStyle(ChatFormatting.GREEN)), false);
        });
    }

    private static Path parsePath(String raw) {
        if (raw == null) return null;
        String s = raw.trim();
        if (s.length() > 1 && s.startsWith("\"") && s.endsWith("\"")) s = s.substring(1, s.length() - 1);
        if (s.startsWith("file:///")) {
            s = s.substring(8);
            if (s.length() > 2 && s.charAt(0) == '/' && s.charAt(2) == ':') s = s.substring(1);
        }
        try {
            return Path.of(s);
        } catch (Exception e) {
            return null;
        }
    }

    private static void uploadFailed(String reason) {
        var player = Minecraft.getInstance().player;
        if (player == null) return;
        player.displayClientMessage(ChatPrefix.of()
                .append(Component.literal("上传失败: " + reason).withStyle(ChatFormatting.RED)), false);
    }

    public static void onNotice(MediaPayloads.PrivateImageNotice notice) {
        if (notice == null) return;
        Minecraft.getInstance().execute(() -> {
            var player = Minecraft.getInstance().player;
            if (player == null) return;
            MutableComponent line = Component.literal("（" + notice.senderName() + "悄悄地说）： ")
                    .withStyle(ChatFormatting.GRAY, ChatFormatting.ITALIC);
            String text = notice.messageText() == null ? "" : notice.messageText();
            if (ImageCacheMod.HAS_CHATIMAGE) {
                line.append(Component.literal(text));
            } else {
                line.append(TextMode.transform(Component.literal(text)));
            }
            player.displayClientMessage(line, false);
        });
    }

    public static void onResult(MediaPayloads.PrivateImageResult result) {
        if (result == null) return;
        Minecraft.getInstance().execute(() -> {
            var player = Minecraft.getInstance().player;
            if (player == null) return;
            if (result.ok()) {
                player.displayClientMessage(Component.literal("（[图传] 已悄悄发给 " + result.targetName() + "）")
                        .withStyle(ChatFormatting.GRAY, ChatFormatting.ITALIC), false);
            } else {
                uploadFailed(result.error() == null || result.error().isEmpty() ? "发送失败" : result.error());
            }
        });
    }

    // ------------------------------------------------------------ Tab 补全（只往客户端用于补全的 dispatcher 加子命令，不遮住服务端 /img）

    public static void addSuggestions(CommandDispatcher<SharedSuggestionProvider> dispatcher) {
        if (dispatcher == null) return;
        for (String root : new String[]{"img", "imagetransfer"}) {
            CommandNode<SharedSuggestionProvider> existing = dispatcher.getRoot().getChild(root);
            if (existing == null) {
                dispatcher.register(LiteralArgumentBuilder.<SharedSuggestionProvider>literal(root)
                        .then(sendNode()).then(relayNode()).then(keyNode()));
            } else {
                if (existing.getChild("send") == null) existing.addChild(sendNode().build());
                if (existing.getChild("relay") == null) existing.addChild(relayNode().build());
                if (existing.getChild("key") == null) existing.addChild(keyNode().build());
            }
        }
    }

    private static LiteralArgumentBuilder<SharedSuggestionProvider> keyNode() {
        return LiteralArgumentBuilder.<SharedSuggestionProvider>literal("key")
                .then(RequiredArgumentBuilder.<SharedSuggestionProvider, String>argument("key",
                                StringArgumentType.greedyString())
                        .executes(ctx -> 1));
    }

    private static LiteralArgumentBuilder<SharedSuggestionProvider> sendNode() {
        return LiteralArgumentBuilder.<SharedSuggestionProvider>literal("send")
                .then(RequiredArgumentBuilder.<SharedSuggestionProvider, String>argument("player",
                                StringArgumentType.word())
                        .suggests(PLAYERS)
                        .then(RequiredArgumentBuilder.<SharedSuggestionProvider, String>argument("path",
                                        StringArgumentType.greedyString())
                                .executes(ctx -> 1)));
    }

    private static LiteralArgumentBuilder<SharedSuggestionProvider> relayNode() {
        return LiteralArgumentBuilder.<SharedSuggestionProvider>literal("relay")
                .then(LiteralArgumentBuilder.<SharedSuggestionProvider>literal("send")
                        .then(RequiredArgumentBuilder.<SharedSuggestionProvider, String>argument("player",
                                        StringArgumentType.word())
                                .suggests(PLAYERS)
                                .then(RequiredArgumentBuilder.<SharedSuggestionProvider, String>argument("path",
                                                StringArgumentType.greedyString())
                                        .executes(ctx -> 1))))
                .then(RequiredArgumentBuilder.<SharedSuggestionProvider, String>argument("path",
                                StringArgumentType.greedyString())
                        .executes(ctx -> 1));
    }

    // ------------------------------------------------------------ 拖拽自动填入路径

    /** 拖拽进入聊天框：仅命令前缀末尾已有空格时填入单张路径（不自动补空格）。 */
    public static DropResult handleDrop(String input, List<Path> paths) {
        if (input == null || !CANDIDATE.matcher(input).matches()) {
            return new DropResult(false, null, null);
        }
        if (!FILL_PREFIX.matcher(input).matches()) {
            if (MISSING_SPACE.matcher(input).matches()) {
                return new DropResult(true, null, "需要在玩家名尾部添加空格");
            }
            return new DropResult(true, null, null);
        }
        if (paths == null || paths.isEmpty()) return new DropResult(true, null, null);
        List<Path> images = new ArrayList<>();
        for (Path p : paths) {
            if (p != null && isImage(p)) images.add(p);
        }
        if (images.isEmpty()) {
            return new DropResult(true, null, "只能拖入图片文件");
        }
        String path = images.get(0).toString();
        String notice = paths.size() > 1 ? "一次只能拖入一张图片" : null;
        if (input.length() + path.length() > 256) {
            return new DropResult(true, null, "路径过长，无法放入聊天输入框");
        }
        return new DropResult(true, input + path, notice);
    }

    private static boolean isImage(Path p) {
        String n = p.getFileName() == null ? "" : p.getFileName().toString().toLowerCase();
        if (!n.matches(".*\\.(png|jpg|jpeg|gif|webp|bmp)$")) return false;
        try {
            return Files.isRegularFile(p);
        } catch (Exception e) {
            return false;
        }
    }
}
