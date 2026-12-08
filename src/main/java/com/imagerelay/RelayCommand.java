package com.imagerelay;

import com.mojang.brigadier.CommandDispatcher;
import com.mojang.brigadier.arguments.StringArgumentType;
import net.minecraft.commands.CommandSourceStack;
import net.minecraft.commands.Commands;
import net.minecraft.network.chat.Component;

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
                    reply(ctx.getSource(), "用法：/imagerelay status | gc | reload | pin <url> | selftest");
                    return 1;
                }))
        );
    }

    private static void reply(CommandSourceStack source, String text) {
        source.sendSuccess(() -> Component.literal("[图片缓存] " + text), false);
    }
}
