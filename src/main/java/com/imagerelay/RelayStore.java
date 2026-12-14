package com.imagerelay;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import com.google.gson.reflect.TypeToken;
import net.fabricmc.fabric.api.networking.v1.ServerPlayNetworking;
import net.minecraft.ChatFormatting;
import net.minecraft.network.chat.Component;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerPlayer;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Base64;
import java.util.BitSet;
import java.util.Comparator;
import java.util.Deque;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;

/**
 * 落盘存储 + 索引 + 配额/TTL + 收块/发块。所有公开方法都在服务端主线程调用。
 */
public final class RelayStore {

    private static final Gson GSON = new Gson();
    private static final Gson GSON_PRETTY = new GsonBuilder().setPrettyPrinting().create();
    private static final long REJECT_TTL_MS = 10 * 60 * 1000L;
    private static final long UPLOAD_TTL_MS = 5 * 60 * 1000L;

    public static final class Entry {
        String file;
        long size;
        long createdAt;
        long expiresAt;
        boolean pinned;
        long lastAccess;
        String fmt;
    }

    private static final class Upload {
        String key;
        String url;
        String baseName;
        int total;
        BitSet have;
        Path dir;
        UUID sender;
        long createdAt;
        long approxBytes;
        boolean pinned;
    }

    private static final class InBlock {
        int index;
        int total;
        String url;
        String bytes;
    }

    private RelayConfig cfg;
    private final Path root;
    private final Path dataDir;
    private final Path pinnedDir;
    private final Path partsDir;
    private final Path indexFile;

    private final Map<String, Entry> index = new HashMap<>();
    private final Map<String, Upload> uploads = new LinkedHashMap<>();
    private final Map<String, Long> rejected = new HashMap<>();
    /** key -> (等待者 UUID -> 该玩家自己的 url 字符串)；回包必须用他自己那串。 */
    private final Map<String, Map<UUID, String>> waiters = new HashMap<>();
    private final Map<UUID, Deque<Long>> sendTimes = new HashMap<>();
    private final Map<UUID, Map<String, Long>> noticeCooldown = new HashMap<>();
    private final Map<String, Long> missLog = new HashMap<>();

    private final ExecutorService io = Executors.newFixedThreadPool(2, r -> {
        Thread t = new Thread(r, "ImageRelay-IO");
        t.setDaemon(true);
        return t;
    });

    private MinecraftServer server;
    private TransferManager transfers;
    private boolean dirty;
    private int ticks;

    public RelayStore(RelayConfig cfg, Path gameDir) {
        this.cfg = cfg;
        this.root = Paths.relay(gameDir);
        this.dataDir = root.resolve("data");
        this.pinnedDir = root.resolve("pinned");
        this.partsDir = root.resolve("parts");
        this.indexFile = root.resolve("index.json");
    }

    /** 跨操作系统的统一缓存键：C:\x 与 /C:/x 归一，否则发送者的键和接收者的查询键永远对不上。 */
    private static String keyOf(String url) {
        return Util.sha256Hex(Util.canonicalPathKey(url));
    }

    public void bind(MinecraftServer server, TransferManager transfers) {
        this.server = server;
        this.transfers = transfers;
        try {
            Files.createDirectories(dataDir);
            Files.createDirectories(pinnedDir);
            Files.createDirectories(partsDir);
            if (Files.exists(indexFile)) {
                String json = Files.readString(indexFile, StandardCharsets.UTF_8);
                Map<String, Entry> loaded = GSON.fromJson(json, new TypeToken<Map<String, Entry>>() {
                }.getType());
                if (loaded != null) {
                    index.putAll(loaded);
                    index.entrySet().removeIf(e -> !Files.isRegularFile(root.resolve(e.getValue().file)));
                }
            }
        } catch (Exception e) {
            ImageRelay.LOGGER.warn("[ImageRelay] 初始化存储失败: {}", e.getMessage());
        }
        ImageRelay.LOGGER.info("[ImageRelay] 存储就绪 {}，索引 {} 条", root, index.size());
    }

    public void setConfig(RelayConfig cfg) {
        this.cfg = cfg;
    }

    public Path root() {
        return root;
    }

    public boolean pinByUrl(String url) {
        if (url == null || url.isEmpty()) return false;
        Entry e = index.get(keyOf(url));
        if (e == null) return false;
        e.pinned = true;
        dirty = true;
        save();
        return true;
    }

    /** alpha 自检：走一遍「分块 → 合并 → 入库 → 索引」的落盘链路（不经过网络）。 */
    public String selftest() {
        try {
            byte[] png = Base64.getDecoder().decode(
                    "iVBORw0KGgoAAAANSUhEUgAAAAEAAAABCAYAAAAfFcSJAAAADUlEQVR42mP8z8BQDwAEhQGAhKmMIQAAAABJRU5ErkJggg==");
            String url = "C:\\selftest\\" + System.currentTimeMillis() + "_skin.png";
            String b64 = Base64.getEncoder().encodeToString(png);
            int step = Math.max(8, b64.length() / 3);
            step = step - (step % 4);
            int total = (b64.length() + step - 1) / step;

            Upload u = new Upload();
            u.key = keyOf(url);
            u.url = url;
            u.baseName = Util.baseName(url);
            u.total = total;
            u.have = new BitSet(total + 1);
            u.dir = partsDir.resolve(u.key);
            u.sender = new UUID(0L, 0L);
            u.createdAt = System.currentTimeMillis();
            u.approxBytes = png.length;
            u.pinned = isPinned(null, u.baseName);
            Files.createDirectories(u.dir);
            for (int i = 1; i <= total; i++) {
                int from = (i - 1) * step;
                int to = Math.min(b64.length(), from + step);
                Files.writeString(u.dir.resolve(String.format("%06d.b64", i)),
                        b64.substring(from, to), StandardCharsets.US_ASCII);
                u.have.set(i);
            }
            uploads.put(u.key, u);
            finish(u);
            return "已提交自检图片：" + url;
        } catch (Exception e) {
            return "自检失败: " + e;
        }
    }

    // ------------------------------------------------------------------ 收块

    public void ingest(ServerPlayer sender, String json) {
        InBlock b;
        try {
            b = GSON.fromJson(json, InBlock.class);
        } catch (Exception e) {
            return;
        }
        if (b == null || b.url == null || b.url.isEmpty() || b.bytes == null || b.bytes.isEmpty()) return;
        if (b.index < 1 || b.total < 1 || b.index > b.total) return;
        if (b.bytes.length() > 32000) return;

        String key = keyOf(b.url);
        Long rej = rejected.get(key);
        if (rej != null) {
            if (System.currentTimeMillis() < rej) return;
            rejected.remove(key);
        }

        Upload u = uploads.get(key);
        if (u == null) {
            u = start(sender, key, b);
            if (u == null) return;
        }
        if (u.total != b.total) return;
        if (u.have.get(b.index)) return;

        try {
            Files.createDirectories(u.dir);
            Files.writeString(u.dir.resolve(String.format("%06d.b64", b.index)), b.bytes, StandardCharsets.US_ASCII);
        } catch (IOException e) {
            ImageRelay.LOGGER.warn("[ImageRelay] 写分块失败 {}: {}", b.url, e.getMessage());
            dropUpload(u);
            return;
        }
        u.have.set(b.index);
        if (u.have.cardinality() == u.total) {
            finish(u);
        }
    }

    private Upload start(ServerPlayer sender, String key, InBlock b) {
        long approx = (long) b.total * Math.max(1, b.bytes.length()) * 3 / 4;
        if (approx > cfg.maxImageBytes()) {
            double mb = approx / 1024.0 / 1024.0;
            reject(sender, key, b.url, "tooLarge",
                    cfg.tooLargeMessage.replace("%size%", String.format("%.1f", mb))
                            .replace("%limit%", String.valueOf(cfg.maxImageMB)));
            return null;
        }
        if (b.total > cfg.maxChunksPerImage) {
            reject(sender, key, b.url, "tooManyChunks", cfg.tooManyChunksMessage);
            return null;
        }
        if (!rateAllowed(sender)) {
            reject(sender, key, b.url, "rate", cfg.rateLimitedMessage.replace("%sec%", "60"));
            return null;
        }
        int active = 0;
        for (Upload other : uploads.values()) {
            if (other.sender.equals(sender.getUUID())) active++;
        }
        if (active >= cfg.concurrentUploadsPerPlayer) {
            reject(sender, key, b.url, "rate", cfg.rateLimitedMessage.replace("%sec%", "10"));
            return null;
        }

        Upload u = new Upload();
        u.key = key;
        u.url = b.url;
        u.baseName = Util.baseName(b.url);
        u.total = b.total;
        u.have = new BitSet(b.total + 1);
        u.dir = partsDir.resolve(key);
        u.sender = sender.getUUID();
        u.createdAt = System.currentTimeMillis();
        u.approxBytes = approx;
        u.pinned = isPinned(sender, u.baseName);
        try {
            Files.createDirectories(u.dir);
        } catch (IOException e) {
            return null;
        }
        uploads.put(key, u);
        ImageRelay.LOGGER.info("[ImageRelay] 收到上传 {}（{} 块，约 {}）", u.url, u.total,
                Util.humanBytes(approx));
        return u;
    }

    private boolean isPinned(ServerPlayer sender, String baseName) {
        if (cfg.pinGlobs.isEmpty()) return false;
        if (cfg.pinOnlyForOps && (sender == null || !sender.hasPermissions(2))) return false;
        for (String glob : cfg.pinGlobs) {
            if (Util.globMatch(glob, baseName)) return true;
        }
        return false;
    }

    private boolean rateAllowed(ServerPlayer sender) {
        if (cfg.maxSendsPerMinute <= 0) return true;
        long now = System.currentTimeMillis();
        Deque<Long> q = sendTimes.computeIfAbsent(sender.getUUID(), k -> new ArrayDeque<>());
        while (!q.isEmpty() && now - q.peekFirst() > 60_000L) q.pollFirst();
        if (q.size() >= cfg.maxSendsPerMinute) return false;
        q.addLast(now);
        return true;
    }

    private void reject(ServerPlayer sender, String key, String url, String type, String message) {
        rejected.put(key, System.currentTimeMillis() + REJECT_TTL_MS);
        deleteDir(partsDir.resolve(key));
        if (cfg.logRejectedUploads) {
            ImageRelay.LOGGER.info("[ImageRelay] 拒收 {} ({})", url, type);
        }
        notify(sender, type, message);
    }

    // ------------------------------------------------------------------ 合并

    private void finish(Upload u) {
        uploads.remove(u.key);
        io.submit(() -> {
            Path tmp = partsDir.resolve(u.key + ".tmp");
            try {
                List<Path> parts = new ArrayList<>(u.total);
                for (int i = 1; i <= u.total; i++) {
                    parts.add(u.dir.resolve(String.format("%06d.b64", i)));
                }
                ImageMerger.Result merged = ImageMerger.merge(parts, tmp);
                String hash = merged.hash();
                long size = merged.size();
                Path target = targetPath(u, hash);
                Files.createDirectories(target.getParent());
                if (Files.exists(target)) {
                    Files.deleteIfExists(tmp);
                } else {
                    try {
                        Files.move(tmp, target, StandardCopyOption.ATOMIC_MOVE);
                    } catch (IOException ex) {
                        Files.move(tmp, target, StandardCopyOption.REPLACE_EXISTING);
                    }
                }
                long finalSize = size;
                MinecraftServer srv = server;
                if (srv != null) {
                    srv.execute(() -> finalized(u, target, finalSize));
                }
            } catch (Exception e) {
                ImageRelay.LOGGER.warn("[ImageRelay] 合并失败 {}: {}", u.url, e.toString());
                try {
                    Files.deleteIfExists(tmp);
                } catch (IOException ignored) {
                }
                MinecraftServer srv = server;
                if (srv != null) srv.execute(() -> deleteDir(u.dir));
            }
        });
    }

    private Path targetPath(Upload u, String hash) {
        if (u.pinned && cfg.pinnedUseOriginalName) {
            String safe = Util.sanitizeName(u.baseName, cfg.pinnedNameMaxLen);
            return pinnedDir.resolve(safe + "." + hash.substring(0, 8) + ".bin");
        }
        return dataDir.resolve(hash.substring(0, 2)).resolve(hash.substring(2, 4)).resolve(hash + ".bin");
    }

    private void finalized(Upload u, Path file, long size) {
        deleteDir(u.dir);
        String rel = root.relativize(file).toString().replace('\\', '/');
        Entry e = new Entry();
        e.file = rel;
        e.size = size;
        e.createdAt = System.currentTimeMillis();
        e.expiresAt = e.createdAt + cfg.ttlMillis();
        e.pinned = u.pinned;
        e.lastAccess = e.createdAt;
        e.fmt = detectFormat(file);
        index.put(u.key, e);
        dirty = true;
        save();

        Map<UUID, String> waiting = waiters.remove(u.key);
        if (waiting != null && server != null) {
            for (Map.Entry<UUID, String> w : waiting.entrySet()) {
                ServerPlayer p = server.getPlayerList().getPlayer(w.getKey());
                if (p != null) sendInfo(p, "true->" + w.getValue());
            }
        }
        ImageRelay.LOGGER.info("[ImageRelay] 入库 {} ({} / {} / {})", u.url, Util.humanBytes(size), e.fmt,
                u.pinned ? "pinned" : "normal");
    }

    // ------------------------------------------------------------------ 取图

    public void request(ServerPlayer player, String url) {
        if (url == null || url.isEmpty() || url.startsWith("true->") || url.startsWith("null->")) return;
        String key = keyOf(url);
        Long rej = rejected.get(key);
        if (rej != null && System.currentTimeMillis() < rej) {
            sendInfo(player, "null->" + url);
            return;
        }
        Entry e = index.get(key);
        if (e != null) {
            Path p = root.resolve(e.file);
            if (Files.isRegularFile(p)) {
                e.lastAccess = System.currentTimeMillis();
                dirty = true;
                if (transfers != null) transfers.enqueue(player, url, p, e.size);
                return;
            }
            index.remove(key);
            dirty = true;
        }
        long now = System.currentTimeMillis();
        Long lastMiss = missLog.get(key);
        if (lastMiss == null || now - lastMiss > 30_000L) {
            missLog.put(key, now);
            ImageRelay.LOGGER.info("[ImageRelay] 未命中 url={} key={}", url, key.substring(0, 8));
        }
        waiters.computeIfAbsent(key, k -> new HashMap<>()).put(player.getUUID(), url);
        sendInfo(player, "null->" + url);
    }

    private void sendInfo(ServerPlayer player, String message) {
        ServerPlayNetworking.send(player, new Payloads.FileInfo(message));
    }

    // ------------------------------------------------------------------ 清理

    public void tick() {
        ticks++;
        if (ticks % 100 == 0 && dirty) save();
        if (ticks % 600 == 0) gc();
    }

    public int gc() {
        long now = System.currentTimeMillis();
        int removed = 0;

        Iterator<Map.Entry<String, Entry>> it = index.entrySet().iterator();
        while (it.hasNext()) {
            Map.Entry<String, Entry> en = it.next();
            Entry e = en.getValue();
            if (!e.pinned && e.expiresAt > 0 && e.expiresAt < now) {
                it.remove();
                deleteIfUnreferenced(e.file);
                removed++;
            }
        }

        long total = totalBytes();
        while (total > cfg.maxTotalBytes() && !index.isEmpty()) {
            Map.Entry<String, Entry> victim = index.entrySet().stream()
                    .filter(en -> !en.getValue().pinned)
                    .min(Comparator.comparingLong(en -> en.getValue().lastAccess))
                    .orElse(null);
            if (victim == null) break;
            total -= victim.getValue().size;
            index.remove(victim.getKey());
            deleteIfUnreferenced(victim.getValue().file);
            removed++;
        }

        limitPinned();

        for (Iterator<Upload> ui = uploads.values().iterator(); ui.hasNext(); ) {
            Upload u = ui.next();
            if (now - u.createdAt > UPLOAD_TTL_MS) {
                deleteDir(u.dir);
                ui.remove();
            }
        }
        rejected.entrySet().removeIf(en -> en.getValue() < now);
        missLog.entrySet().removeIf(en -> en.getValue() < now - 60_000L);

        dirty = true;
        save();
        if (removed > 0) {
            ImageRelay.LOGGER.info("[ImageRelay] 清理 {} 张，当前 {} 张 / {}", removed, index.size(),
                    Util.humanBytes(totalBytes()));
        }
        return removed;
    }

    private void limitPinned() {
        long pinnedBytes = pinnedBytes();
        if (pinnedBytes <= cfg.pinMaxBytes()) return;
        List<Map.Entry<String, Entry>> pinned = index.entrySet().stream()
                .filter(en -> en.getValue().pinned)
                .sorted(Comparator.comparingLong(en -> en.getValue().createdAt))
                .toList();
        for (Map.Entry<String, Entry> en : pinned) {
            if (pinnedBytes <= cfg.pinMaxBytes()) break;
            en.getValue().pinned = false;
            pinnedBytes -= en.getValue().size;
        }
    }

    private long totalBytes() {
        return index.values().stream().mapToLong(e -> e.size).sum();
    }

    private long pinnedBytes() {
        return index.values().stream().filter(e -> e.pinned).mapToLong(e -> e.size).sum();
    }

    private void deleteIfUnreferenced(String rel) {
        for (Entry e : index.values()) {
            if (rel.equals(e.file)) return;
        }
        try {
            Files.deleteIfExists(root.resolve(rel));
        } catch (IOException ignored) {
        }
    }

    private static String detectFormat(Path file) {
        try (var in = Files.newInputStream(file)) {
            byte[] head = in.readNBytes(12);
            if (head.length >= 6 && head[0] == 'G' && head[1] == 'I' && head[2] == 'F') return "gif";
            if (head.length >= 4 && (head[0] & 0xFF) == 0x89 && head[1] == 'P' && head[2] == 'N' && head[3] == 'G') return "png";
            if (head.length >= 3 && (head[0] & 0xFF) == 0xFF && (head[1] & 0xFF) == 0xD8) return "jpg";
            if (head.length >= 4 && head[0] == 'R' && head[1] == 'I' && head[2] == 'F' && head[3] == 'F') return "webp";
            if (head.length >= 4 && head[0] == 0 && head[1] == 0 && head[2] == 1 && head[3] == 0) return "ico";
            return "bin";
        } catch (IOException e) {
            return "bin";
        }
    }

    // ------------------------------------------------------------------ 杂项

    public void save() {
        if (!dirty) return;
        try {
            Files.createDirectories(root);
            Path tmp = indexFile.resolveSibling("index.json.tmp");
            Files.writeString(tmp, GSON_PRETTY.toJson(index), StandardCharsets.UTF_8);
            try {
                Files.move(tmp, indexFile, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
            } catch (IOException ex) {
                Files.move(tmp, indexFile, StandardCopyOption.REPLACE_EXISTING);
            }
            dirty = false;
        } catch (IOException e) {
            ImageRelay.LOGGER.warn("[ImageRelay] 保存索引失败: {}", e.getMessage());
        }
    }

    public void notify(ServerPlayer player, String type, String message) {
        if (!cfg.notifySender || player == null) return;
        long now = System.currentTimeMillis();
        Map<String, Long> cd = noticeCooldown.computeIfAbsent(player.getUUID(), k -> new HashMap<>());
        Long last = cd.get(type);
        if (last != null && now - last < cfg.noticeCooldownSeconds * 1000L) return;
        cd.put(type, now);
        player.sendSystemMessage(ChatPrefix.of()
                .append(Component.literal(message).withStyle(ChatFormatting.RED)));
    }

    public void onPlayerQuit(UUID uuid) {
        sendTimes.remove(uuid);
        noticeCooldown.remove(uuid);
        for (Map<UUID, String> set : waiters.values()) set.remove(uuid);
        if (transfers != null) transfers.onPlayerQuit(uuid);
    }

    public String status() {
        return String.format(
                "启用=%s 图片=%d 占用=%s（pin %s） 上传中=%d 传输队列=%d 待取=%d 根目录=%s",
                cfg.enabled, index.size(), Util.humanBytes(totalBytes()), Util.humanBytes(pinnedBytes()),
                uploads.size(), transfers == null ? 0 : transfers.pending(), waiters.size(), root);
    }

    public void shutdown() {
        transfers = null;
        io.shutdown();
        try {
            io.awaitTermination(3, TimeUnit.SECONDS);
        } catch (InterruptedException ignored) {
        }
        dirty = true;
        save();
    }

    private void dropUpload(Upload u) {
        uploads.remove(u.key);
        deleteDir(u.dir);
        if (server != null) {
            notify(server.getPlayerList().getPlayer(u.sender), "error", "图片接收失败，请重试");
        }
    }

    private static void deleteDir(Path dir) {
        if (dir == null || !Files.exists(dir)) return;
        try (var stream = Files.walk(dir)) {
            stream.sorted(Comparator.reverseOrder()).forEach(p -> {
                try {
                    Files.deleteIfExists(p);
                } catch (IOException ignored) {
                }
            });
        } catch (IOException ignored) {
        }
    }
}
