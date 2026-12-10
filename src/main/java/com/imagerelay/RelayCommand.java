package com.imagerelay;

import com.mojang.brigadier.CommandDispatcher;
import com.mojang.brigadier.arguments.IntegerArgumentType;
import com.mojang.brigadier.arguments.StringArgumentType;
import net.minecraft.commands.CommandSourceStack;
import net.minecraft.commands.Commands;
import net.minecraft.network.chat.Component;
import com.imagerelay.net.MediaPayloads;
import net.fabricmc.fabric.api.networking.v1.ServerPlayNetworking;

/** /imagerelay status | gc | reload | pin &lt;url&gt; */
public final class RelayCommand {

    private RelayCommand() {
    }

    public static void register(CommandDispatcher<CommandSourceStack> dispatcher) {
        dispatcher.register(Commands.literal("imagerelay")
                .requires(src -> src.hasPermission(2))
                .then(Commands.literal("status").executes(ctx -> {
                    reply(ctx.getSource(), ImageRelay.STORE == null
                            ? "未启用（检查配置或 chatimage 冲突）"
                            : ImageRelay.STORE.status());
                    return 1;
                }))
                .then(Commands.literal("gc").executes(ctx -> {
                    if (ImageRelay.STORE == null) {
                        reply(ctx.getSource(), "未启用");
                        return 0;
                    }
                    ImageRelay.STORE.gc();
                    reply(ctx.getSource(), ImageRelay.STORE.status());
                    return 1;
                }))
                .then(Commands.literal("client")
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
                                                    // 游戏内执行时不回复，只保留客户端自己的“已更改为”提示
                                                    if (source.getPlayer() == null) {
                                                        reply(source, "已请求客户端修改「"
                                                                + ImageRelay.CLIENT_KEY_NAMES.getOrDefault(key, key)
                                                                + "」为 " + value);
                                                    }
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
                            // 游戏内不回复，结果由客户端自己打印；控制台/命令方块才提示
                            if (source.getPlayer() == null) {
                                reply(source, "已请求客户端列出配置");
                            }
                            return 1;
                        }))                        .then(Commands.literal("reload").executes(ctx -> {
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
                        })))
                .then(Commands.literal("server")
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
                        }))                        .then(Commands.literal("reload").executes(ctx -> {
                            reply(ctx.getSource(), ImageRelay.reloadConfig());
                            return 1;
                        })))
                .then(Commands.literal("reload").executes(ctx -> {
                    String result = ImageRelay.reloadConfig();
                    reply(ctx.getSource(), result);
                    return 1;
                }))
                .then(Commands.literal("pin")
                        .then(Commands.argument("url", StringArgumentType.greedyString())
                                .executes(ctx -> {
                                    String url = StringArgumentType.getString(ctx, "url");
                                    boolean ok = ImageRelay.pinByUrl(url);
                                    reply(ctx.getSource(), ok ? "已标记为 pinned：" + url : "未找到该 url 的缓存");
                                    return ok ? 1 : 0;
                                })))
                .then(Commands.literal("selftest").executes(ctx -> {
                    if (ImageRelay.STORE == null) {
                        reply(ctx.getSource(), "未启用");
                        return 0;
                    }
                    reply(ctx.getSource(), ImageRelay.STORE.selftest());
                    return 1;
                }))
                .then(Commands.literal("help").executes(ctx -> {
                    reply(ctx.getSource(), "用法：/imagerelay status | gc | reload | server set <key> <value> | server reload | client set <key> <value> | client reload | pin <url> | selftest");
                    return 1;
                }))
        );
    }

    private static void reply(CommandSourceStack source, String text) {
        source.sendSuccess(() -> Component.literal("[图传] " + text), false);
    }
}
