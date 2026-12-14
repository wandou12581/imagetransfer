package com.imagerelay;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Comparator;

/**
 * 统一目录布局（小写，兼容 Linux 大小写敏感）：
 *
 * <pre>
 * &lt;game dir&gt;/imagetransfer/server/media   服务端内容库
 * &lt;game dir&gt;/imagetransfer/server/relay   旧 ChatImage 兼容中转
 * &lt;game dir&gt;/imagetransfer/client/cache   客户端磁盘缓存
 * </pre>
 */
public final class Paths {

    public static final String ROOT = "imagetransfer";

    private Paths() {
    }

    public static Path root(Path gameDir) {
        return gameDir.resolve(ROOT);
    }

    public static Path serverRoot(Path gameDir) {
        return root(gameDir).resolve("server");
    }

    public static Path media(Path gameDir) {
        return serverRoot(gameDir).resolve("media");
    }

    public static Path skin(Path gameDir) {
        return serverRoot(gameDir).resolve("skin");
    }

    public static Path relay(Path gameDir) {
        return serverRoot(gameDir).resolve("relay");
    }

    public static Path clientCache(Path gameDir) {
        return root(gameDir).resolve("client").resolve("cache");
    }

    /** 0.4.0 → 0.4.1 的目录迁移：老的平铺目录搬到 server/ 与 client/ 下。 */
    public static void migrateLayout(Path gameDir) {
        Path root = root(gameDir);
        migrateIfNeeded(gameDir.resolve("image-relay"), serverRoot(gameDir).resolve("relay"));
        migrateIfNeeded(gameDir.resolve("image-relay-media"), serverRoot(gameDir).resolve("media"));
        migrateIfNeeded(gameDir.resolve("image-cache"), clientCache(gameDir));
        // 0.4.0 的平铺布局
        migrateIfNeeded(root.resolve("media"), serverRoot(gameDir).resolve("media"));
        migrateIfNeeded(root.resolve("relay"), serverRoot(gameDir).resolve("relay"));
        migrateIfNeeded(root.resolve("cache"), clientCache(gameDir));
    }

    /**
     * 旧目录迁移：新目录不存在且旧目录存在时，优先 move（同盘瞬时），失败则 copy 后删除旧目录。
     * 两个都存在时按“旧的是历史残留”处理，删除旧的并记日志。
     */
    public static void migrateIfNeeded(Path oldDir, Path newDir) {
        if (oldDir == null || newDir == null) return;
        if (oldDir.toAbsolutePath().normalize().equals(newDir.toAbsolutePath().normalize())) return;
        boolean oldExists = Files.isDirectory(oldDir);
        boolean newExists = Files.exists(newDir);
        if (!oldExists) return;
        try {
            if (!newExists) {
                Files.createDirectories(newDir.getParent());
                try {
                    Files.move(oldDir, newDir);
                    ImageRelay.LOGGER.info("[ImageTransfer] 已迁移目录 {} -> {}", oldDir, newDir);
                } catch (IOException moveFailed) {
                    copyTree(oldDir, newDir);
                    deleteTree(oldDir);
                    ImageRelay.LOGGER.info("[ImageTransfer] 已复制迁移目录 {} -> {}", oldDir, newDir);
                }
            } else {
                deleteTree(oldDir);
                ImageRelay.LOGGER.warn("[ImageTransfer] 新目录已存在，删除旧目录 {}", oldDir);
            }
        } catch (IOException e) {
            ImageRelay.LOGGER.warn("[ImageTransfer] 迁移目录失败 {}: {}", oldDir, e.getMessage());
        }
    }

    private static void copyTree(Path from, Path to) throws IOException {
        try (var walk = Files.walk(from)) {
            for (Path p : walk.toList()) {
                Path target = to.resolve(from.relativize(p).toString());
                if (Files.isDirectory(p)) {
                    Files.createDirectories(target);
                } else {
                    Files.createDirectories(target.getParent());
                    Files.copy(p, target);
                }
            }
        }
    }

    public static void deleteTree(Path dir) throws IOException {
        if (dir == null || !Files.exists(dir)) return;
        try (var walk = Files.walk(dir)) {
            for (Path p : walk.sorted(Comparator.reverseOrder()).toList()) {
                Files.deleteIfExists(p);
            }
        }
    }
}
