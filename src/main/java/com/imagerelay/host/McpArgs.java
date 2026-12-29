package com.imagerelay.host;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.google.gson.JsonPrimitive;

import java.util.ArrayList;
import java.util.Base64;
import java.util.Locale;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** MCP tools/call 的 arguments 模板：校验与占位替换（纯逻辑，可单测）。 */
public final class McpArgs {
    private static final Pattern PLACEHOLDER = Pattern.compile("\\{([^{}]+)\\}");
    private static final Set<String> ALLOWED = Set.of("base64", "dataUrl", "filename", "mime");

    private McpArgs() {
    }

    /** 校验 imageHost.mcpArgs：空串 = 旧规则；非空必须是 JSON 对象、只含支持的占位符且包含图片占位。 */
    public static String problem(String template) {
        String t = template == null ? "" : template.trim();
        if (t.isEmpty()) return "";
        JsonElement root;
        try {
            root = JsonParser.parseString(t);
        } catch (Exception e) {
            return "imageHost.mcpArgs 不是合法 JSON 对象";
        }
        if (root == null || !root.isJsonObject()) return "imageHost.mcpArgs 必须是 JSON 对象";
        boolean[] hasImage = {false};
        String bad = badPlaceholder(root, hasImage);
        if (bad != null) {
            return "imageHost.mcpArgs 含不支持的占位符 {" + bad
                    + "}（仅支持 {base64}/{dataUrl}/{filename}/{mime}）";
        }
        if (!hasImage[0]) return "imageHost.mcpArgs 至少需要 {base64} 或 {dataUrl}";
        return "";
    }

    /** 生成 arguments：template 为空按旧字段组装；非空时渲染模板（完全替代旧参数）。 */
    public static JsonObject build(String template, String filename, byte[] bytes, String legacyFormat,
                                   String legacyDirectoryPath) {
        String base64 = Base64.getEncoder().encodeToString(bytes);
        String mime = mimeOf(filename);
        String t = template == null ? "" : template.trim();
        if (t.isEmpty()) {
            JsonObject args = new JsonObject();
            args.addProperty("imageBase64", base64);
            args.addProperty("filename", filename);
            if (legacyFormat != null && !legacyFormat.isBlank()) args.addProperty("format", legacyFormat.trim());
            if (legacyDirectoryPath != null && !legacyDirectoryPath.isBlank()) {
                args.addProperty("directoryPath", legacyDirectoryPath.trim());
            }
            return args;
        }
        JsonElement copy = JsonParser.parseString(t).deepCopy();
        render(copy, base64, "data:" + mime + ";base64," + base64, filename == null ? "" : filename, mime);
        return copy.getAsJsonObject();
    }

    private static String badPlaceholder(JsonElement el, boolean[] hasImage) {
        if (el.isJsonObject()) {
            for (var e : el.getAsJsonObject().entrySet()) {
                String bad = badPlaceholder(e.getValue(), hasImage);
                if (bad != null) return bad;
            }
        } else if (el.isJsonArray()) {
            for (JsonElement v : el.getAsJsonArray()) {
                String bad = badPlaceholder(v, hasImage);
                if (bad != null) return bad;
            }
        } else if (el.isJsonPrimitive() && el.getAsJsonPrimitive().isString()) {
            Matcher m = PLACEHOLDER.matcher(el.getAsString());
            while (m.find()) {
                String name = m.group(1);
                if (!ALLOWED.contains(name)) return name;
                if (name.equals("base64") || name.equals("dataUrl")) hasImage[0] = true;
            }
        }
        return null;
    }

    private static void render(JsonElement el, String base64, String dataUrl, String filename, String mime) {
        if (el.isJsonObject()) {
            JsonObject obj = el.getAsJsonObject();
            for (String key : new ArrayList<>(obj.keySet())) {
                JsonElement value = obj.get(key);
                if (value.isJsonPrimitive() && value.getAsJsonPrimitive().isString()) {
                    obj.addProperty(key, renderString(value.getAsString(), base64, dataUrl, filename, mime));
                } else {
                    render(value, base64, dataUrl, filename, mime);
                }
            }
        } else if (el.isJsonArray()) {
            JsonArray arr = el.getAsJsonArray();
            for (int i = 0; i < arr.size(); i++) {
                JsonElement value = arr.get(i);
                if (value.isJsonPrimitive() && value.getAsJsonPrimitive().isString()) {
                    arr.set(i, new JsonPrimitive(renderString(value.getAsString(), base64, dataUrl, filename, mime)));
                } else {
                    render(value, base64, dataUrl, filename, mime);
                }
            }
        }
    }

    private static String renderString(String s, String base64, String dataUrl, String filename, String mime) {
        // filename 放最后：用户文件名里即使出现 "{base64}" 之类文本也不会被二次替换。
        return s.replace("{base64}", base64).replace("{dataUrl}", dataUrl)
                .replace("{mime}", mime).replace("{filename}", filename);
    }

    public static String mimeOf(String filename) {
        String lower = filename == null ? "" : filename.toLowerCase(Locale.ROOT);
        if (lower.endsWith(".png")) return "image/png";
        if (lower.endsWith(".jpg") || lower.endsWith(".jpeg")) return "image/jpeg";
        if (lower.endsWith(".gif")) return "image/gif";
        if (lower.endsWith(".webp")) return "image/webp";
        if (lower.endsWith(".bmp")) return "image/bmp";
        return "application/octet-stream";
    }
}
