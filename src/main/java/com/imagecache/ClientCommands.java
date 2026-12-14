package com.imagecache;

import com.imagerelay.net.MediaIds;
import com.mojang.brigadier.CommandDispatcher;
import com.mojang.brigadier.arguments.StringArgumentType;
import net.fabricmc.fabric.api.client.command.v2.ClientCommandManager;
import net.fabricmc.fabric.api.client.command.v2.FabricClientCommandSource;

import java.nio.file.Path;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.Consumer;

/**
 * 文本模式的按钮命令：/it accept|full|reject {@code <id> <token>}。
 * 状态在下载成功后才落定；失败保持 PENDING，可重试（1.5 秒冷却）。
 */
public final class ClientCommands {

    private static final Map<String, Long> LAST_FAIL = new ConcurrentHashMap<>();
    private static final long RETRY_COOLDOWN_MS = 1500L;

    /** 清理过期的重试冷却记录（每 20 tick 调用一次）。 */
    public static void cleanup() {
        long now = System.currentTimeMillis();
        LAST_FAIL.entrySet().removeIf(e -> now - e.getValue() > 10_000L);
        if (LAST_FAIL.size() > 2000) LAST_FAIL.clear();
    }

    private ClientCommands() {
    }

    public static void register(CommandDispatcher<FabricClientCommandSource> dispatcher) {
        dispatcher.register(ClientCommandManager.literal("it")
                .then(ClientCommandManager.literal("accept")
                        .then(ClientCommandManager.argument("id", StringArgumentType.word())
                                .then(ClientCommandManager.argument("token", StringArgumentType.word())
                                        .executes(ctx -> {
                                            accept(StringArgumentType.getString(ctx, "id"),
                                                    StringArgumentType.getString(ctx, "token"));
                                            return 1;
                                        }))))
                .then(ClientCommandManager.literal("full")
                        .then(ClientCommandManager.argument("id", StringArgumentType.word())
                                .then(ClientCommandManager.argument("token", StringArgumentType.word())
                                        .executes(ctx -> {
                                            full(StringArgumentType.getString(ctx, "id"),
                                                    StringArgumentType.getString(ctx, "token"));
                                            return 1;
                                        }))))
                .then(ClientCommandManager.literal("dl")
                        .then(ClientCommandManager.argument("id", StringArgumentType.word())
                                .then(ClientCommandManager.argument("token", StringArgumentType.word())
                                        .executes(ctx -> {
                                            download(StringArgumentType.getString(ctx, "id"),
                                                    StringArgumentType.getString(ctx, "token"));
                                            return 1;
                                        }))))
                .then(ClientCommandManager.literal("shot").executes(ctx -> {
                    ScreenshotLink.sendLast();
                    return 1;
                }))
                .then(ClientCommandManager.literal("skin")
                        .then(ClientCommandManager.argument("token", StringArgumentType.word())
                                .executes(ctx -> {
                                    SkinPrompt.useSkin(StringArgumentType.getString(ctx, "token"));
                                    return 1;
                                })))
                .then(ClientCommandManager.literal("image")
                        .then(ClientCommandManager.argument("token", StringArgumentType.word())
                                .executes(ctx -> {
                                    SkinPrompt.useImage(StringArgumentType.getString(ctx, "token"));
                                    return 1;
                                })))
                .then(ClientCommandManager.literal("reject")
                        .then(ClientCommandManager.argument("id", StringArgumentType.word())
                                .then(ClientCommandManager.argument("token", StringArgumentType.word())
                                        .executes(ctx -> {
                                            reject(StringArgumentType.getString(ctx, "id"),
                                                    StringArgumentType.getString(ctx, "token"));
                                            return 1;
                                        })))));
    }

    private static void accept(String id, String token) {
        if (!MediaIds.isSafeId(id)) return;
        if (Handled.state(token) != null) {
            TextMode.reportDuplicate();
            return;
        }
        if (Handled.isDownloading(token)) {
            TextMode.reportBusy();
            return;
        }
        String url = MediaIds.urlFor(id);
        String previewKey = url + "#preview";
        if (ImageCacheMod.CACHE.has(previewKey)) {
            Path file = ImageCacheMod.CACHE.fileFor(previewKey);
            if (file != null) {
                Handled.set(token, Handled.State.PREVIEW);
                TextMode.reportSaved(id, file, true, true);
                return;
            }
        }
        begin(id, token, true);
    }

    /** 供超时自动接收调用：只发请求，不改状态。 */
    public static void acceptInternal(String id) {
        MediaTransfer.submit(id, MediaIds.urlFor(id), true, null, null);
    }

    private static void full(String id, String token) {
        if (!MediaIds.isSafeId(id)) return;
        Handled.State s = Handled.state(token);
        if (s == Handled.State.REJECTED || s == Handled.State.FULL) {
            TextMode.reportDuplicate();
            return;
        }
        if (Handled.isDownloading(token)) {
            TextMode.reportBusy();
            return;
        }
        String url = MediaIds.urlFor(id);
        if (ImageCacheMod.CACHE.has(url)) {
            Path file = ImageCacheMod.CACHE.fileFor(url);
            if (file != null) {
                Handled.set(token, Handled.State.FULL);
                TextMode.reportSaved(id, file, true, false);
                return;
            }
        }
        begin(id, token, false);
    }

    private static void reject(String id, String token) {
        if (!MediaIds.isSafeId(id)) return;
        if (Handled.state(token) != null || Handled.isDownloading(token)) {
            TextMode.reportDuplicate();
            return;
        }
        Handled.set(token, Handled.State.REJECTED);
        // 拒收不删缓存：缓存只由 TTL / 容量配额清理
        TextMode.reportRejected(id);
    }

    /** ChatImage 模式：只下载原图存盘（不渲染），成功/失败都有回执。 */
    static void download(String id, String token) {
        if (!MediaIds.isSafeId(id)) return;
        Handled.State s = Handled.state(token);
        if (s == Handled.State.FULL) {
            TextMode.reportDuplicate();
            return;
        }
        if (Handled.isDownloading(token)) {
            TextMode.reportBusy();
            return;
        }
        String url = MediaIds.urlFor(id);
        if (ImageCacheMod.CACHE.has(url)) {
            Path file = ImageCacheMod.CACHE.fileFor(url);
            if (file != null) {
                Handled.set(token, Handled.State.FULL);
                TextMode.reportSaved(id, file, true, false);
                return;
            }
        }
        long now = System.currentTimeMillis();
        Long last = LAST_FAIL.get(id);
        if (last != null && now - last < RETRY_COOLDOWN_MS) {
            TextMode.reportRetrySoon();
            return;
        }
        TextMode.reportDownloading(id, false);
        Handled.markDownloading(token);
        Consumer<String> fail = reason -> {
            LAST_FAIL.put(id, System.currentTimeMillis());
            Handled.endDownloading(token);
            TextMode.reportErrorWithRetry(id, token, describe(reason), "/it dl " + id + " " + token);
        };
        Runnable ok = () -> {
            Handled.endDownloading(token);
            Handled.set(token, Handled.State.FULL);
            if (ImageCacheMod.HAS_CHATIMAGE) {
                ChatImageOriginal.show(id, url, null);
            }
        };
        MediaTransfer.submitSave(id, url, ok, fail);
    }

    /** 发起下载：成功才落状态；失败可重试。 */
    private static void begin(String id, String token, boolean preview) {
        long now = System.currentTimeMillis();
        Long last = LAST_FAIL.get(id);
        if (last != null && now - last < RETRY_COOLDOWN_MS) {
            TextMode.reportRetrySoon();
            return;
        }
        TextMode.reportDownloading(id, preview);
        Handled.markDownloading(token);
        String retryCmd = preview ? "/it accept " + id + " " + token : "/it full " + id + " " + token;
        Consumer<String> fail = reason -> {
            LAST_FAIL.put(id, System.currentTimeMillis());
            Handled.endDownloading(token);
            TextMode.reportErrorWithRetry(id, token, describe(reason), retryCmd);
        };
        Runnable ok = () -> {
            Handled.endDownloading(token);
            Handled.set(token, preview ? Handled.State.PREVIEW : Handled.State.FULL);
        };
        MediaTransfer.submit(id, MediaIds.urlFor(id), preview, ok, fail);
    }

    private static String describe(String reason) {
        return switch (reason) {
            case "missing" -> "原图已丢失";
            case "timeout" -> "下载超时，可重试";
            case "disk_full" -> "磁盘空间不足，无法保存（清理后可重试）";
            case "cache_write" -> "写入缓存失败，可重试";
            default -> "下载失败，可重试";
        };
    }
    /** /imagerelay client reload：本地重载 client.conf。 */
    public static void registerReload(CommandDispatcher<FabricClientCommandSource> dispatcher) {
        dispatcher.register(ClientCommandManager.literal("imagerelay")
                .then(ClientCommandManager.literal("client")
                        .then(ClientCommandManager.literal("reload").executes(ctx -> {
                            String msg = ImageCacheMod.reloadConfig();
                            ctx.getSource().sendFeedback(ChatPrefix.of()
                    .append(net.minecraft.network.chat.Component.literal(msg)));
                            return 1;
                        }))));
    }
}
