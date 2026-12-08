package com.imagecache;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/**
 * key = value + # 注释 的扁平配置（客户端缓存）。
 */
public final class CacheConfig {

    /** 总开关。 */
    public boolean enabled = true;
    /** 只缓存「别人发来的本地图片」；http/https 一律不缓存。 */
    public boolean cacheServerImages = true;
    public boolean ignoreHttp = true;
    /** 磁盘上限，单位 GB。 */
    public int maxTotalGB = 16;
    /** 保留天数，单位 天。 */
    public int ttlDays = 30;
    /** 单张图片上限，单位 MB（超过就不缓存）。 */
    public int maxFileMB = 32;
    /** 缓存目录（相对游戏目录）。 */
    public String cachePath = "imagetransfer/cache";
    /** 磁盘剩余空间低于这个值时停止写入，单位 GB。 */
    public int minFreeDiskGB = 2;

    public long maxBytes() {
        return (long) maxTotalGB * 1024L * 1024L * 1024L;
    }

    public long ttlMillis() {
        return (long) ttlDays * 24L * 3600L * 1000L;
    }

    public static CacheConfig load(Path file) {
        CacheConfig c = new CacheConfig();
        if (Files.exists(file)) {
            try {
                for (String line : Files.readAllLines(file, StandardCharsets.UTF_8)) {
                    String s = line.trim();
                    if (s.isEmpty() || s.startsWith("#") || s.startsWith("//")) continue;
                    int eq = s.indexOf('=');
                    if (eq <= 0) continue;
                    String k = s.substring(0, eq).trim();
                    String v = s.substring(eq + 1).trim();
                    switch (k) {
                        case "enabled" -> c.enabled = bool(v, c.enabled);
                        case "cacheServerImages" -> c.cacheServerImages = bool(v, c.cacheServerImages);
                        case "ignoreHttp" -> c.ignoreHttp = bool(v, c.ignoreHttp);
                        case "maxTotalGB" -> c.maxTotalGB = integer(v, c.maxTotalGB);
                        case "ttlDays" -> c.ttlDays = integer(v, c.ttlDays);
                        case "maxFileMB" -> c.maxFileMB = integer(v, c.maxFileMB);
                        case "cachePath" -> c.cachePath = v;
                        case "minFreeDiskGB" -> c.minFreeDiskGB = integer(v, c.minFreeDiskGB);
                        default -> ImageCacheMod.LOGGER.warn("[ImageCache] 未知配置项 {} = {}", k, v);
                    }
                }
            } catch (IOException e) {
                ImageCacheMod.LOGGER.warn("[ImageCache] 读取配置失败，使用默认值: {}", e.getMessage());
            }
        }
        c.clamp();
        c.write(file);
        return c;
    }

    private void clamp() {
        maxTotalGB = Math.max(1, Math.min(4096, maxTotalGB));
        ttlDays = Math.max(1, Math.min(3650, ttlDays));
        maxFileMB = Math.max(1, Math.min(512, maxFileMB));
        minFreeDiskGB = Math.max(0, Math.min(1024, minFreeDiskGB));
    }

    public void write(Path file) {
        List<String> lines = new ArrayList<>();
        lines.add("# ============================================================");
        lines.add("#  Image Cache —— ChatImage 的客户端磁盘缓存（仅客户端）");
        lines.add("#  单位：GB = 1024^3 字节；MB = 1024*1024 字节；天 = 24 小时");
        lines.add("#  缺失的键会自动补默认值并回写");
        lines.add("# ============================================================");
        lines.add("");
        lines.add("enabled = " + enabled);
        lines.add("");
        lines.add("# 只缓存别人发来的本地图片（发送者路径在本机不存在的那些）");
        lines.add("cacheServerImages = " + cacheServerImages);
        lines.add("# http/https 图片不缓存（每个客户端本来就直接从网上下，缓存意义不大）");
        lines.add("ignoreHttp = " + ignoreHttp);
        lines.add("");
        lines.add("# 缓存目录，相对游戏目录");
        lines.add("cachePath = " + cachePath);
        lines.add("# 磁盘上限，单位 GB");
        lines.add("maxTotalGB = " + maxTotalGB);
        lines.add("# 保留天数，单位 天（到期删除）");
        lines.add("ttlDays = " + ttlDays);
        lines.add("# 单张图片上限，单位 MB");
        lines.add("maxFileMB = " + maxFileMB);
        lines.add("# 剩余空间低于此值时停止写入，单位 GB");
        lines.add("minFreeDiskGB = " + minFreeDiskGB);
        try {
            Path parent = file.getParent();
            if (parent != null) Files.createDirectories(parent);
            Files.write(file, lines, StandardCharsets.UTF_8);
        } catch (IOException e) {
            ImageCacheMod.LOGGER.warn("[ImageCache] 写配置失败: {}", e.getMessage());
        }
    }

    private static boolean bool(String v, boolean def) {
        String s = v.toLowerCase(Locale.ROOT);
        if (s.equals("true") || s.equals("yes") || s.equals("on") || s.equals("1")) return true;
        if (s.equals("false") || s.equals("no") || s.equals("off") || s.equals("0")) return false;
        return def;
    }

    private static int integer(String v, int def) {
        try {
            return Integer.parseInt(v.trim());
        } catch (NumberFormatException e) {
            return def;
        }
    }
}
