package com.imagerelay;

import com.mojang.brigadier.CommandDispatcher;
import com.mojang.brigadier.arguments.IntegerArgumentType;
import com.mojang.brigadier.arguments.StringArgumentType;
import com.mojang.brigadier.builder.LiteralArgumentBuilder;
import net.minecraft.commands.CommandSourceStack;
import net.minecraft.commands.Commands;
import net.minecraft.network.chat.Component;
import net.minecraft.network.chat.MutableComponent;
import net.minecraft.network.chat.Style;
import net.minecraft.network.chat.ClickEvent;
import net.minecraft.network.chat.HoverEvent;
import net.minecraft.ChatFormatting;

import java.nio.file.Path;
import java.text.SimpleDateFormat;
import java.util.Date;
import net.minecraft.server.level.ServerPlayer;
import com.imagerelay.net.MediaPayloads;
import net.fabricmc.fabric.api.networking.v1.ServerPlayNetworking;

/**
 * /imagetransfer（简写 /img）命令树。
 *
 * <pre>
 *   upload &lt;path&gt;            让发起者客户端上传一张本地图片（无需 OP）
 *   client set/list/reload    改发起者客户端配置（无需 OP）
 *   server set/list/reload    改服务端配置（权限 2）
 *   status/gc/pin/selftest/reload（权限 2）
 * </pre>
 */
public final class RelayCommand {

    private RelayCommand() {
    }

    public static void register(CommandDispatcher<CommandSourceStack> dispatcher) {
        dispatcher.register(tree("imagetransfer"));
        // 简写别名，和 /imagetransfer 完全同一棵树
        dispatcher.register(tree("img"));
    }

    private static LiteralArgumentBuilder<CommandSourceStack> tree(String root) {
        LiteralArgumentBuilder<CommandSourceStack> node = Commands.literal(root);

        // ---- 无需 OP ----
        node.then(Commands.literal("upload")
                .then(Commands.argument("path", StringArgumentType.greedyString())
                        .executes(ctx -> {
                            var source = ctx.getSource();
                            ServerPlayer player = source.getPlayer();
                            if (player == null) {
                                reply(source, "该命令需要在游戏内执行");
                                return 0;
                            }
                            String path = StringArgumentType.getString(ctx, "path").trim();
                            if (!ServerPlayNetworking.canSend(player, MediaPayloads.ClientUpload.TYPE)) {
                                reply(source, "客户端未安装或版本过旧，无法上传");
                                return 0;
                            }
                            ServerPlayNetworking.send(player, new MediaPayloads.ClientUpload(path));
                            reply(source, "已请求客户端上传：" + path);
                            return 1;
                        })));

        node.then(Commands.literal("skin")
                .then(Commands.literal("list")
                        .executes(ctx -> showSkinPage(ctx.getSource(), 1))
                        .then(Commands.argument("page", IntegerArgumentType.integer(1))
                                .executes(ctx -> showSkinPage(ctx.getSource(),
                                        IntegerArgumentType.getInteger(ctx, "page")))))
                .then(Commands.literal("use")
                        .then(Commands.argument("token", StringArgumentType.word())
                                .then(Commands.argument("model", StringArgumentType.word())
                                        .executes(ctx -> useSkin(ctx.getSource(),
                                                StringArgumentType.getString(ctx, "token"),
                                                StringArgumentType.getString(ctx, "model")))))));

        node.then(Commands.literal("client")
                .then(Commands.literal("set")
                        .then(Commands.argument("key", StringArgumentType.word())
                                .suggests((ctx, builder) -> {
                                    ImageRelay.CLIENT_KEYS.stream().sorted().forEach(builder::suggest);
                                    return builder.buildFuture();
                                })
                                .then(Commands.argument("value", IntegerArgumentType.integer())
                                        .executes(ctx -> {
                                            var source = ctx.getSource();
                                            var player = source.getPlayer();
                                            if (player == null) {
                                                reply(source, "该命令需要在游戏内执行");
                                                return 0;
                                            }
                                            String key = StringArgumentType.getString(ctx, "key");
                                            int value = IntegerArgumentType.getInteger(ctx, "value");
                                            if (!ImageRelay.CLIENT_KEYS.contains(key)) {
                                                reply(source, "未知客户端配置项：" + key
                                                        + "（可用：" + String.join("、", ImageRelay.CLIENT_KEYS.stream().sorted()
                                                        .map(k -> ImageRelay.CLIENT_KEY_NAMES.getOrDefault(k, k) + "(" + k + ")").toList()) + "）");
                                                return 0;
                                            }
                                            if (!ServerPlayNetworking.canSend(player, MediaPayloads.ClientConfigSet.TYPE)) {
                                                reply(source, "客户端未安装或版本过旧，无法下发配置");
                                                return 0;
                                            }
                                            ServerPlayNetworking.send(player, new MediaPayloads.ClientConfigSet(key, value));
                                            return 1;
                                        }))))
                .then(Commands.literal("list").executes(ctx -> {
                    var source = ctx.getSource();
                    var player = source.getPlayer();
                    if (player == null) {
                        reply(source, "该命令需要在游戏内执行");
                        return 0;
                    }
                    if (!ServerPlayNetworking.canSend(player, MediaPayloads.ClientConfigList.TYPE)) {
                        reply(source, "客户端未安装或版本过旧，无法列出配置");
                        return 0;
                    }
                    ServerPlayNetworking.send(player, new MediaPayloads.ClientConfigList());
                    return 1;
                }))
                .then(Commands.literal("reload").executes(ctx -> {
                    var source = ctx.getSource();
                    var player = source.getPlayer();
                    if (player == null) {
                        reply(source, "该命令需要在游戏内执行");
                        return 0;
                    }
                    if (!ServerPlayNetworking.canSend(player, MediaPayloads.ClientReload.TYPE)) {
                        reply(source, "客户端未安装或版本过旧，无法远程重载");
                        return 0;
                    }
                    ServerPlayNetworking.send(player, new MediaPayloads.ClientReload());
                    reply(source, "已通知客户端重载 client.conf");
                    return 1;
                }))
                .then(Commands.literal("RDS").executes(ctx -> {
                    var source = ctx.getSource();
                    var player = source.getPlayer();
                    if (player == null) {
                        reply(source, "该命令需要在游戏内执行");
                        return 0;
                    }
                    if (!ServerPlayNetworking.canSend(player, MediaPayloads.ClientResetConfig.TYPE)) {
                        reply(source, "客户端未安装或版本过旧，无法重置配置");
                        return 0;
                    }
                    ServerPlayNetworking.send(player, new MediaPayloads.ClientResetConfig());
                    if (ImageRelay.CRYPTO != null) ImageRelay.CRYPTO.lockPlayer(player);
                    return 1;
                })));

        // ---- 需要权限 2 ----
        node.then(Commands.literal("server").requires(op())
                .then(Commands.literal("set")
                        .then(Commands.argument("key", StringArgumentType.word())
                                .suggests((ctx, builder) -> {
                                    ImageRelay.SERVER_KEYS.stream().sorted().forEach(builder::suggest);
                                    return builder.buildFuture();
                                })
                                .then(Commands.argument("value", IntegerArgumentType.integer())
                                        .executes(ctx -> {
                                            String key = StringArgumentType.getString(ctx, "key");
                                            int value = IntegerArgumentType.getInteger(ctx, "value");
                                            if (!ImageRelay.SERVER_KEYS.contains(key)) {
                                                reply(ctx.getSource(), "未知服务端配置项：" + key
                                                        + "（可用：" + String.join("、", ImageRelay.SERVER_KEYS.stream().sorted()
                                                        .map(k -> ImageRelay.SERVER_KEY_NAMES.getOrDefault(k, k) + "(" + k + ")").toList()) + "）");
                                                return 0;
                                            }
                                            reply(ctx.getSource(), ImageRelay.setConfigValue(key, value));
                                            return 1;
                                        }))))
                .then(Commands.literal("list").executes(ctx -> {
                    reply(ctx.getSource(), "可修改的配置：");
                    for (String line : ImageRelay.listServerValues()) {
                        ctx.getSource().sendSuccess(() -> Component.literal("  " + line), false);
                    }
                    return 1;
                }))
                .then(Commands.literal("reload").executes(ctx -> {
                    reply(ctx.getSource(), ImageRelay.reloadConfig());
                    return 1;
                }))
                .then(Commands.literal("key").requires(src -> src.hasPermission(4))
                        .then(Commands.literal("list").executes(ctx -> {
                            var source = ctx.getSource();
                            String key = ImageRelay.CRYPTO == null ? "" : ImageRelay.CRYPTO.keyText();
                            if (key == null || key.isEmpty()) {
                                source.sendSuccess(() -> ChatPrefix.of().append(Component.literal(
                                        "服务器未设置图传密钥").withStyle(ChatFormatting.GRAY)), false);
                            } else {
                                MutableComponent line = ChatPrefix.of().append(Component.literal(
                                        "当前服务器图传密钥：").withStyle(ChatFormatting.GRAY))
                                        .append(Component.literal(key).withStyle(ChatFormatting.YELLOW));
                                source.sendSuccess(() -> line, false);
                            }
                            return 1;
                        }))
                        .then(Commands.literal("reset").executes(ctx -> {
                            String msg = ImageRelay.resetCryptoKey();
                            ctx.getSource().sendSuccess(() -> ChatPrefix.of().append(Component.literal(msg)
                                    .withStyle(ChatFormatting.GREEN)), false);
                            return 1;
                        })))
                .then(Commands.literal("RDS").requires(src -> src.hasPermission(4)).executes(ctx -> {
                    String msg = ImageRelay.resetServerDefaults();
                    ctx.getSource().sendSuccess(() -> ChatPrefix.of().append(Component.literal(msg)
                            .withStyle(ChatFormatting.GREEN)), false);
                    return 1;
                })));

        node.then(Commands.literal("status").requires(op()).executes(ctx -> {
            reply(ctx.getSource(), ImageRelay.STORE == null
                    ? "未启用（检查配置或 chatimage 冲突）"
                    : ImageRelay.STORE.status());
            if (ImageRelay.HOST != null) reply(ctx.getSource(), ImageRelay.HOST.status());
            return 1;
        }));
        node.then(Commands.literal("host").requires(op())
                .then(Commands.literal("test").executes(ctx -> {
                    if (ImageRelay.HOST == null) {
                        reply(ctx.getSource(), "图床未初始化");
                        return 0;
                    }
                    reply(ctx.getSource(), "正在测试图床…");
                    ImageRelay.HOST.testUpload(msg -> reply(ctx.getSource(), msg));
                    return 1;
                })));
        node.then(Commands.literal("gc").requires(op()).executes(ctx -> {
            if (ImageRelay.STORE == null) {
                reply(ctx.getSource(), "未启用");
                return 0;
            }
            ImageRelay.STORE.gc();
            reply(ctx.getSource(), ImageRelay.STORE.status());
            return 1;
        }));
        node.then(Commands.literal("reload").requires(op()).executes(ctx -> {
            reply(ctx.getSource(), ImageRelay.reloadConfig());
            return 1;
        }));
        node.then(Commands.literal("pin").requires(op())
                .then(Commands.argument("url", StringArgumentType.greedyString())
                        .executes(ctx -> {
                            String url = StringArgumentType.getString(ctx, "url");
                            boolean ok = ImageRelay.pinByUrl(url);
                            reply(ctx.getSource(), ok ? "已标记为 pinned：" + url : "未找到该 url 的缓存");
                            return ok ? 1 : 0;
                        })));
        node.then(Commands.literal("selftest").requires(op()).executes(ctx -> {
            if (ImageRelay.STORE == null) {
                reply(ctx.getSource(), "未启用");
                return 0;
            }
            reply(ctx.getSource(), ImageRelay.STORE.selftest());
            return 1;
        }));
        node.then(Commands.literal("help").executes(ctx -> {
            reply(ctx.getSource(), "用法：/imagetransfer upload <path> | skin list/use | client set/list/reload | "
                    + "client RDS | key <密钥> | server set/list/reload/key list|reset/RDS | "
                    + "status | gc | pin <url> | selftest（简写 /img）");
            return 1;
        }));

        return node;
    }

    private static java.util.function.Predicate<CommandSourceStack> op() {
        return src -> src.hasPermission(2);
    }

    private static void reply(CommandSourceStack source, String text) {
        source.sendSuccess(() -> ChatPrefix.of().append(Component.literal(text)), false);
    }

    private static int showSkinPage(CommandSourceStack source, int pageNo) {
        ServerPlayer player = source.getPlayer();
        if (player == null) {
            reply(source, "该命令需要在游戏内执行");
            return 0;
        }
        if (ImageRelay.SKINS == null || !ImageRelay.SKINS.enabled()) {
            reply(source, "皮肤功能已关闭");
            return 0;
        }
        SkinStore.Page page = ImageRelay.SKINS.page(player.getUUID(), pageNo);
        source.sendSuccess(() -> ChatPrefix.of().append(Component.literal(String.format(
                "你的皮肤（第 %d/%d 页，共 %d 张）：", page.page(), page.totalPages(), page.total()))), false);
        if (page.items().isEmpty()) {
            reply(source, "还没有上传过皮肤");
            return 0;
        }
        SimpleDateFormat fmt = new SimpleDateFormat("yyyy-MM-dd");
        for (SkinStore.Entry entry : page.items()) {
            String token = ImageRelay.SKINS.newToken(player.getUUID(), entry);
            MutableComponent line = ChatPrefix.of()
                    .append(Ui.withHoverText(Component.literal(shortName(entry.displayName())), entry.displayName()));
            line.append(Component.literal(" "));
            line.append(button("[使用classic皮肤]", ChatFormatting.GOLD,
                    "/imagetransfer skin use " + token + " classic", "点击切换皮肤（宽臂 Steve）"));
            line.append(Component.literal(" "));
            line.append(button("[使用slim皮肤]", ChatFormatting.AQUA,
                    "/imagetransfer skin use " + token + " slim", "点击切换皮肤（细臂 Alex）"));
            line.append(Component.literal(" "));
            line.append(Component.literal(fmt.format(new Date(entry.uploadedAt())))
                    .withStyle(ChatFormatting.GRAY));
            source.sendSuccess(() -> line, false);
        }
        MutableComponent footer = ChatPrefix.of();
        if (page.page() > 1) {
            footer.append(button("[上一页]", ChatFormatting.AQUA,
                    "/imagetransfer skin list " + (page.page() - 1), "上一页"));
        } else {
            footer.append(Component.literal("[上一页]").withStyle(ChatFormatting.GRAY));
        }
        footer.append(Component.literal(" 第 " + page.page() + "/" + page.totalPages() + " 页 ")
                .withStyle(ChatFormatting.GRAY));
        if (page.page() < page.totalPages()) {
            footer.append(button("[下一页]", ChatFormatting.AQUA,
                    "/imagetransfer skin list " + (page.page() + 1), "下一页"));
        } else {
            footer.append(Component.literal("[下一页]").withStyle(ChatFormatting.GRAY));
        }
        source.sendSuccess(() -> footer, false);
        return 1;
    }

    private static int useSkin(CommandSourceStack source, String token, String model) {
        ServerPlayer player = source.getPlayer();
        if (player == null) {
            reply(source, "该命令需要在游戏内执行");
            return 0;
        }
        if (ImageRelay.SKINS == null || !ImageRelay.SKINS.enabled()) {
            reply(source, "皮肤功能已关闭");
            return 0;
        }
        boolean slim;
        if ("slim".equalsIgnoreCase(model)) {
            slim = true;
        } else if ("classic".equalsIgnoreCase(model)) {
            slim = false;
        } else {
            reply(source, "模型只能是 classic 或 slim");
            return 0;
        }
        Path file = ImageRelay.SKINS.resolveToken(token, player.getUUID());
        if (file == null) {
            reply(source, "该皮肤链接已失效，请重新上传");
            return 0;
        }
        if (!SkinTailor.available()) {
            reply(source, "服务器未安装 FabricTailor");
            return 0;
        }
        if (!SkinTailor.apply(player, file, slim)) {
            player.sendSystemMessage(ChatPrefix.of().append(
                    Component.literal("切换皮肤失败，请查看服务器日志")
                            .withStyle(ChatFormatting.RED)));
            return 0;
        }
        return 1;
    }

    /** 列表显示名：去掉扩展名（否则会被 ChatImage 当图片路径解析），过长时中间省略。 */
    private static String shortName(String name) {
        if (name == null) return "skin";
        String s = name;
        String lower = s.toLowerCase(java.util.Locale.ROOT);
        for (String ext : new String[]{".png", ".jpg", ".jpeg", ".gif", ".webp", ".bmp"}) {
            if (lower.endsWith(ext)) {
                s = s.substring(0, s.length() - ext.length());
                break;
            }
        }
        if (s.isEmpty()) s = "skin";
        if (s.length() <= 32) return s;
        return s.substring(0, 14) + "…" + s.substring(s.length() - 16);
    }

    private static MutableComponent button(String label, ChatFormatting color,
                                           String command, String hover) {
        return Ui.runCommandButton(label, color, command, hover);
    }
}
