package com.imagecache;

import com.imagerelay.net.MediaIds;
import com.imagerelay.net.MediaPayloads;
import io.github.kituin.ChatImageCode.FileImageHandler;
import net.fabricmc.fabric.api.client.networking.v1.ClientPlayNetworking;
import net.minecraft.client.Minecraft;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Deque;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.Consumer;

/**
 * 客户端媒体上传/下载状态机（协议结构参考 AtomChat，MIT）。
 * 下载：串行队列 + 按 id 合并请求 + 成功/失败回调；有图床外链时先试图床，失败回落服务端中继。
 */
public final class MediaTransfer {

    private static final Minecraft MC = Minecraft.getInstance();

    private static final Map<UUID, Consumer<String>> UPLOAD_CALLBACKS = new ConcurrentHashMap<>();
    private static final Map<UUID, Long> UPLOAD_CREATED = new ConcurrentHashMap<>();
    private static final Map<String, FetchState> FETCHES = new ConcurrentHashMap<>();

    private static final class UploadCtx {
        final UUID uploadId;
        final Consumer<UploadOutcome> callback;
        final byte[] preview;
        final String fileName;
        final boolean relayOnly;
        final boolean privateSend;

        UploadCtx(UUID uploadId, Consumer<UploadOutcome> callback, byte[] preview, String fileName,
                  boolean relayOnly, boolean privateSend) {
            this.uploadId = uploadId;
            this.callback = callback;
            this.preview = preview;
            this.fileName = fileName;
            this.relayOnly = relayOnly;
            this.privateSend = privateSend;
        }
    }

    private static final class Waiter {
        final String mediaId;
        final Consumer<UploadOutcome> callback;
        final long deadline;

        Waiter(String mediaId, Consumer<UploadOutcome> callback, long deadline) {
            this.mediaId = mediaId;
            this.callback = callback;
            this.deadline = deadline;
        }
    }

    private static final Map<UUID, UploadCtx> ORIGINALS = new ConcurrentHashMap<>();
    private static final Map<UUID, Waiter> WAITERS = new ConcurrentHashMap<>();
    private static final long HOST_WAIT_MS = 25_000L;

    private static final Deque<Req> QUEUE = new ArrayDeque<>();
    private static Req current;
    private static long currentSince;
    private static final long FETCH_TIMEOUT_MS = 30_000L;

    /** 一次下载请求（同 id+preview 会合并，多个界面/消息共用一次网络下载）。 */
    private static final class Req {
        final String id;
        final String url;
        final boolean preview;
        final boolean saveOnly;
        final List<Runnable> oks = new ArrayList<>();
        final List<Consumer<String>> fails = new ArrayList<>();
        boolean hostTried;
        boolean waitingHost;
        boolean waitingCrypto;
        boolean forceServer;
        boolean noOriginalFallback;
        boolean keyPrompted;

        Req(String id, String url, boolean preview, boolean saveOnly) {
            this.id = id;
            this.url = url;
            this.preview = preview;
            this.saveOnly = saveOnly;
        }
    }

    private MediaTransfer() {
    }

    // ---------------------------------------------------------------- 上传

    public static void upload(Path file, Consumer<UploadOutcome> callback) {
        boolean withPreview = ImageCacheMod.CONFIG == null || ImageCacheMod.CONFIG.previewEnabled;
        upload(file, withPreview, callback);
    }

    public static void upload(Path file, boolean withPreview, Consumer<UploadOutcome> callback) {
        upload(file, withPreview, false, false, callback);
    }

    /** relayOnly=true 时服务端不发布图床；privateSend=true 时存储跳过全服无模组提示。 */
    public static void upload(Path file, boolean withPreview, boolean relayOnly, boolean privateSend,
                              Consumer<UploadOutcome> callback) {
        if (ClientCrypto.isLocked()) {
            ClientCrypto.queueUpload(() -> startUpload(file, withPreview, relayOnly, privateSend, callback));
            ClientCrypto.requestKey(true, true);
            return;
        }
        // 续传调度窗口内也进同一队列，避免手动上传插队撞上服务端的 1.5 秒冷却。
        if (ClientCrypto.isUploadDrainWindow()) {
            ClientCrypto.queueUpload(() -> startUpload(file, withPreview, relayOnly, privateSend, callback));
            return;
        }
        startUpload(file, withPreview, relayOnly, privateSend, callback);
    }

    private static void startUpload(Path file, boolean withPreview, boolean relayOnly, boolean privateSend,
                                    Consumer<UploadOutcome> callback) {
        ImageCacheMod.io().submit(() -> {
            long max = (long) ImageCacheMod.CONFIG.maxFileMB * 1024 * 1024;
            try {
                long size = Files.size(file);
                if (size <= 0 || size > max) {
                    MC.execute(() -> callback.accept(UploadOutcome.fail("too_large")));
                    return;
                }
            } catch (IOException e) {
                ImageCacheMod.LOGGER.warn("[ImageCache] 读取文件失败 {}: {}", file, e.getMessage());
                MC.execute(() -> callback.accept(UploadOutcome.fail("io")));
                return;
            }
            byte[] bytes;
            try {
                bytes = Files.readAllBytes(file);
            } catch (IOException e) {
                ImageCacheMod.LOGGER.warn("[ImageCache] 读取文件失败 {}: {}", file, e.getMessage());
                MC.execute(() -> callback.accept(UploadOutcome.fail("io")));
                return;
            }
            String ext = MediaIds.extensionOf(bytes);
            if (ext == null) {
                MC.execute(() -> callback.accept(UploadOutcome.fail("not_image")));
                return;
            }
            byte[] preview = null;
            if (withPreview) {
                int minKB = ImageCacheMod.CONFIG.previewMinKB;
                if (bytes.length >= minKB * 1024L) {
                    preview = Previewer.make(bytes, ImageCacheMod.CONFIG.previewMaxEdge,
                            ImageCacheMod.CONFIG.previewQuality);
                    if (preview != null && preview.length >= bytes.length) preview = null;
                }
            }
            byte[] finalPreview = preview;
            if (finalPreview != null) {
                ImageCacheMod.LOGGER.info("[ImageCache] 已生成预览 {} KB（原图 {} KB）",
                        finalPreview.length / 1024, bytes.length / 1024);
            }
            UUID uploadId = UUID.randomUUID();
            String fileName = file.getFileName() == null ? "image" : file.getFileName().toString();
            ORIGINALS.put(uploadId, new UploadCtx(uploadId, callback, finalPreview, fileName,
                    relayOnly, privateSend));
            UPLOAD_CREATED.put(uploadId, System.currentTimeMillis());
            MC.execute(() -> sendUpload(uploadId, fileName, bytes, false, ""));
        });
    }

    private static void previewCallback(UUID previewUpload, String parentId) {
        UPLOAD_CREATED.put(previewUpload, System.currentTimeMillis());
        UPLOAD_CALLBACKS.put(previewUpload, id -> {
            if (MediaIds.isSafeId(id)) {
                ImageCacheMod.LOGGER.info("[ImageCache] 预览上传成功 {}", parentId);
            } else {
                ImageCacheMod.LOGGER.warn("[ImageCache] 预览上传失败 {}: {}", parentId, id);
            }
        });
    }

    private static void sendUpload(UUID uploadId, String name, byte[] bytes, boolean preview, String parentId) {
        try {
            if (!preview) {
                UploadCtx ctx = ORIGINALS.get(uploadId);
                boolean relayOnly = ctx != null && ctx.relayOnly;
                boolean privateSend = ctx != null && ctx.privateSend;
                ClientPlayNetworking.send(new MediaPayloads.UploadOptions(uploadId, relayOnly, privateSend));
            }
            ClientPlayNetworking.send(new MediaPayloads.UploadStart(uploadId, name, bytes.length, preview, parentId));
            for (int offset = 0; offset < bytes.length; offset += MediaIds.CHUNK_BYTES) {
                int len = Math.min(MediaIds.CHUNK_BYTES, bytes.length - offset);
                byte[] chunk = Arrays.copyOfRange(bytes, offset, offset + len);
                if (ClientCrypto.isEnabled()) {
                    chunk = ClientCrypto.encrypt("U|" + uploadId + "|" + offset, chunk);
                    if (chunk == null) throw new IllegalStateException("crypto_locked");
                }
                ClientPlayNetworking.send(new MediaPayloads.UploadChunk(uploadId, offset, chunk));
            }
            ClientPlayNetworking.send(new MediaPayloads.UploadFinish(uploadId));
        } catch (Throwable t) {
            ImageCacheMod.LOGGER.warn("[ImageCache] 上传发送失败: {}", t.toString());
            UPLOAD_CREATED.remove(uploadId);
            String why = t instanceof IllegalStateException && "crypto_locked".equals(t.getMessage())
                    ? "图传密钥已失效，请重新输入密钥" : "send_failed";
            UploadCtx ctx = ORIGINALS.remove(uploadId);
            if (ctx != null) ctx.callback.accept(UploadOutcome.fail(why));
            Consumer<String> cb = UPLOAD_CALLBACKS.remove(uploadId);
            if (cb != null) cb.accept(why);
        }
    }

    public static void onUploadResult(MediaPayloads.UploadResult result) {
        UPLOAD_CREATED.remove(result.uploadId());
        UploadCtx ctx = ORIGINALS.remove(result.uploadId());
        if (ctx != null) {
            String id = result.mediaId();
            if (id == null || id.isEmpty()) {
                String err = result.error() == null ? "" : result.error();
                if (err.contains("图传密钥已失效")) ClientCrypto.onKeyRequired("");
                ctx.callback.accept(UploadOutcome.fail(err.isEmpty() ? "error" : "error:" + err));
                return;
            }
            OwnImages.add(id);
            if (ctx.preview != null) {
                UUID previewId = UUID.randomUUID();
                previewCallback(previewId, id);
                MC.execute(() -> sendUpload(previewId, "preview", ctx.preview, true, id));
            }
            if (!ctx.relayOnly && HostManager.isActive()) {
                if (ctx.preview == null) {
                    try {
                        ClientPlayNetworking.send(new MediaPayloads.HostNoPreview(ctx.uploadId, id));
                    } catch (Throwable ignored) {
                    }
                }
                WAITERS.put(ctx.uploadId, new Waiter(id, ctx.callback,
                        System.currentTimeMillis() + HOST_WAIT_MS));
                return;
            }
            ctx.callback.accept(UploadOutcome.relay(id));
            return;
        }
        Consumer<String> cb = UPLOAD_CALLBACKS.remove(result.uploadId());
        if (cb == null) return;
        String id = result.mediaId();
        if (id == null || id.isEmpty()) {
            cb.accept("error:" + (result.error() == null ? "" : result.error()));
        } else {
            cb.accept(id);
        }
    }

    /** S2C HostInfo：上传的图床结果由服务端权威决定。 */
    public static void onHostInfo(MediaPayloads.HostInfo info) {
        if (info == null || info.uploadId() == null) return;
        Waiter w = WAITERS.remove(info.uploadId());
        if (w == null) return;
        MC.execute(() -> {
            if (info.mode() == MediaPayloads.HostInfo.MODE_HOST && MediaIds.isSafeId(info.mediaId())
                    && info.shortCode() != null && !info.shortCode().isEmpty()
                    && info.previewUrl() != null && !info.previewUrl().isEmpty()) {
                HostManager.rememberOwn(info.shortCode(), info.mediaId());
                HostManager.rememberUrls(info.mediaId(), info.previewUrl(), "");
                w.callback.accept(UploadOutcome.host(info.mediaId(), info.shortCode(), info.previewUrl()));
            } else {
                w.callback.accept(UploadOutcome.relay(w.mediaId));
            }
        });
    }

    // ---------------------------------------------------------------- 下载

    public static void fetch(String mediaId, String url) {
        submit(mediaId, url, false, null, null);
    }

    public static void fetchPreview(String mediaId, String url) {
        submit(mediaId, url, true, null, null);
    }

    /** 文本模式：带成功/失败回调。 */
    public static void submit(String id, String url, boolean preview, Runnable ok, Consumer<String> fail) {
        submit0(new Req(id, url, preview, false), ok, fail);
    }

    /** ChatImage 模式：只下载存盘，不调用 loadFile 渲染。 */
    public static void submitSave(String id, String url, Runnable ok, Consumer<String> fail) {
        submit0(new Req(id, url, false, true), ok, fail);
    }

    /** 原图缺失回落：强制从服务端拉预览，并在文本模式按预览保存（预览缓存键 url + "#preview"）。 */
    public static void submitServerPreview(String id, String url, Runnable ok, Consumer<String> fail) {
        Req req = new Req(id, url, true, false);
        req.forceServer = true;
        req.noOriginalFallback = true;
        submit0(req, ok, fail);
    }

    /** 原图缺失回落：强制从服务端拉预览并存盘（ChatImage 模式随后用 ChatImageOriginal.showPreview 显示）。 */
    public static void submitServerPreviewSave(String id, String url, Runnable ok, Consumer<String> fail) {
        Req req = new Req(id, url, true, true);
        req.forceServer = true;
        req.noOriginalFallback = true;
        submit0(req, ok, fail);
    }

    private static void submit0(Req req, Runnable ok, Consumer<String> fail) {
        if (req.id == null || req.id.isEmpty()) return;
        Req existing = find(req.id, req.preview, req.saveOnly, req.forceServer, req.noOriginalFallback);
        if (existing != null) {
            if (ok != null) existing.oks.add(ok);
            if (fail != null) existing.fails.add(fail);
            return;
        }
        if (ok != null) req.oks.add(ok);
        if (fail != null) req.fails.add(fail);
        QUEUE.addLast(req);
        trimDownloadQueue(ClientCrypto.queueMaxDownload());
        // 未解锁时每张新图片各提示一次；有图床外链、能直接走的先不提示，回落服务端时再提示。
        if (ClientCrypto.isLocked() && !req.keyPrompted && needsServerKey(req)) {
            req.keyPrompted = true;
            ClientCrypto.requestKey(false, true);
        }
        pump();
    }

    /** 静默丢掉排队中最旧的请求，保持队列长度不超过服务端下发的上限（不含正在传输的 current）。 */
    public static void trimDownloadQueue(int limit) {
        int max = Math.max(1, limit);
        while (QUEUE.size() > max) QUEUE.pollFirst();
    }

    private static boolean needsServerKey(Req req) {
        if (req.forceServer) return true;
        String hostUrl = HostManager.hostUrl(req.id, req.preview);
        return hostUrl == null || hostUrl.isEmpty();
    }

    private static Req find(String id, boolean preview, boolean saveOnly, boolean forceServer,
                            boolean noOriginalFallback) {
        if (current != null && current.id.equals(id) && current.preview == preview
                && current.saveOnly == saveOnly && current.forceServer == forceServer
                && current.noOriginalFallback == noOriginalFallback) return current;
        for (Req r : QUEUE) {
            if (r.id.equals(id) && r.preview == preview && r.saveOnly == saveOnly
                    && r.forceServer == forceServer && r.noOriginalFallback == noOriginalFallback) return r;
        }
        return null;
    }

    private static void pump() {
        if (current != null) return;
        Req req = QUEUE.pollFirst();
        if (req == null) return;
        current = req;
        currentSince = System.currentTimeMillis();
        FETCHES.put(req.id, new FetchState(req.url));
        startHostOrServer(req);
    }

    private static void startHostOrServer(Req req) {
        if (!req.hostTried && !req.forceServer) {
            String hostUrl = HostManager.hostUrl(req.id, req.preview);
            if (hostUrl != null && !hostUrl.isEmpty()) {
                req.hostTried = true;
                req.waitingHost = true;
                HostManager.httpGet(hostUrl, bytes -> MC.execute(() -> {
                    if (current != req) return;
                    req.waitingHost = false;
                    completeWithBytes(req, bytes);
                }), reason -> MC.execute(() -> {
                    if (current != req) return;
                    req.waitingHost = false;
                    sendServerRequest(req);
                }));
                return;
            }
        }
        sendServerRequest(req);
    }

    private static void sendServerRequest(Req req) {
        if (ClientCrypto.isLocked()) {
            req.waitingCrypto = true;
            req.waitingHost = false;
            FETCHES.put(req.id, new FetchState(req.url));
            currentSince = System.currentTimeMillis();
            if (!req.keyPrompted) {
                req.keyPrompted = true;
                ClientCrypto.requestKey(false, true);
            }
            return;
        }
        try {
            if (req.preview) {
                ClientPlayNetworking.send(new MediaPayloads.PreviewRequest(req.id));
            } else {
                ClientPlayNetworking.send(new MediaPayloads.Fetch(req.id));
            }
        } catch (Throwable t) {
            ImageCacheMod.LOGGER.warn("[ImageCache] 请求图片失败: {}", t.toString());
            failCurrent("send_failed");
        }
    }

    private static void finish() {
        if (current != null) FETCHES.remove(current.id);
        current = null;
        pump();
    }

    /** 每秒调用：下载卡住 / 上传等待超时时放弃并通知失败。 */
    public static void tick() {
        long now = System.currentTimeMillis();
        for (var it = UPLOAD_CREATED.entrySet().iterator(); it.hasNext(); ) {
            var e = it.next();
            if (now - e.getValue() < 60_000L) continue;
            it.remove();
            UploadCtx ctx = ORIGINALS.remove(e.getKey());
            if (ctx != null) MC.execute(() -> ctx.callback.accept(UploadOutcome.fail("timeout")));
            Consumer<String> cb = UPLOAD_CALLBACKS.remove(e.getKey());
            if (cb != null) MC.execute(() -> cb.accept("timeout"));
        }
        for (var it = WAITERS.entrySet().iterator(); it.hasNext(); ) {
            var e = it.next();
            Waiter w = e.getValue();
            if (now < w.deadline) continue;
            it.remove();
            MC.execute(() -> {
                w.callback.accept(UploadOutcome.relay(w.mediaId));
            });
        }
        if (current == null) {
            // 可恢复的 host 超时：如果 host 下载卡住，tick 里直接交给现有 30s 逻辑处理
            return;
        }
        if (current.waitingCrypto) return;
        if (now - currentSince < FETCH_TIMEOUT_MS) return;
        ImageCacheMod.LOGGER.warn("[ImageCache] 下载超时: {}", current.id);
        failCurrent("timeout");
    }

    private static void failCurrent(String reason) {
        Req req = current;
        current = null;
        if (req != null) {
            FETCHES.remove(req.id);
            for (Consumer<String> f : req.fails) {
                try {
                    f.accept(reason);
                } catch (Throwable ignored) {
                }
            }
        }
        pump();
    }

    /** 服务端在开始发送前给的元信息：用于估时。 */
    public static void onMeta(MediaPayloads.MediaMeta meta) {
        if (meta == null) return;
        if (meta.preview()) return;
        if (meta.totalBytes() <= 0 || meta.kbpsPerViewer() <= 0) return;
        double seconds = meta.totalBytes() / (meta.kbpsPerViewer() * 1000.0 / 8.0);
        if (seconds >= 3 && !ImageCacheMod.HAS_CHATIMAGE) {
            TextMode.reportEta(meta.mediaId(), meta.totalBytes(), seconds);
        }
    }

    public static void onData(MediaPayloads.Data data) {
        Req req = current;
        if (req == null || req.waitingHost || req.waitingCrypto) return;
        FetchState state = FETCHES.get(data.mediaId());
        if (state == null) return;
        byte[] chunk = data.data();
        if (ClientCrypto.isEnabled()) {
            chunk = ClientCrypto.decrypt("D|" + data.mediaId() + "|" + data.offset() + "|" + data.totalBytes(), chunk);
            if (chunk == null) {
                failCurrent("crypto_failed");
                return;
            }
        }
        if (!state.accept(data.offset(), data.totalBytes(), chunk)) {
            failCurrent("invalid");
            return;
        }
        if (!state.complete()) return;
        completeWithBytes(req, state.bytes());
    }

    private static void completeWithBytes(Req req, byte[] bytes) {
        String url = req.url;
        boolean preview = req.preview;
        boolean saveOnly = req.saveOnly;
        finish();
        if (!ImageCacheMod.HAS_CHATIMAGE || saveOnly) {
            String key = preview ? url + "#preview" : url;
            ImageCacheMod.io().submit(() -> {
                boolean stored = ImageCacheMod.CACHE.write(key, bytes,
                        (long) ImageCacheMod.CONFIG.maxFileMB * 1024 * 1024,
                        (long) ImageCacheMod.CONFIG.minFreeDiskGB * 1024 * 1024 * 1024);
                Path file = stored ? ImageCacheMod.CACHE.fileFor(key) : null;
                MC.execute(() -> {
                    if (stored && file != null) {
                        if (!ImageCacheMod.HAS_CHATIMAGE) {
                            TextMode.reportSaved(req.id, file, false, preview);
                        }
                        for (Runnable r : req.oks) {
                            try {
                                r.run();
                            } catch (Throwable ignored) {
                            }
                        }
                    } else {
                        String why = stored ? "cache_write" : "disk_full";
                        for (Consumer<String> f : req.fails) f.accept(why);
                    }
                });
            });
            return;
        }
        MC.execute(() -> {
            try {
                FileImageHandler.loadFile(bytes, url);
            } catch (Throwable t) {
                ImageCacheMod.LOGGER.warn("[ImageCache] 渲染失败 {}: {}", url, t.toString());
            }
            if (!preview) {
                ImageCacheMod.io().submit(() -> ImageCacheMod.CACHE.write(
                        url, bytes,
                        (long) ImageCacheMod.CONFIG.maxFileMB * 1024 * 1024,
                        (long) ImageCacheMod.CONFIG.minFreeDiskGB * 1024 * 1024 * 1024));
            }
            for (Runnable r : req.oks) {
                try {
                    r.run();
                } catch (Throwable ignored) {
                }
            }
        });
    }

    public static void onMissing(MediaPayloads.Missing missing) {
        Req req = current;
        if (req == null || !req.id.equals(missing.mediaId())) return;
        if (req.preview && !req.noOriginalFallback) {
            // 没有预览 → 同一个请求回落原图
            current = null;
            FETCHES.remove(req.id);
            Req fallback = new Req(req.id, req.url, false, req.saveOnly);
            fallback.oks.addAll(req.oks);
            fallback.fails.addAll(req.fails);
            QUEUE.addFirst(fallback);
            pump();
            return;
        }
        failCurrent("missing");
    }

    /** S2C KeyRequired：当前服务端下载暂停，等解锁后从头发起；不当作 missing/timeout。 */
    public static boolean onKeyRequired(MediaPayloads.KeyRequired msg) {
        if (current == null || current.waitingHost) return true;
        if (msg == null || msg.mediaId() == null || msg.mediaId().isEmpty()
                || current.id.equals(msg.mediaId())) {
            boolean ask = !current.keyPrompted;
            current.keyPrompted = true;
            current.waitingCrypto = true;
            FETCHES.put(current.id, new FetchState(current.url));
            currentSince = System.currentTimeMillis();
            return ask;
        }
        return true;
    }

    /** CryptoReset：正在走服务端的下载丢弃半包、整包等待新密钥后重排；纯图床 HTTP 下载不受影响。 */
    public static void onCryptoReset() {
        if (current == null || current.waitingHost) return;
        current.waitingCrypto = true;
        current.waitingHost = false;
        FETCHES.put(current.id, new FetchState(current.url));
        currentSince = System.currentTimeMillis();
    }

    /** 解锁 / 加密关闭后继续排队请求。 */
    public static void resumeAfterUnlock() {
        if (current != null) {
            if (current.waitingCrypto) {
                current.waitingCrypto = false;
                currentSince = System.currentTimeMillis();
                FETCHES.put(current.id, new FetchState(current.url));
                startHostOrServer(current);
            }
            return;
        }
        pump();
    }

    public static boolean hasPendingWork() {
        return current != null || !QUEUE.isEmpty();
    }

    private static final class FetchState {
        private final String url;
        private byte[] buffer;
        private int got;

        FetchState(String url) {
            this.url = url;
        }

        String url() {
            return url;
        }

        boolean accept(int offset, int totalBytes, byte[] chunk) {
            if (buffer == null) {
                int total = totalBytes;
                if (total <= 0 || total > 64 * 1024 * 1024) return false;
                buffer = new byte[total];
            }
            if (offset < 0 || chunk == null || offset + chunk.length > buffer.length) return false;
            System.arraycopy(chunk, 0, buffer, offset, chunk.length);
            got += chunk.length;
            return true;
        }

        boolean complete() {
            return buffer != null && got >= buffer.length;
        }

        byte[] bytes() {
            return buffer;
        }
    }
}
