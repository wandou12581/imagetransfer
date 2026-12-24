package com.imagerelay.host;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import com.google.gson.reflect.TypeToken;
import com.imagerelay.ImageRelay;

import java.io.IOException;
import java.lang.reflect.Type;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.security.SecureRandom;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/** 图床短码与媒体 id / 外链的持久映射（imagetransfer/server/host-index.json）。 */
public final class HostIndex {

    public static final class Entry {
        public String shortCode;
        public String mediaId;
        public String previewUrl;
        public String originalUrl;
        public long createdAt;

        public Entry() {
        }

        Entry(String shortCode, String mediaId, long createdAt) {
            this.shortCode = shortCode;
            this.mediaId = mediaId;
            this.createdAt = createdAt;
        }

        Entry copy() {
            Entry e = new Entry();
            e.shortCode = shortCode;
            e.mediaId = mediaId;
            e.previewUrl = previewUrl;
            e.originalUrl = originalUrl;
            e.createdAt = createdAt;
            return e;
        }
    }

    private static final Gson GSON = new GsonBuilder().setPrettyPrinting().create();
    private static final Type MAP_TYPE = new TypeToken<LinkedHashMap<String, Entry>>() {
    }.getType();
    private static final char[] CODE_CHARS = "abcdefghijklmnopqrstuvwxyz0123456789".toCharArray();

    private final Path file;
    private final SecureRandom random = new SecureRandom();
    private final Map<String, Entry> byCode = new LinkedHashMap<>();
    private final Map<String, String> codeByMedia = new HashMap<>();

    public HostIndex(Path file) {
        this.file = file;
        load();
    }

    private synchronized void load() {
        if (!Files.exists(file)) return;
        try {
            String json = Files.readString(file, StandardCharsets.UTF_8);
            LinkedHashMap<String, Entry> loaded = GSON.fromJson(json, MAP_TYPE);
            if (loaded == null) return;
            for (Map.Entry<String, Entry> e : loaded.entrySet()) {
                Entry v = e.getValue();
                if (v == null || v.shortCode == null || v.mediaId == null) continue;
                byCode.put(v.shortCode, v);
                codeByMedia.put(v.mediaId, v.shortCode);
            }
        } catch (Exception e) {
            ImageRelay.LOGGER.warn("[ImageTransfer] 读取图床映射失败: {}", e.getMessage());
        }
    }

    private synchronized void save() {
        try {
            Path parent = file.getParent();
            if (parent != null) Files.createDirectories(parent);
            Path tmp = file.resolveSibling(file.getFileName() + ".tmp");
            Files.writeString(tmp, GSON.toJson(byCode, MAP_TYPE), StandardCharsets.UTF_8);
            try {
                Files.move(tmp, file, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
            } catch (IOException atomicFailed) {
                Files.move(tmp, file, StandardCopyOption.REPLACE_EXISTING);
            }
        } catch (IOException e) {
            ImageRelay.LOGGER.warn("[ImageTransfer] 写入图床映射失败: {}", e.getMessage());
        }
    }

    public synchronized Entry getOrCreate(String mediaId) {
        String existingCode = codeByMedia.get(mediaId);
        if (existingCode != null) {
            Entry existing = byCode.get(existingCode);
            if (existing != null) return existing;
        }
        String code;
        do {
            code = randomCode(8);
        } while (byCode.containsKey(code));
        Entry entry = new Entry(code, mediaId, System.currentTimeMillis());
        byCode.put(code, entry);
        codeByMedia.put(mediaId, code);
        save();
        return entry;
    }

    public synchronized Entry find(String mediaId) {
        String code = codeByMedia.get(mediaId);
        if (code == null) return null;
        Entry e = byCode.get(code);
        return e == null ? null : e.copy();
    }

    public synchronized Entry lookup(String shortCode) {
        if (shortCode == null) return null;
        Entry e = byCode.get(shortCode);
        return e == null ? null : e.copy();
    }

    public synchronized void setPreview(String mediaId, String url) {
        Entry e = getOrCreate(mediaId);
        e.previewUrl = url;
        save();
    }

    public synchronized void setOriginal(String mediaId, String url) {
        Entry e = getOrCreate(mediaId);
        e.originalUrl = url;
        save();
    }

    public synchronized void prune(long now, int retentionDays) {
        if (retentionDays <= 0) return;
        long cutoff = now - retentionDays * 24L * 3600L * 1000L;
        boolean changed = false;
        List<String> remove = new ArrayList<>();
        for (Map.Entry<String, Entry> e : byCode.entrySet()) {
            if (e.getValue().createdAt > 0 && e.getValue().createdAt < cutoff) remove.add(e.getKey());
        }
        for (String code : remove) {
            Entry e = byCode.remove(code);
            if (e != null) {
                codeByMedia.remove(e.mediaId, code);
                changed = true;
            }
        }
        if (changed) save();
    }

    public synchronized int size() {
        return byCode.size();
    }

    private String randomCode(int len) {
        StringBuilder sb = new StringBuilder(len);
        for (int i = 0; i < len; i++) {
            sb.append(CODE_CHARS[random.nextInt(CODE_CHARS.length)]);
        }
        return sb.toString();
    }
}
