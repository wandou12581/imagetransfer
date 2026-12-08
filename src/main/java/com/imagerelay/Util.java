package com.imagerelay;

import java.net.URLDecoder;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.Locale;
import java.util.regex.Pattern;

/** 小工具：哈希、文件名、glob、可读格式化。 */
public final class Util {

    private Util() {
    }

    public static String sha256Hex(byte[] data) {
        try {
            MessageDigest md = MessageDigest.getInstance("SHA-256");
            return hex(md.digest(data));
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
    }

    public static String sha256Hex(String s) {
        return sha256Hex(s.getBytes(StandardCharsets.UTF_8));
    }

    public static String hex(byte[] bytes) {
        StringBuilder sb = new StringBuilder(bytes.length * 2);
        for (byte b : bytes) {
            sb.append(Character.forDigit((b >> 4) & 0xF, 16));
            sb.append(Character.forDigit(b & 0xF, 16));
        }
        return sb.toString();
    }

    /** 从 url / 路径里取文件名（去目录、解 %20）。 */
    public static String baseName(String path) {
        if (path == null) return "";
        int slash = Math.max(path.lastIndexOf('/'), path.lastIndexOf('\\'));
        String name = slash >= 0 ? path.substring(slash + 1) : path;
        try {
            name = URLDecoder.decode(name.replace("+", "%2B"), StandardCharsets.UTF_8);
        } catch (Exception ignored) {
        }
        return name;
    }

    /** 清洗成跨平台安全、可读的文件名主体（不含扩展名与哈希）。 */
    public static String sanitizeName(String name, int maxLen) {
        if (name == null) return "";
        String s = name.replaceAll("[\\\\/:*?\"<>|\\p{Cntrl}]", "_").trim();
        s = s.replaceAll("\\.{2,}", "_");
        if (s.equals(".") || s.equals("..") || s.isEmpty()) s = "image";
        String upper = s.toUpperCase(Locale.ROOT);
        if (upper.equals("CON") || upper.equals("PRN") || upper.equals("AUX") || upper.equals("NUL")
                || upper.matches("COM[1-9]") || upper.matches("LPT[1-9]")) {
            s = "_" + s;
        }
        if (s.length() > maxLen) {
            int dot = s.lastIndexOf('.');
            if (dot > 0 && s.length() - dot <= 8) {
                s = s.substring(0, Math.max(1, maxLen - (s.length() - dot))) + s.substring(dot);
            } else {
                s = s.substring(0, maxLen);
            }
        }
        return s;
    }

    /**
     * 把 file:/// 路径规范成跨操作系统一致的键：
     * Windows 客户端拿到 "C:\Users\x\a.png"，Linux/macOS 客户端会把同一个 URL 解析成 "/C:/Users/x/a.png"，
     * 两者必须归一到 "c:/Users/x/a.png"，否则发送者的缓存键和接收者的查询键永远对不上。
     */
    public static String canonicalPathKey(String url) {
        if (url == null) return "";
        String s = url.replace('\\', '/').trim();
        if (s.startsWith("file://")) {
            s = s.substring(7);
        } else if (s.startsWith("file:/")) {
            s = s.substring(5);
        }
        if (s.length() > 2 && s.charAt(0) == '/' && Character.isLetter(s.charAt(1)) && s.charAt(2) == ':') {
            s = s.substring(1);
        }
        if (s.length() > 1 && s.charAt(1) == ':' && Character.isLetter(s.charAt(0))) {
            s = Character.toLowerCase(s.charAt(0)) + s.substring(1);
        }
        return s;
    }

    /** glob 匹配，只支持 * 与 ?，不区分大小写。 */    public static boolean globMatch(String pattern, String text) {
        StringBuilder regex = new StringBuilder("^");
        for (char c : pattern.toCharArray()) {
            switch (c) {
                case '*' -> regex.append(".*");
                case '?' -> regex.append('.');
                default -> regex.append(Pattern.quote(String.valueOf(c)));
            }
        }
        regex.append('$');
        return Pattern.compile(regex.toString(), Pattern.CASE_INSENSITIVE | Pattern.DOTALL)
                .matcher(text).matches();
    }

    public static String humanBytes(long bytes) {
        if (bytes < 1024) return bytes + " B";
        double kb = bytes / 1024.0;
        if (kb < 1024) return String.format(Locale.ROOT, "%.1f KB", kb);
        double mb = kb / 1024.0;
        if (mb < 1024) return String.format(Locale.ROOT, "%.1f MB", mb);
        return String.format(Locale.ROOT, "%.2f GB", mb / 1024.0);
    }
}
