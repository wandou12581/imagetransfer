package com.imagecache;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import com.google.gson.reflect.TypeToken;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Consumer;

/**
 * 纯文件缓存（不依赖 Minecraft 类，方便单测）。
 * 键 = sha256(url)，值 = 原始图片字节；索引里只存文件相对路径与尺寸，不存 url（隐私）。
 */
public final class DiskCache {

    public static final class Entry {
        String file;
        long size;
        long createdAt;
        long lastAccess;
    }

    private static final Gson GSON_PRETTY = new GsonBuilder().setPrettyPrinting().create();

    private final Consumer<String> warn;
    private final Path root;
    private final Path dataDir;
    private final Path indexFile;
    private final Map<String, Entry> index = new HashMap<>();
    private boolean dirty;

    public DiskCache(Path root) {
        this(root, s -> {
        });
    }

    public DiskCache(Path root, Consumer<String> warn) {
        this.warn = warn;
        this.root = root;
        this.dataDir = root.resolve("data");
        this.indexFile = root.resolve("index.json");
    }

    public Path root() {
        return root;
    }

    public static String keyOf(String url) {
        try {
            MessageDigest md = MessageDigest.getInstance("SHA-256");
            byte[] d = md.digest(url.getBytes(StandardCharsets.UTF_8));
            StringBuilder sb = new StringBuilder(d.length * 2);
            for (byte b : d) {
                sb.append(Character.forDigit((b >> 4) & 0xF, 16));
                sb.append(Character.forDigit(b & 0xF, 16));
            }
            return sb.toString();
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
    }

    public void load() {
        try {
            Files.createDirectories(dataDir);
            if (Files.exists(indexFile)) {
                String json = Files.readString(indexFile, StandardCharsets.UTF_8);
                Map<String, Entry> loaded = GSON_PRETTY.fromJson(json, new TypeToken<Map<String, Entry>>() {
                }.getType());
                if (loaded != null) {
                    index.putAll(loaded);
                    index.entrySet().removeIf(e -> !Files.isRegularFile(root.resolve(e.getValue().file)));
                }
            }
            sweepOrphans();
        } catch (Exception e) {
            warn.accept("[ImageCache] 索引加载失败: " + e.getMessage());
        }
    }

    /** 启动时删掉索引里没有的文件（崩溃/异常退出留下的孤儿）。 */
    private void sweepOrphans() {
        if (!Files.isDirectory(dataDir)) return;
        java.util.Set<String> known = new java.util.HashSet<>();
        for (Entry e : index.values()) {
            known.add(root.resolve(e.file).toAbsolutePath().normalize().toString());
        }
        try (var walk = Files.walk(dataDir)) {
            walk.filter(Files::isRegularFile).forEach(p -> {
                if (!known.contains(p.toAbsolutePath().normalize().toString())) {
                    try {
                        Files.deleteIfExists(p);
                    } catch (IOException ignored) {
                    }
                }
            });
        } catch (IOException ignored) {
        }
    }

    public boolean has(String url) {
        Entry e = index.get(keyOf(url));
        if (e == null) return false;
        if (!Files.isRegularFile(root.resolve(e.file))) {
            index.remove(keyOf(url));
            dirty = true;
            return false;
        }
        return true;
    }

    /** 返回缓存文件的实际路径（存在才返回，否则 null）。 */
    public Path fileFor(String url) {
        Entry e = index.get(keyOf(url));
        if (e == null) return null;
        Path p = root.resolve(e.file);
        return Files.isRegularFile(p) ? p : null;
    }

    /** 删除某个 url 的缓存（拒收时用，保证之后“接收”会重新下载）。 */
    public void removeCached(String url) {
        String key = keyOf(url);
        Entry e = index.remove(key);
        if (e == null) return;
        try {
            Files.deleteIfExists(root.resolve(e.file));
        } catch (IOException ignored) {
        }
        dirty = true;
        save();
    }

    public byte[] read(String url) {        String key = keyOf(url);
        Entry e = index.get(key);
        if (e == null) return null;
        Path p = root.resolve(e.file);
        try {
            byte[] data = Files.readAllBytes(p);
            e.lastAccess = System.currentTimeMillis();
            dirty = true;
            return data;
        } catch (IOException ex) {
            index.remove(key);
            dirty = true;
            return null;
        }
    }

    /** 写入；返回是否真的落盘。 */
    public boolean write(String url, byte[] data, long maxFileBytes, long minFreeBytes) {
        if (data == null || data.length == 0) return false;
        if (data.length > maxFileBytes) return false;
        try {
            long free = Files.getFileStore(root).getUsableSpace();
            if (free < minFreeBytes) {
                warn.accept("[ImageCache] 剩余空间不足（" + (free / 1024 / 1024) + " MB），跳过缓存");
                return false;
            }
        } catch (IOException ignored) {
        }

        String key = keyOf(url);
        String ext = extensionOf(data);
        String rel = "data/" + key.substring(0, 2) + "/" + key.substring(2, 4) + "/" + key + "." + ext;
        Path target = root.resolve(rel);
        Path tmp = dataDir.resolve(key + ".tmp");
        try {
            Files.createDirectories(target.getParent());
            Files.write(tmp, data);
            Files.move(tmp, target, StandardCopyOption.REPLACE_EXISTING);
        } catch (IOException e) {
            warn.accept("[ImageCache] 写缓存失败: " + e.getMessage());
            try {
                Files.deleteIfExists(tmp);
            } catch (IOException ignored) {
            }
            return false;
        }
        Entry e = new Entry();
        e.file = rel;
        e.size = data.length;
        e.createdAt = System.currentTimeMillis();
        e.lastAccess = e.createdAt;
        index.put(key, e);
        dirty = true;
        return true;
    }

    /** 按魔数判断扩展名；识别不了就退回 bin（内容是原图，改名即可打开）。 */
    private static String extensionOf(byte[] data) {
        String ext = com.imagerelay.net.MediaIds.extensionOf(data);
        return ext == null ? "bin" : ext;
    }

    /** TTL + 配额清理，返回删除条数。 */
    public int gc(long ttlMillis, long maxBytes) {
        int removed = 0;
        long now = System.currentTimeMillis();
        List<String> expired = new ArrayList<>();
        for (Map.Entry<String, Entry> en : index.entrySet()) {
            if (en.getValue().createdAt + ttlMillis < now) expired.add(en.getKey());
        }
        for (String k : expired) {
            delete(k);
            removed++;
        }
        long total = totalBytes();
        while (total > maxBytes && !index.isEmpty()) {
            Map.Entry<String, Entry> victim = index.entrySet().stream()
                    .min(Comparator.comparingLong(en -> en.getValue().lastAccess))
                    .orElse(null);
            if (victim == null) break;
            total -= victim.getValue().size;
            delete(victim.getKey());
            removed++;
        }
        dirty = true;
        save();
        return removed;
    }

    private void delete(String key) {
        Entry e = index.remove(key);
        if (e == null) return;
        try {
            Files.deleteIfExists(root.resolve(e.file));
        } catch (IOException ignored) {
        }
    }

    public long totalBytes() {
        return index.values().stream().mapToLong(e -> e.size).sum();
    }

    public int count() {
        return index.size();
    }

    public String status() {
        return String.format("缓存 %d 张 / %s，目录 %s", index.size(), human(totalBytes()), root);
    }

    public void save() {
        if (!dirty) return;
        try {
            Files.createDirectories(root);
            Path tmp = root.resolve("index.json.tmp");
            Files.writeString(tmp, GSON_PRETTY.toJson(index), StandardCharsets.UTF_8);
            Files.move(tmp, indexFile, StandardCopyOption.REPLACE_EXISTING);
            dirty = false;
        } catch (IOException e) {
            warn.accept("[ImageCache] 索引保存失败: " + e.getMessage());
        }
    }

    static String human(long bytes) {
        if (bytes < 1024) return bytes + " B";
        double kb = bytes / 1024.0;
        if (kb < 1024) return String.format("%.1f KB", kb);
        double mb = kb / 1024.0;
        if (mb < 1024) return String.format("%.1f MB", mb);
        return String.format("%.2f GB", mb / 1024.0);
    }
}
