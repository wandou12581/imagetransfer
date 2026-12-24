package com.imagecache;

import com.imagerelay.net.MediaPayloads;
import net.fabricmc.fabric.api.client.networking.v1.ClientPlayNetworking;
import net.minecraft.client.Minecraft;

import java.io.InputStream;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.net.http.HttpTimeoutException;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.function.Consumer;

/** 客户端图床状态：能力、短码查询、外链下载、短码→URL 缓存。 */
public final class HostManager {

    public static final class LookupInfo {
        public final String shortCode;
        public final String mediaId;
        public final String previewUrl;
        public final String originalUrl;
        public final String error;

        LookupInfo(String shortCode, String mediaId, String previewUrl, String originalUrl, String error) {
            this.shortCode = shortCode == null ? "" : shortCode;
            this.mediaId = mediaId == null ? "" : mediaId;
            this.previewUrl = previewUrl == null ? "" : previewUrl;
            this.originalUrl = originalUrl == null ? "" : originalUrl;
            this.error = error == null ? "" : error;
        }

        public boolean ok() {
            return !mediaId.isEmpty();
        }
    }

    private static final class Urls {
        volatile String previewUrl = "";
        volatile String originalUrl = "";
    }

    private static final class PendingLookup {
        final String shortCode;
        final List<Consumer<LookupInfo>> callbacks = new ArrayList<>();
        final long deadline;

        PendingLookup(String shortCode, long deadline) {
            this.shortCode = shortCode;
            this.deadline = deadline;
        }
    }

    private static final Minecraft MC = Minecraft.getInstance();
    private static final ExecutorService HTTP = Executors.newFixedThreadPool(2, r -> {
        Thread t = new Thread(r, "ImageHost-download");
        t.setDaemon(true);
        return t;
    });
    private static final Map<String, Urls> URLS = new ConcurrentHashMap<>();
    private static final Map<String, PendingLookup> LOOKUPS = new ConcurrentHashMap<>();
    private static final Set<String> OWN = ConcurrentHashMap.newKeySet();
    private static final HttpClient CLIENT = HttpClient.newBuilder()
            .connectTimeout(Duration.ofSeconds(3))
            .followRedirects(HttpClient.Redirect.NORMAL)
            .build();

    private static volatile int protocolVersion;
    private static volatile boolean active;
    private static volatile String ownCheckHint = "";

    private HostManager() {
    }

    public static void reset() {
        protocolVersion = 0;
        active = false;
        URLS.clear();
        OWN.clear();
        for (PendingLookup p : LOOKUPS.values()) {
            for (Consumer<LookupInfo> cb : p.callbacks) {
                try {
                    cb.accept(null);
                } catch (Throwable ignored) {
                }
            }
        }
        LOOKUPS.clear();
    }

    public static boolean isActive() {
        return active && protocolVersion >= 1;
    }

    public static int protocol() {
        return protocolVersion;
    }

    public static void onHello(MediaPayloads.HostHello hello) {
        if (hello == null) return;
        protocolVersion = hello.protocolVersion();
        active = hello.active();
        ImageCacheMod.LOGGER.info("[ImageCache] 服务端图床协议 v{} active={}", protocolVersion, active);
    }

    public static void rememberOwn(String shortCode, String mediaId) {
        if (shortCode != null && !shortCode.isEmpty()) {
            OWN.add(shortCode);
            if (mediaId != null) rememberUrls(mediaId, "", "");
        }
    }

    public static boolean isOwnShortCode(String shortCode) {
        return shortCode != null && OWN.contains(shortCode);
    }

    public static void rememberUrls(String mediaId, String previewUrl, String originalUrl) {
        if (mediaId == null || mediaId.isEmpty()) return;
        Urls u = URLS.computeIfAbsent(mediaId, k -> new Urls());
        if (previewUrl != null && !previewUrl.isEmpty()) u.previewUrl = previewUrl;
        if (originalUrl != null && !originalUrl.isEmpty()) u.originalUrl = originalUrl;
    }

    /** 取该 id 对应的图床外链；preview 没有预览外链时用原图外链当缩略图。 */
    public static String hostUrl(String mediaId, boolean preview) {
        if (mediaId == null) return "";
        Urls u = URLS.get(mediaId);
        if (u == null) return "";
        if (preview) {
            if (!u.previewUrl.isEmpty()) return u.previewUrl;
            return u.originalUrl;
        }
        return u.originalUrl;
    }

    public static void lookup(String shortCode, Consumer<LookupInfo> callback) {
        if (shortCode == null || shortCode.isEmpty()) {
            if (callback != null) MC.execute(() -> callback.accept(null));
            return;
        }
        PendingLookup pending = LOOKUPS.computeIfAbsent(shortCode,
                k -> new PendingLookup(k, System.currentTimeMillis() + 10_000L));
        if (callback != null) pending.callbacks.add(callback);
        try {
            ClientPlayNetworking.send(new MediaPayloads.HostLookup(shortCode));
        } catch (Throwable t) {
            LOOKUPS.remove(shortCode);
            if (callback != null) MC.execute(() -> callback.accept(null));
        }
    }

    public static void onLookupResp(MediaPayloads.HostLookupResp resp) {
        if (resp == null) return;
        PendingLookup p = LOOKUPS.remove(resp.shortCode());
        LookupInfo info = resp.mediaId() == null || resp.mediaId().isEmpty()
                ? new LookupInfo(resp.shortCode(), "", "", "", resp.error())
                : new LookupInfo(resp.shortCode(), resp.mediaId(), resp.previewUrl(), resp.originalUrl(), resp.error());
        if (info.ok()) rememberUrls(info.mediaId, info.previewUrl, info.originalUrl);
        MC.execute(() -> {
            if (p != null) {
                for (Consumer<LookupInfo> cb : p.callbacks) {
                    try {
                        cb.accept(info);
                    } catch (Throwable ignored) {
                    }
                }
            }
        });
    }

    public static void tick() {
        long now = System.currentTimeMillis();
        for (Map.Entry<String, PendingLookup> e : LOOKUPS.entrySet()) {
            if (now > e.getValue().deadline) {
                PendingLookup p = LOOKUPS.remove(e.getKey());
                if (p != null) {
                    MC.execute(() -> {
                        for (Consumer<LookupInfo> cb : p.callbacks) {
                            try {
                                cb.accept(null);
                            } catch (Throwable ignored) {
                            }
                        }
                    });
                }
            }
        }
    }

    /** 客户端直连图床下载（后台线程，回调切主线程）。 */
    public static void httpGet(String url, Consumer<byte[]> ok, Consumer<String> fail) {
        if (url == null || url.isBlank() || !(url.startsWith("http://") || url.startsWith("https://"))) {
            if (fail != null) MC.execute(() -> fail.accept("invalid_url"));
            return;
        }
        long maxBytes = 64L * 1024 * 1024;
        if (ImageCacheMod.CONFIG != null) {
            maxBytes = Math.min(maxBytes, Math.max(1, ImageCacheMod.CONFIG.maxFileMB) * 1024L * 1024);
        }
        final long limit = maxBytes;
        HTTP.submit(() -> {
            try {
                HttpRequest req = HttpRequest.newBuilder(URI.create(url))
                        .timeout(Duration.ofSeconds(6))
                        .GET()
                        .build();
                HttpResponse<InputStream> resp = CLIENT.send(req, HttpResponse.BodyHandlers.ofInputStream());
                int status = resp.statusCode();
                if (status < 200 || status >= 300) {
                    try (InputStream ignored = resp.body()) {
                    } catch (Exception ignored) {
                    }
                    if (fail != null) MC.execute(() -> fail.accept("host_http_" + status));
                    return;
                }
                byte[] bytes;
                try (InputStream in = resp.body()) {
                    byte[] buf = new byte[16 * 1024];
                    java.io.ByteArrayOutputStream out = new java.io.ByteArrayOutputStream();
                    int n;
                    while ((n = in.read(buf)) > 0) {
                        if (out.size() + (long) n > limit) {
                            if (fail != null) MC.execute(() -> fail.accept("host_too_large"));
                            return;
                        }
                        out.write(buf, 0, n);
                    }
                    bytes = out.toByteArray();
                }
                if (bytes.length == 0) {
                    if (fail != null) MC.execute(() -> fail.accept("host_empty"));
                    return;
                }
                if (ok != null) MC.execute(() -> ok.accept(bytes));
            } catch (HttpTimeoutException e) {
                if (fail != null) MC.execute(() -> fail.accept("host_timeout"));
            } catch (Throwable t) {
                if (fail != null) MC.execute(() -> fail.accept("host_unreachable"));
            }
        });
    }

    public static String ownCheckHint() {
        return ownCheckHint;
    }
}
