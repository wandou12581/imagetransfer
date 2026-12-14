package com.imagerelay;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import net.minecraft.server.level.ServerPlayer;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

/**
 * 皮肤文件存储：<game>/imagetransfer/server/skin/&lt;uuid&gt;/&lt;cleanName&gt;_&lt;hash8&gt;.png + index.json。
 * 每玩家多条，默认最多 10 条；删除一律打 WARN 日志。
 */
public final class SkinStore {

    public record Entry(String file, String displayName, String hash, long size, long uploadedAt) {
    }

    public record Page(List<Entry> items, int page, int totalPages, int total) {
    }

    private record Token(UUID owner, String file, long expiresAt) {
    }

    private static final Gson GSON = new GsonBuilder().setPrettyPrinting().create();
    private static final int PAGE_SIZE = 5;

    private final Path root;
    private volatile RelayConfig cfg;
    private final Map<UUID, List<Entry>> cache = new ConcurrentHashMap<>();
    private final Map<String, Token> tokens = new ConcurrentHashMap<>();
    private final Map<UUID, Long> lastUpload = new ConcurrentHashMap<>();
    private long lastGc;

    public SkinStore(RelayConfig cfg, Path gameDir) {
        this.cfg = cfg;
        this.root = Paths.skin(gameDir);
        try {
            Files.createDirectories(root);
        } catch (Exception e) {
            ImageRelay.LOGGER.warn("[ImageTransfer] 皮肤目录创建失败: {}", e.getMessage());
        }
    }

    public void setConfig(RelayConfig cfg) {
        this.cfg = cfg;
    }

    public boolean enabled() {
        RelayConfig c = cfg;
        return c != null && c.skinEnabled;
    }

    public Path root() {
        return root;
    }

    /** 校验并保存；返回错误文本，成功返回 null。 */
    public String save(ServerPlayer player, String name, byte[] data) {
        RelayConfig c = cfg;
        if (c == null || !c.skinEnabled) return "皮肤功能已关闭";
        if (data == null || data.length == 0) return "皮肤文件为空";
        if (data.length > c.skinMaxBytes()) {
            return "皮肤文件过大（" + (data.length / 1024) + " KB，上限 " + c.skinMaxKB + " KB）";
        }
        int[] dims = SkinPng.dims(data);
        if (dims == null || SkinPng.isAnimated(data)) {
            return "不是有效的皮肤（需要 64×64 或 128×128 的 PNG）";
        }
        UUID uuid = player.getUUID();
        long now = System.currentTimeMillis();
        Long last = lastUpload.get(uuid);
        if (last != null && c.skinUploadCooldownSeconds > 0
                && now - last < c.skinUploadCooldownSeconds * 1000L) {
            long left = (c.skinUploadCooldownSeconds * 1000L - (now - last) + 999) / 1000;
            return "上传太频繁，请 " + left + " 秒后再试";
        }

        String hash = sha256(data);
        String display = sanitize(name);
        List<Entry> entries = entries(uuid);
        for (int i = 0; i < entries.size(); i++) {
            if (entries.get(i).hash().equals(hash)) {
                Entry old = entries.get(i);
                Entry updated = new Entry(old.file(), display, hash, old.size(), now);
                entries.set(i, updated);
                persist(uuid, entries);
                lastUpload.put(uuid, now);
                return null;
            }
        }

        String base = display.toLowerCase(Locale.ROOT).endsWith(".png")
                ? display.substring(0, display.length() - 4) : display;
        if (base.isEmpty()) base = "skin";
        String file = base + "_" + hash.substring(0, 8) + ".png";
        Path dir = root.resolve(uuid.toString().replace("-", "").toLowerCase(Locale.ROOT));
        try {
            Files.createDirectories(dir);
            Files.write(dir.resolve(file), data);
        } catch (Exception e) {
            ImageRelay.LOGGER.warn("[ImageTransfer] 皮肤写盘失败 {}: {}", file, e.getMessage());
            return "皮肤保存失败：" + e.getMessage();
        }
        entries.add(new Entry(file, display, hash, data.length, now));
        trimPerPlayer(uuid, entries);
        persist(uuid, entries);
        invalidateTokens(uuid);
        lastUpload.put(uuid, now);
        gcIfDue();
        return null;
    }

    public Page page(UUID uuid, int page) {
        List<Entry> all = new ArrayList<>(entries(uuid));
        all.sort(Comparator.comparingLong(Entry::uploadedAt).reversed());
        int total = all.size();
        int totalPages = Math.max(1, (total + PAGE_SIZE - 1) / PAGE_SIZE);
        int p = Math.max(1, Math.min(page, totalPages));
        int from = Math.min((p - 1) * PAGE_SIZE, total);
        int to = Math.min(from + PAGE_SIZE, total);
        return new Page(new ArrayList<>(all.subList(from, to)), p, totalPages, total);
    }

    public String newToken(UUID uuid, Entry entry) {
        RelayConfig c = cfg;
        long expires = System.currentTimeMillis() + (c == null ? 10 : c.skinTokenMinutes) * 60_000L;
        String token = UUID.randomUUID().toString().replace("-", "");
        tokens.put(token, new Token(uuid, entry.file(), expires));
        return token;
    }

    /** 校验 token（本人、未过期、文件存在）。 */
    public Path resolveToken(String token, UUID player) {
        Token t = tokens.get(token);
        if (t == null || !t.owner().equals(player)) return null;
        if (System.currentTimeMillis() > t.expiresAt()) {
            tokens.remove(token);
            return null;
        }
        Path dir = root.resolve(player.toString().replace("-", "").toLowerCase(Locale.ROOT));
        Path file = dir.resolve(t.file());
        return Files.isRegularFile(file) ? file : null;
    }

    public void invalidateTokens(UUID uuid) {
        tokens.entrySet().removeIf(e -> e.getValue().owner().equals(uuid));
    }

    // ---------------------------------------------------------------- 清理

    public void gcIfDue() {
        if (System.currentTimeMillis() - lastGc < 300_000L) return;
        lastGc = System.currentTimeMillis();
        gc();
    }

    public void gc() {
        RelayConfig c = cfg;
        if (c == null) return;
        long gcNow = System.currentTimeMillis();
        tokens.entrySet().removeIf(e -> e.getValue().expiresAt() < gcNow);
        long totalBytes = 0;
        List<Object[]> all = new ArrayList<>(); // {uuid, dir, entry}
        try (var dirs = Files.list(root)) {
            for (Path dir : dirs.filter(Files::isDirectory).toList()) {
                UUID uuid;
                try {
                    uuid = uuidFromDir(dir);
                } catch (Exception e) {
                    continue;
                }
                List<Entry> entries = entries(uuid);
                if (c.skinTtlDays > 0) {
                    long ttl = c.skinTtlMillis();
                    long now = System.currentTimeMillis();
                    for (Entry e : new ArrayList<>(entries)) {
                        if (now - e.uploadedAt() > ttl) {
                            delete(uuid, e, "超过保留天数 " + c.skinTtlDays);
                            entries.remove(e);
                        }
                    }
                    persist(uuid, entries);
                }
                trimPerPlayer(uuid, entries);
                for (Entry e : entries) {
                    totalBytes += e.size();
                    all.add(new Object[]{uuid, dir, e});
                }
            }
        } catch (Exception e) {
            ImageRelay.LOGGER.warn("[ImageTransfer] 皮肤清理失败: {}", e.getMessage());
        }
        if (c.skinMaxTotalMB > 0) {
            long max = (long) c.skinMaxTotalMB * 1024 * 1024;
            all.sort(Comparator.comparingLong(o -> ((Entry) o[2]).uploadedAt()));
            for (Object[] o : all) {
                if (totalBytes <= max) break;
                UUID uuid = (UUID) o[0];
                Entry e = (Entry) o[2];
                delete(uuid, e, "超出总容量 " + c.skinMaxTotalMB + " MB");
                totalBytes -= e.size();
            }
        }
    }

    private void trimPerPlayer(UUID uuid, List<Entry> entries) {
        RelayConfig c = cfg;
        if (c == null) return;
        entries.sort(Comparator.comparingLong(Entry::uploadedAt));
        while (entries.size() > c.skinMaxPerPlayer) {
            Entry oldest = entries.remove(0);
            delete(uuid, oldest, "超出每人上限 " + c.skinMaxPerPlayer + " 张");
        }
    }

    private void delete(UUID uuid, Entry entry, String reason) {
        Path dir = root.resolve(uuid.toString().replace("-", "").toLowerCase(Locale.ROOT));
        try {
            Files.deleteIfExists(dir.resolve(entry.file()));
        } catch (Exception e) {
            ImageRelay.LOGGER.warn("[ImageTransfer] 删除皮肤失败 {}/{}: {}", uuid, entry.file(), e.getMessage());
        }
        long age = System.currentTimeMillis() - entry.uploadedAt();
        ImageRelay.LOGGER.warn("[ImageTransfer] 删除皮肤 {}/{}（原因：{}，大小 {} KB，已存在 {}）",
                uuid, entry.file(), reason, entry.size() / 1024, ageText(age));
    }

    private static String ageText(long ms) {
        long hours = ms / 3_600_000L;
        if (hours < 24) return hours + " 小时";
        return (hours / 24) + " 天 " + (hours % 24) + " 小时";
    }

    // ---------------------------------------------------------------- 索引

    private List<Entry> entries(UUID uuid) {
        return cache.computeIfAbsent(uuid, this::load);
    }

    private List<Entry> load(UUID uuid) {
        List<Entry> out = new ArrayList<>();
        Path dir = root.resolve(uuid.toString().replace("-", "").toLowerCase(Locale.ROOT));
        Path index = dir.resolve("index.json");
        if (!Files.isRegularFile(index)) return out;
        try {
            String text = Files.readString(index, StandardCharsets.UTF_8);
            JsonArray arr = GSON.fromJson(text, JsonArray.class);
            if (arr != null) {
                for (JsonElement el : arr) {
                    JsonObject o = el.getAsJsonObject();
                    out.add(new Entry(
                            o.get("file").getAsString(),
                            o.has("displayName") ? o.get("displayName").getAsString() : o.get("file").getAsString(),
                            o.has("hash") ? o.get("hash").getAsString() : "",
                            o.has("size") ? o.get("size").getAsLong() : 0L,
                            o.has("uploadedAt") ? o.get("uploadedAt").getAsLong() : 0L));
                }
            }
        } catch (Exception e) {
            ImageRelay.LOGGER.warn("[ImageTransfer] 皮肤索引读取失败 {}: {}", index, e.getMessage());
        }
        return out;
    }

    private void persist(UUID uuid, List<Entry> entries) {
        cache.put(uuid, entries);
        Path dir = root.resolve(uuid.toString().replace("-", "").toLowerCase(Locale.ROOT));
        JsonArray arr = new JsonArray();
        for (Entry e : entries) {
            JsonObject o = new JsonObject();
            o.addProperty("file", e.file());
            o.addProperty("displayName", e.displayName());
            o.addProperty("hash", e.hash());
            o.addProperty("size", e.size());
            o.addProperty("uploadedAt", e.uploadedAt());
            arr.add(o);
        }
        try {
            Files.createDirectories(dir);
            Files.writeString(dir.resolve("index.json"), GSON.toJson(arr), StandardCharsets.UTF_8);
        } catch (Exception e) {
            ImageRelay.LOGGER.warn("[ImageTransfer] 皮肤索引写入失败 {}: {}", dir, e.getMessage());
        }
    }

    private UUID uuidFromDir(Path dir) {
        String name = dir.getFileName().toString();
        if (name.length() == 32) {
            return new UUID(
                    Long.parseUnsignedLong(name.substring(0, 16), 16),
                    Long.parseUnsignedLong(name.substring(16, 32), 16));
        }
        throw new IllegalArgumentException("not uuid dir");
    }

    // ---------------------------------------------------------------- 工具

    public static String sanitize(String name) {
        if (name == null || name.isBlank()) return "skin.png";
        String s = name.replace('\\', '/');
        int slash = s.lastIndexOf('/');
        if (slash >= 0) s = s.substring(slash + 1);
        s = s.replaceAll("[<>:\"|?*\\p{Cntrl}]", "_").trim();
        while (s.startsWith(".") || s.startsWith(" ")) s = s.substring(1);
        while (s.endsWith(".") || s.endsWith(" ")) s = s.substring(0, s.length() - 1);
        if (s.isEmpty()) s = "skin.png";
        if (!s.toLowerCase(Locale.ROOT).endsWith(".png")) s = s + ".png";
        if (s.length() > 100) s = s.substring(0, 96) + ".png";
        String upper = s.toUpperCase(Locale.ROOT);
        if (upper.equals("CON.PNG") || upper.equals("PRN.PNG") || upper.equals("AUX.PNG")
                || upper.equals("NUL.PNG")) {
            s = "skin_" + s;
        }
        return s;
    }

    public static String sha256(byte[] data) {
        try {
            MessageDigest md = MessageDigest.getInstance("SHA-256");
            byte[] d = md.digest(data);
            StringBuilder sb = new StringBuilder(d.length * 2);
            for (byte b : d) sb.append(String.format("%02x", b));
            return sb.toString();
        } catch (Exception e) {
            return Integer.toHexString(java.util.Arrays.hashCode(data));
        }
    }
}
