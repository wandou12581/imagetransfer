package com.imagerelay.net;

import java.security.MessageDigest;

/**
 * 内容寻址的媒体 id（复刻自 AtomChat，MIT，见 README 署名）。
 *
 * <p>id 形如 {@code <64 位小写 hex sha256>.<ext>}，所以文件名由内容决定（天然去重），
 * 且永远不可能携带路径片段、查询串或客户端给的名字。
 */
public final class MediaIds {

    /** 单个载荷的数据块大小；远低于 1 MiB 的自定义载荷上限。 */
    public static final int CHUNK_BYTES = 24 * 1024;
    /** CICode 里表示“服务端托管媒体”的 url 前缀。 */
    public static final String PREFIX = "file:///image_relay/";
    private static final int HASH_CHARS = 64;

    private MediaIds() {
    }

    public static String extensionOf(byte[] b) {
        if (b == null || b.length < 12) {
            return null;
        }
        if (b[0] == (byte) 0x89 && b[1] == 'P' && b[2] == 'N' && b[3] == 'G') {
            return "png";
        }
        if (b[0] == (byte) 0xFF && b[1] == (byte) 0xD8 && b[2] == (byte) 0xFF) {
            return "jpg";
        }
        if (b[0] == 'G' && b[1] == 'I' && b[2] == 'F' && b[3] == '8') {
            return "gif";
        }
        if (b[0] == 'R' && b[1] == 'I' && b[2] == 'F' && b[3] == 'F'
                && b[8] == 'W' && b[9] == 'E' && b[10] == 'B' && b[11] == 'P') {
            return "webp";
        }
        if (b[0] == 'B' && b[1] == 'M') {
            return "bmp";
        }
        return null;
    }

    public static String sha256Hex(byte[] bytes) {
        try {
            byte[] hash = MessageDigest.getInstance("SHA-256").digest(bytes);
            StringBuilder sb = new StringBuilder(hash.length * 2);
            for (byte b : hash) {
                sb.append(Character.forDigit((b >> 4) & 0xF, 16));
                sb.append(Character.forDigit(b & 0xF, 16));
            }
            return sb.toString();
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
    }

    public static String idFor(byte[] content, String ext) {
        return sha256Hex(content) + "." + ext;
    }

    public static boolean isSafeId(String id) {
        if (id == null || id.length() < HASH_CHARS + 2 || id.length() > HASH_CHARS + 6) {
            return false;
        }
        if (id.charAt(HASH_CHARS) != '.') {
            return false;
        }
        for (int i = 0; i < HASH_CHARS; i++) {
            char c = id.charAt(i);
            if (!((c >= '0' && c <= '9') || (c >= 'a' && c <= 'f'))) {
                return false;
            }
        }
        String ext = id.substring(HASH_CHARS + 1);
        if (ext.isEmpty() || ext.length() > 5) {
            return false;
        }
        for (int i = 0; i < ext.length(); i++) {
            char c = ext.charAt(i);
            if (!((c >= '0' && c <= '9') || (c >= 'a' && c <= 'z'))) {
                return false;
            }
        }
        return true;
    }

    public static String urlFor(String mediaId) {
        return PREFIX + mediaId;
    }

    /** 从 {@code file:///image_relay/<id>} 里取出 id；不是我们的 url 返回 null。 */
    public static String idOf(String url) {
        if (url == null) return null;
        String u = url.replace('\\', '/');
        int idx = u.indexOf("image_relay/");
        if (idx < 0) return null;
        String id = u.substring(idx + "image_relay/".length());
        // 去掉 Windows 下可能出现的空白/末尾斜杠
        id = id.trim();
        while (id.endsWith("/")) id = id.substring(0, id.length() - 1);
        return isSafeId(id) ? id : null;
    }

    public static int chunkCount(int totalBytes) {
        if (totalBytes <= 0) return 0;
        return (totalBytes + CHUNK_BYTES - 1) / CHUNK_BYTES;
    }
}
