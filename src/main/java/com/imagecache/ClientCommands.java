package com.imagecache;

import com.imagerelay.net.MediaIds;
import com.mojang.brigadier.CommandDispatcher;
import com.mojang.brigadier.arguments.StringArgumentType;
import net.fabricmc.fabric.api.client.command.v2.ClientCommandManager;
import net.fabricmc.fabric.api.client.command.v2.FabricClientCommandSource;

import java.nio.file.Path;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import java.util.function.Consumer;

/**
 * 文本模式的按钮命令：/it accept|full|reject {@code <id> <token>}。
 * 状态在下载成功后才落定；失败保持 PENDING，可重试（1.5 秒冷却）。
 */
public final class ClientCommands {

    private static final Map<String, Long> LAST_FAIL = new ConcurrentHashMap<>();
    private static final long RETRY_COOLDOWN_MS = 1500L;
    /** 图床原图在后台上传时，[下载原图] 等它完成后优先走图床原图。 */
    private static final ScheduledExecutorService HOST_DELAY = Executors.newSingleThreadScheduledExecutor(r -> {
        Thread t = new Thread(r, "ImageHost-original-wait");
        t.setDaemon(true);
        return t;
    });
    private static final long HOST_ORIGINAL_POLL_MS = 400L;
    private static final int HOST_ORIGINAL_MAX_POLLS = 80;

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
                                        }))))
                .then(ClientCommandManager.literal("haccept")
                        .then(ClientCommandManager.argument("shortCode", StringArgumentType.word())
                                .then(ClientCommandManager.argument("token", StringArgumentType.word())
                                        .executes(ctx -> {
                                            hostAccept(StringArgumentType.getString(ctx, "shortCode"),
                                                    StringArgumentType.getString(ctx, "token"));
                                            return 1;
                                        }))))
                .then(ClientCommandManager.literal("hfull")
                        .then(ClientCommandManager.argument("shortCode", StringArgumentType.word())
                                .then(ClientCommandManager.argument("token", StringArgumentType.word())
                                        .executes(ctx -> {
                                            hostFull(StringArgumentType.getString(ctx, "shortCode"),
                                                    StringArgumentType.getString(ctx, "token"));
                                            return 1;
                                        }))))
                .then(ClientCommandManager.literal("hreject")
                        .then(ClientCommandManager.argument("shortCode", StringArgumentType.word())
                                .then(ClientCommandManager.argument("token", StringArgumentType.word())
                                        .executes(ctx -> {
                                            hostReject(StringArgumentType.getString(ctx, "shortCode"),
                                                    StringArgumentType.getString(ctx, "token"));
                                            return 1;
                                        }))))
                .then(ClientCommandManager.literal("hretry")
                        .then(ClientCommandManager.argument("shortCode", StringArgumentType.word())
                                .then(ClientCommandManager.argument("token", StringArgumentType.word())
                                        .executes(ctx -> {
                                            HostChat.retryLoading(StringArgumentType.getString(ctx, "shortCode"));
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

    /** 文本模式超时自动“接收”：host 消息用短码查 mediaId 后再下载预览。 */
    public static void acceptInternalHost(String shortCode) {
        HostManager.lookup(shortCode, info -> {
            if (info == null || !info.ok()) return;
            HostManager.rememberUrls(info.mediaId, info.previewUrl, info.originalUrl);
            MediaTransfer.submit(info.mediaId, MediaIds.urlFor(info.mediaId), true, null, null);
        });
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
            if ("missing".equals(reason)) {
                // 原图不可用：回落服务端预览（存预览缓存并显示）
                MediaTransfer.submitServerPreviewSave(id, url, () -> {
                    Handled.endDownloading(token);
                    Handled.set(token, Handled.State.FULL);
                    ChatImageOriginal.showPreview(id, url, null);
                }, why -> {
                    LAST_FAIL.put(id, System.currentTimeMillis());
                    Handled.endDownloading(token);
                    TextMode.reportErrorWithRetry(id, token, describe(why), "/it dl " + id + " " + token);
                });
                return;
            }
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
            case "missing" -> "图片已丢失";
            case "timeout" -> "下载超时，可重试";
            case "disk_full" -> "磁盘空间不足，无法保存（清理后可重试）";
            case "cache_write" -> "写入缓存失败，可重试";
            case "host_timeout" -> "图床超时";
            case "host_unreachable" -> "图床无法连接";
            default -> "下载失败，可重试";
        };
    }

    private static boolean checkHostCooldown(String shortCode) {
        long now = System.currentTimeMillis();
        Long last = LAST_FAIL.get(shortCode);
        if (last != null && now - last < RETRY_COOLDOWN_MS) {
            TextMode.reportRetrySoon();
            return false;
        }
        return true;
    }

    private static void hostFailed(String shortCode, String token, String reason, String retryCmd) {
        LAST_FAIL.put(shortCode, System.currentTimeMillis());
        Handled.endDownloading(token);
        if ("missing".equals(reason)) {
            TextMode.reportHostLost(shortCode);
        } else {
            TextMode.reportErrorWithRetry(shortCode, token, describe(reason), retryCmd);
        }
    }

    private static void hostAccept(String shortCode, String token) {
        if (shortCode == null || shortCode.isEmpty()) return;
        if (Handled.state(token) != null) {
            TextMode.reportDuplicate();
            return;
        }
        if (Handled.isDownloading(token)) {
            TextMode.reportBusy();
            return;
        }
        if (!checkHostCooldown(shortCode)) return;
        TextMode.reportDownloading(shortCode, true);
        Handled.markDownloading(token);
        HostManager.lookup(shortCode, info -> {
            if (info == null || !info.ok()) {
                hostFailed(shortCode, token, "missing", "/it haccept " + shortCode + " " + token);
                return;
            }
            String id = info.mediaId;
            String url = MediaIds.urlFor(id);
            String key = url + "#preview";
            if (ImageCacheMod.CACHE != null && ImageCacheMod.CACHE.has(key)) {
                Path file = ImageCacheMod.CACHE.fileFor(key);
                if (file != null) {
                    Handled.endDownloading(token);
                    Handled.set(token, Handled.State.PREVIEW);
                    TextMode.reportSaved(id, file, true, true);
                    return;
                }
            }
            HostManager.rememberUrls(id, info.previewUrl, info.originalUrl);
            MediaTransfer.submit(id, url, true, () -> {
                Handled.endDownloading(token);
                Handled.set(token, Handled.State.PREVIEW);
            }, reason -> hostFailed(shortCode, token, reason, "/it haccept " + shortCode + " " + token));
        });
    }

    private static void hostFull(String shortCode, String token) {
        if (shortCode == null || shortCode.isEmpty()) return;
        Handled.State s = Handled.state(token);
        if (s == Handled.State.REJECTED || s == Handled.State.FULL) {
            TextMode.reportDuplicate();
            return;
        }
        if (Handled.isDownloading(token)) {
            TextMode.reportBusy();
            return;
        }
        if (!checkHostCooldown(shortCode)) return;
        TextMode.reportDownloading(shortCode, false);
        Handled.markDownloading(token);
        HostManager.lookup(shortCode, info -> {
            if (info == null || !info.ok()) {
                hostFailed(shortCode, token, "missing", "/it hfull " + shortCode + " " + token);
                return;
            }
            HostManager.rememberUrls(info.mediaId, info.previewUrl, info.originalUrl);
            if (info.originalUrl.isEmpty() && "original_pending".equals(info.error)) {
                awaitHostOriginal(shortCode, token, info.mediaId, 0);
                return;
            }
            hostFullWithMedia(shortCode, token, info.mediaId);
        });
    }

    private static void awaitHostOriginal(String shortCode, String token, String mediaId, int attempt) {
        if (!Handled.isDownloading(token)) return;
        if (attempt >= HOST_ORIGINAL_MAX_POLLS) {
            hostFullWithMedia(shortCode, token, mediaId);
            return;
        }
        try {
            HOST_DELAY.schedule(() -> {
                if (!Handled.isDownloading(token)) return;
                HostManager.lookup(shortCode, info -> {
                    if (info == null || !info.ok()) {
                        hostFailed(shortCode, token, "missing", "/it hfull " + shortCode + " " + token);
                        return;
                    }
                    HostManager.rememberUrls(info.mediaId, info.previewUrl, info.originalUrl);
                    if (!info.originalUrl.isEmpty()) {
                        hostFullWithMedia(shortCode, token, info.mediaId);
                    } else if ("original_pending".equals(info.error)) {
                        awaitHostOriginal(shortCode, token, info.mediaId, attempt + 1);
                    } else {
                        hostFullWithMedia(shortCode, token, info.mediaId);
                    }
                });
            }, HOST_ORIGINAL_POLL_MS, TimeUnit.MILLISECONDS);
        } catch (Throwable t) {
            hostFullWithMedia(shortCode, token, mediaId);
        }
    }

    private static void hostFullWithMedia(String shortCode, String token, String id) {
        if (!Handled.isDownloading(token)) return;
            String url = MediaIds.urlFor(id);
            if (ImageCacheMod.CACHE != null && ImageCacheMod.CACHE.has(url)) {
                Path file = ImageCacheMod.CACHE.fileFor(url);
                if (file != null) {
                    Handled.endDownloading(token);
                    Handled.set(token, Handled.State.FULL);
                    if (ImageCacheMod.HAS_CHATIMAGE) {
                        ChatImageOriginal.show(id, url, null);
                    } else {
                        TextMode.reportSaved(id, file, true, false);
                    }
                    return;
                }
            }
            Runnable ok = () -> {
                Handled.endDownloading(token);
                Handled.set(token, Handled.State.FULL);
                if (ImageCacheMod.HAS_CHATIMAGE) ChatImageOriginal.show(id, url, null);
            };
            Consumer<String> fail = reason -> {
                if ("missing".equals(reason)) {
                    // 图床原图与服务端原图都不可用 → 回落服务端预览
                    if (ImageCacheMod.HAS_CHATIMAGE) {
                        MediaTransfer.submitServerPreviewSave(id, url, () -> {
                            Handled.endDownloading(token);
                            Handled.set(token, Handled.State.FULL);
                            ChatImageOriginal.showPreview(id, url, null);
                        }, why -> hostFailed(shortCode, token, why,
                                "/it hfull " + shortCode + " " + token));
                    } else {
                        MediaTransfer.submitServerPreview(id, url, () -> {
                            Handled.endDownloading(token);
                            Handled.set(token, Handled.State.FULL);
                        }, why -> hostFailed(shortCode, token, why,
                                "/it hfull " + shortCode + " " + token));
                    }
                    return;
                }
                hostFailed(shortCode, token, reason, "/it hfull " + shortCode + " " + token);
            };
            if (ImageCacheMod.HAS_CHATIMAGE) {
                MediaTransfer.submitSave(id, url, ok, fail);
            } else {
                MediaTransfer.submit(id, url, false, ok, fail);
            }
    }

    private static void hostReject(String shortCode, String token) {
        if (shortCode == null || shortCode.isEmpty()) return;
        if (Handled.state(token) != null || Handled.isDownloading(token)) {
            TextMode.reportDuplicate();
            return;
        }
        Handled.set(token, Handled.State.REJECTED);
        TextMode.reportRejected(shortCode);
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
