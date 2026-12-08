package com.imagecache;

import java.net.URLDecoder;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;

/** 纯文本扫描：找出消息里的 file:/// 片段（不依赖 Minecraft 类，可单测）。 */
public final class PathScanner {

    public static final String SCHEME = "file:///";

    private PathScanner() {
    }

    /** 一条命中：在原文里的起止位置 + 原始 file:/// 片段 + 解析出的本地路径。 */
    public record Hit(int start, int end, String raw, String path) {
    }

    /**
     * CICode 内（{@code [[CICode,...]]}）按 , 或 ] 结束；裸路径按空白结束。
     */
    public static List<Hit> find(String text) {
        List<Hit> hits = new ArrayList<>();
        if (text == null) return hits;
        int from = 0;
        while (true) {
            int start = text.indexOf(SCHEME, from);
            if (start < 0) break;
            boolean inCode = text.lastIndexOf("[[CICode", start) > text.lastIndexOf("]]", start);
            int end = start + SCHEME.length();
            if (inCode) {
                while (end < text.length() && text.charAt(end) != ',' && text.charAt(end) != ']') end++;
            } else {
                while (end < text.length() && !Character.isWhitespace(text.charAt(end))) end++;
            }
            String raw = text.substring(start, end);
            String path = decodePath(raw.substring(SCHEME.length()));
            if (!path.isEmpty()) {
                hits.add(new Hit(start, end, raw, path));
            }
            from = Math.max(end, start + SCHEME.length());
        }
        return hits;
    }

    private static String decodePath(String raw) {
        String s = raw;
        try {
            s = URLDecoder.decode(s.replace("+", "%2B"), StandardCharsets.UTF_8);
        } catch (Exception ignored) {
        }
        return s.trim();
    }
}
