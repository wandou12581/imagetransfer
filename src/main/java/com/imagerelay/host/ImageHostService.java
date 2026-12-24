package com.imagerelay.host;

import com.imagerelay.ImageRelay;
import com.imagerelay.Paths;
import com.imagerelay.RelayConfig;
import com.imagerelay.net.MediaPayloads;
import net.fabricmc.fabric.api.networking.v1.ServerPlayNetworking;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerPlayer;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Base64;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.ThreadLocalRandom;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Consumer;

/** 服务端图床：接收上传后异步发布到第三方图床，并维护短码映射与回落逻辑。 */
public final class ImageHostService {

    public static final int PROTOCOL = 1;
    private static final long PENDING_TIMEOUT_MS = 5_000L;
    private static final long CIRCUIT_COOLDOWN_MS = 60_000L;
    private static final int CIRCUIT_THRESHOLD = 5;

    private static final class PendingHost {
        final ServerPlayer player;
        final UUID uploadId;
        final String mediaId;
        final String key;
        final long createdAt;

        PendingHost(ServerPlayer player, UUID uploadId, String mediaId, String key, long createdAt) {
            this.player = player;
            this.uploadId = uploadId;
            this.mediaId = mediaId;
            this.key = key;
            this.createdAt = createdAt;
        }
    }

    private interface JobCallback {
        void done(boolean ok, String url, String error);
    }

    private volatile RelayConfig cfg;
    private final Path gameDir;
    private final Path mediaDir;
    private final HostIndex index;
    private final ScheduledExecutorService exec;
    private final AtomicInteger queueSize = new AtomicInteger();
    private final Map<String, PendingHost> pending = new ConcurrentHashMap<>();
    /** 正在后台上传原图的 mediaId（供 HostLookup 告知客户端“原图稍等”）。 */
    private final Set<String> originalJobs = ConcurrentHashMap.newKeySet();
    /** 短码 → 上传者（用于私发时校验图片来源）。 */
    private final Map<String, UUID> shortOwners = new ConcurrentHashMap<>();
    private volatile MinecraftServer server;
    private volatile long circuitOpenUntil;
    private volatile int consecutiveFailures;
    private long lastErrorLogAt;
    private int suppressedErrors;
    private int errorCount;
    private int tickCounter;
    private boolean loggedOpen;

    public ImageHostService(RelayConfig cfg, Path gameDir) {
        this.cfg = cfg;
        this.gameDir = gameDir;
        this.mediaDir = Paths.media(gameDir);
        this.index = new HostIndex(Paths.serverRoot(gameDir).resolve("host-index.json"));
        this.exec = Executors.newScheduledThreadPool(2, r -> {
            Thread t = new Thread(r, "ImageHost-upload");
            t.setDaemon(true);
            return t;
        });
    }

    public void bind(MinecraftServer server) {
        this.server = server;
        logStatus();
    }

    public void setConfig(RelayConfig cfg) {
        this.cfg = cfg;
        logStatus();
    }

    public void shutdown() {
        exec.shutdownNow();
    }

    private void logStatus() {
        RelayConfig c = cfg;
        if (c == null) return;
        if (!c.imageHostEnabled) {
            ImageRelay.LOGGER.info("[ImageTransfer] 图床未启用（imageHost.enabled=false）");
            return;
        }
        String problem = c.imageHostConfigProblem();
        if (!problem.isEmpty()) {
            ImageRelay.LOGGER.warn("[ImageTransfer] 图床配置不完整（{}），图床功能停用", problem);
        } else {
            ImageRelay.LOGGER.info("[ImageTransfer] 图床已启用：requestType={}，uploadUrl={}",
                    c.imageHostRequestType, c.imageHostUploadUrl);
        }
    }

    public boolean active() {
        RelayConfig c = cfg;
        return c != null && c.imageHostActive();
    }

    private static String key(ServerPlayer player, String mediaId) {
        return player.getUUID() + "|" + mediaId;
    }

    private boolean canHost(ServerPlayer player) {
        if (player == null || !active()) return false;
        try {
            return ServerPlayNetworking.canSend(player, MediaPayloads.HostInfo.TYPE);
        } catch (Throwable t) {
            return false;
        }
    }

    /** 玩家进服/重载后发能力通告；只有注册了新载荷的客户端能收到。 */
    public void sendHello(ServerPlayer player) {
        if (player == null) return;
        try {
            if (!ServerPlayNetworking.canSend(player, MediaPayloads.HostHello.TYPE)) return;
            ServerPlayNetworking.send(player, new MediaPayloads.HostHello(PROTOCOL, active()));
        } catch (Throwable ignored) {
        }
    }

    public void broadcastHello() {
        MinecraftServer srv = server;
        if (srv == null) return;
        runOnServer(() -> {
            for (ServerPlayer p : srv.getPlayerList().getPlayers()) sendHello(p);
        });
    }

    /** 原图入库后登记；客户端随后会传预览或发 HostNoPreview。 */
    public void begin(ServerPlayer player, UUID uploadId, String mediaId) {
        if (!canHost(player) || uploadId == null || mediaId == null) return;
        pending.put(key(player, mediaId), new PendingHost(player, uploadId, mediaId,
                key(player, mediaId), System.currentTimeMillis()));
    }

    public void previewStored(ServerPlayer player, String parentId, Path previewFile, String previewFilename) {
        if (player == null || parentId == null || previewFile == null) return;
        PendingHost ph = pending.remove(key(player, parentId));
        if (ph == null) return;
        if (!active()) {
            sendRelay(ph, "host_disabled");
            return;
        }
        publishWithPreview(ph, previewFile, previewFilename);
    }

    public void previewFailed(ServerPlayer player, String parentId, String reason) {
        if (player == null || parentId == null) return;
        PendingHost ph = pending.remove(key(player, parentId));
        if (ph != null) sendRelay(ph, reason == null ? "preview_failed" : reason);
    }

    public void noPreview(ServerPlayer player, MediaPayloads.HostNoPreview msg) {
        if (player == null || msg == null) return;
        PendingHost ph = pending.remove(key(player, msg.mediaId()));
        if (ph == null) return;
        if (!ph.uploadId.equals(msg.uploadId())) {
            // uploadId 不匹配，放回等下一包
            pending.putIfAbsent(ph.key, ph);
            return;
        }
        if (!active()) {
            sendRelay(ph, "host_disabled");
            return;
        }
        publishOriginalOnly(ph);
    }

    public void lookup(ServerPlayer player, MediaPayloads.HostLookup msg) {
        if (player == null || msg == null) return;
        String sc = msg.shortCode() == null ? "" : msg.shortCode();
        if (ImageRelay.PRIVATE != null && !ImageRelay.PRIVATE.canLookup(player.getUUID(), sc)) {
            try {
                ServerPlayNetworking.send(player, new MediaPayloads.HostLookupResp(sc, "", "", "", "not_found"));
            } catch (Throwable ignored) {
            }
            return;
        }
        HostIndex.Entry e = index.lookup(sc);
        String err = "";
        if (e != null && !notBlank(e.originalUrl) && notBlank(e.previewUrl)
                && originalJobs.contains(e.mediaId)) {
            err = "original_pending";
        }
        MediaPayloads.HostLookupResp resp = e == null
                ? new MediaPayloads.HostLookupResp(sc, "", "", "", "not_found")
                : new MediaPayloads.HostLookupResp(sc, e.mediaId, e.previewUrl, e.originalUrl, err);
        try {
            ServerPlayNetworking.send(player, resp);
        } catch (Throwable ignored) {
        }
    }

    public void onPlayerQuit(UUID uuid) {
        if (uuid == null) return;
        pending.entrySet().removeIf(e -> e.getValue().player.getUUID().equals(uuid));
    }

    public void tick() {
        long now = System.currentTimeMillis();
        List<PendingHost> timedOut = new ArrayList<>();
        for (Map.Entry<String, PendingHost> e : pending.entrySet()) {
            PendingHost ph = e.getValue();
            if (now - ph.createdAt > PENDING_TIMEOUT_MS) {
                if (pending.remove(e.getKey(), ph)) timedOut.add(ph);
            }
        }
        for (PendingHost ph : timedOut) sendRelay(ph, "preview_timeout");
        if (++tickCounter % 1200 == 0) {
            RelayConfig c = cfg;
            if (c != null) index.prune(now, c.imageHostHostIndexRetentionDays);
        }
    }

    public int indexSize() {
        return index.size();
    }

    public HostIndex.Entry hostEntry(String shortCode) {
        return index.lookup(shortCode);
    }

    public UUID ownerOf(String shortCode) {
        return shortCode == null ? null : shortOwners.get(shortCode);
    }

    public String status() {
        RelayConfig c = cfg;
        if (c == null || !c.imageHostEnabled) return "图床：关闭";
        if (!c.imageHostActive()) return "图床：配置不完整（" + c.imageHostConfigProblem() + "）";
        return "图床：开启（" + c.imageHostRequestType + "，映射 " + index.size() + " 条）";
    }

    private static final byte[] TEST_PNG = Base64.getDecoder().decode(
            "iVBORw0KGgoAAAANSUhEUgAAAAEAAAABCAQAAAC1HAwCAAAAC0lEQVR42mNkYAAAAAYAAjCB0C8AAAAASUVORK5CYII=");

    /** /imagetransfer host test：用一张 1x1 测试图验证图床配置与连通性。 */
    public void testUpload(Consumer<String> callback) {
        RelayConfig c = cfg;
        if (c == null || !c.imageHostActive()) {
            String why = c == null ? "无配置" : c.imageHostConfigProblem();
            runOnServer(() -> callback.accept("图床未启用或配置不完整：" + why));
            return;
        }
        try {
            exec.submit(() -> {
                Path tmp = null;
                String msg;
                try {
                    tmp = Files.createTempFile("imagetransfer-host-test-", ".png");
                    Files.write(tmp, TEST_PNG);
                    HostHttp.Result r = HostHttp.upload(c, tmp, "imagetransfer-test.png");
                    msg = r.ok() ? "图床测试成功：" + r.url() : "图床测试失败：" + r.error();
                } catch (Throwable t) {
                    msg = "图床测试失败：" + t;
                } finally {
                    if (tmp != null) {
                        try {
                            Files.deleteIfExists(tmp);
                        } catch (Throwable ignored) {
                        }
                    }
                }
                final String out = msg;
                ImageRelay.LOGGER.info("[ImageTransfer] 图床测试：{}", out);
                runOnServer(() -> callback.accept(out));
            });
        } catch (Throwable t) {
            runOnServer(() -> callback.accept("图床测试失败：队列不可用"));
        }
    }

    // ---------------------------------------------------------------- 发布流程

    private void publishWithPreview(PendingHost ph, Path previewFile, String previewFilename) {
        HostIndex.Entry existing = index.find(ph.mediaId);
        if (existing != null && notBlank(existing.previewUrl)) {
            String code = existing.shortCode == null ? index.getOrCreate(ph.mediaId).shortCode : existing.shortCode;
            ImageRelay.LOGGER.info("[ImageTransfer] 图床复用已有预览外链 id={} 短码={}", shortId(ph.mediaId), code);
            recordOwner(code, ph);
            ensureOriginal(ph, code);
            sendHostInfo(ph, MediaPayloads.HostInfo.MODE_HOST, code, existing.previewUrl, "");
            return;
        }
        submitJob(previewFile, previewFilename, "预览", ph.mediaId, (ok, url, err) -> {
            if (ok) {
                index.setPreview(ph.mediaId, url);
                HostIndex.Entry e = index.getOrCreate(ph.mediaId);
                String code = e.shortCode;
                recordOwner(code, ph);
                ImageRelay.LOGGER.info("[ImageTransfer] 图床预览发布成功 id={} 短码={}", shortId(ph.mediaId), code);
                ensureOriginal(ph, code);
                sendHostInfo(ph, MediaPayloads.HostInfo.MODE_HOST, code, url, "");
            } else {
                logError("图床上传失败（预览）id=" + shortId(ph.mediaId) + "：" + err + "；已改用服务端中继");
                sendHostInfo(ph, MediaPayloads.HostInfo.MODE_RELAY, "", "", err);
            }
        });
    }

    private void publishOriginalOnly(PendingHost ph) {
        HostIndex.Entry existing = index.find(ph.mediaId);
        if (existing != null && notBlank(existing.originalUrl)) {
            String code = existing.shortCode == null ? index.getOrCreate(ph.mediaId).shortCode : existing.shortCode;
            ImageRelay.LOGGER.info("[ImageTransfer] 图床复用已有原图外链 id={} 短码={}（无预览或仅上传原图）",
                    shortId(ph.mediaId), code);
            recordOwner(code, ph);
            sendHostInfo(ph, MediaPayloads.HostInfo.MODE_HOST, code, existing.originalUrl, "");
            return;
        }
        Path original = mediaDir.resolve(ph.mediaId);
        if (!Files.isRegularFile(original)) {
            sendHostInfo(ph, MediaPayloads.HostInfo.MODE_RELAY, "", "", "local_missing");
            return;
        }
        submitJob(original, ph.mediaId, "原图", ph.mediaId, (ok, url, err) -> {
            if (ok) {
                index.setOriginal(ph.mediaId, url);
                HostIndex.Entry e = index.getOrCreate(ph.mediaId);
                recordOwner(e.shortCode, ph);
                ImageRelay.LOGGER.info("[ImageTransfer] 图床原图发布成功 id={} 短码={}（无预览）",
                        shortId(ph.mediaId), e.shortCode);
                sendHostInfo(ph, MediaPayloads.HostInfo.MODE_HOST, e.shortCode, url, "");
            } else {
                logError("图床上传失败（原图）id=" + shortId(ph.mediaId) + "：" + err + "；已改用服务端中继");
                sendHostInfo(ph, MediaPayloads.HostInfo.MODE_RELAY, "", "", err);
            }
        });
    }

    private void ensureOriginal(PendingHost ph, String shortCode) {
        HostIndex.Entry e = index.find(ph.mediaId);
        if (e != null && notBlank(e.originalUrl)) return;
        Path original = mediaDir.resolve(ph.mediaId);
        if (!Files.isRegularFile(original)) return;
        final String mediaId = ph.mediaId;
        originalJobs.add(mediaId);
        try {
            submitJob(original, mediaId, "原图", mediaId, (ok, url, err) -> {
                try {
                    if (ok) {
                        index.setOriginal(mediaId, url);
                        ImageRelay.LOGGER.info("[ImageTransfer] 图床原图发布成功 id={}", shortId(mediaId));
                    } else {
                        logError("图床上传失败（原图）id=" + shortId(mediaId) + "：" + err + "；[下载原图] 将使用服务端中继");
                    }
                } finally {
                    originalJobs.remove(mediaId);
                }
            });
        } catch (Throwable t) {
            originalJobs.remove(mediaId);
            throw t;
        }
    }

    private void recordOwner(String shortCode, PendingHost ph) {
        if (shortCode != null && !shortCode.isEmpty() && ph != null && ph.player != null) {
            shortOwners.put(shortCode, ph.player.getUUID());
        }
    }

    private void sendHostInfo(PendingHost ph, int mode, String shortCode, String previewUrl, String error) {
        runOnServer(() -> {
            try {
                ServerPlayNetworking.send(ph.player, new MediaPayloads.HostInfo(
                        ph.uploadId, ph.mediaId, mode, shortCode == null ? "" : shortCode,
                        previewUrl == null ? "" : previewUrl, error == null ? "" : error));
            } catch (Throwable ignored) {
            }
        });
    }

    private void sendRelay(PendingHost ph, String error) {
        sendHostInfo(ph, MediaPayloads.HostInfo.MODE_RELAY, "", "", error);
    }

    private void submitJob(Path file, String filename, String label, String mediaId, JobCallback cb) {
        RelayConfig c = cfg;
        if (c == null || !c.imageHostActive()) {
            cb.done(false, "", "host_inactive");
            return;
        }
        long now = System.currentTimeMillis();
        if (circuitOpenUntil > now) {
            cb.done(false, "", "host_unavailable");
            return;
        }
        if (queueSize.get() >= c.imageHostQueueCapacity) {
            logError("图床发布队列已满（" + c.imageHostQueueCapacity + "），id=" + shortId(mediaId) + " 改用服务端中继");
            cb.done(false, "", "queue_full");
            return;
        }
        queueSize.incrementAndGet();
        long deadline = now + Math.max(3, c.imageHostPublishTimeoutSeconds) * 1000L;
        try {
            exec.schedule(() -> attempt(c, file, filename, label, mediaId, 1, deadline, cb), 0,
                    TimeUnit.MILLISECONDS);
        } catch (Throwable t) {
            queueSize.decrementAndGet();
            cb.done(false, "", "executor_rejected");
        }
    }

    private void attempt(RelayConfig c, Path file, String filename, String label, String mediaId, int attempt,
                         long deadline, JobCallback cb) {
        RelayConfig cur = cfg;
        if (cur == null || !cur.imageHostActive()) {
            finishJob(cb, false, "", "host_inactive");
            return;
        }
        if (circuitOpenUntil > System.currentTimeMillis()) {
            finishJob(cb, false, "", "host_unavailable");
            return;
        }
        long now = System.currentTimeMillis();
        long remain = deadline - now;
        if (remain <= 200) {
            queueSize.decrementAndGet();
            cb.done(false, "", "publish_timeout");
            return;
        }
        HostHttp.Result r;
        try {
            r = HostHttp.upload(cur, file, filename, (int) Math.min(cur.imageHostTimeoutMs, remain));
        } catch (Throwable t) {
            r = HostHttp.Result.fail("exception");
        }
        if (r.ok()) {
            queueSize.decrementAndGet();
            consecutiveFailures = 0;
            if (loggedOpen) {
                loggedOpen = false;
                circuitOpenUntil = 0L;
                ImageRelay.LOGGER.info("[ImageTransfer] 图床已恢复，继续发布");
            }
            cb.done(true, r.url(), "");
            return;
        }
        int maxAttempts = Math.max(1, cur.imageHostMaxAttempts);
        if (attempt < maxAttempts && HostHttp.isRetryable(r.error())) {
            long base = Math.max(0, cur.imageHostRetryBackoffMs);
            long delay = Math.min(60_000L, base * (1L << Math.min(6, attempt - 1)));
            delay += ThreadLocalRandom.current().nextInt(120);
            if (now + delay + 500 >= deadline) {
                queueSize.decrementAndGet();
                consecutiveFailures++;
                cb.done(false, "", r.error() == null || r.error().isEmpty() ? "publish_timeout" : r.error());
                return;
            }
            try {
                exec.schedule(() -> attempt(cur, file, filename, label, mediaId, attempt + 1, deadline, cb),
                        delay, TimeUnit.MILLISECONDS);
                return;
            } catch (Throwable t) {
                r = HostHttp.Result.fail("retry_rejected");
            }
        }
        queueSize.decrementAndGet();
        consecutiveFailures++;
        if (consecutiveFailures >= CIRCUIT_THRESHOLD && !loggedOpen) {
            loggedOpen = true;
            circuitOpenUntil = System.currentTimeMillis() + CIRCUIT_COOLDOWN_MS;
            ImageRelay.LOGGER.error("[ImageTransfer] 图床连续失败，暂停发布 {} 秒：{}",
                    CIRCUIT_COOLDOWN_MS / 1000, r.error());
        }
        cb.done(false, "", r.error());
    }

    private void finishJob(JobCallback cb, boolean ok, String url, String error) {
        queueSize.decrementAndGet();
        cb.done(ok, url, error);
    }

    private static boolean notBlank(String s) {
        return s != null && !s.isBlank();
    }

    private static String shortId(String mediaId) {
        if (mediaId == null) return "";
        int dot = mediaId.indexOf('.');
        String h = dot > 0 ? mediaId.substring(0, dot) : mediaId;
        return h.length() > 8 ? h.substring(0, 8) : h;
    }

    private synchronized void logError(String msg) {
        long now = System.currentTimeMillis();
        if (now - lastErrorLogAt < 5_000L) {
            errorCount++;
            suppressedErrors++;
            return;
        }
        int sup = suppressedErrors;
        suppressedErrors = 0;
        lastErrorLogAt = now;
        errorCount++;
        ImageRelay.LOGGER.error("[ImageTransfer] {}{}", msg,
                sup > 0 ? "（期间另有 " + sup + " 次图床失败）" : "");
    }

    private void runOnServer(Runnable task) {
        MinecraftServer srv = server;
        if (srv == null) return;
        if (srv.isSameThread()) {
            task.run();
        } else {
            srv.execute(task);
        }
    }
}
