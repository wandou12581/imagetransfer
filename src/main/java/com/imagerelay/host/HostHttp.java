package com.imagerelay.host;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.imagerelay.RelayConfig;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.net.ConnectException;
import java.net.InetSocketAddress;
import java.net.NoRouteToHostException;
import java.net.ProxySelector;
import java.net.URI;
import java.net.UnknownHostException;
import java.net.http.HttpConnectTimeoutException;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.net.http.HttpTimeoutException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.List;
import javax.net.ssl.SSLHandshakeException;

/** 第三方图床 HTTP 客户端：multipart 表单上传 / mcp 工具调用。 */
public final class HostHttp {

    public record Result(boolean ok, String url, String error) {
        public static Result ok(String url) {
            return new Result(true, url, "");
        }

        public static Result fail(String error) {
            String reason = error == null || error.isBlank() ? "unknown_error" : error;
            return new Result(false, "", reason);
        }
    }

    private HostHttp() {
    }

    public static Result upload(RelayConfig cfg, Path file, String filename) {
        return upload(cfg, file, filename, cfg.imageHostTimeoutMs);
    }

    public static Result upload(RelayConfig cfg, Path file, String filename, int timeoutMs) {
        byte[] bytes;
        try {
            bytes = Files.readAllBytes(file);
        } catch (IOException e) {
            return Result.fail("read_failed");
        }
        if (bytes.length == 0) return Result.fail("empty_file");
        try {
            HttpClient client = buildClient(cfg);
            if (cfg.imageHostIsMcp()) {
                return uploadMcp(client, cfg, file, filename, bytes, timeoutMs);
            }
            return uploadMultipart(client, cfg, filename, bytes, timeoutMs);
        } catch (HttpConnectTimeoutException e) {
            return Result.fail("connect_timeout");
        } catch (HttpTimeoutException e) {
            // 请求可能已经发出并被图床处理，只是响应超时；这种“结果不明”的失败不能重试，否则会重复上传。
            return Result.fail("timeout");
        } catch (ConnectException e) {
            return Result.fail("connect_failed");
        } catch (UnknownHostException e) {
            return Result.fail("dns_failed");
        } catch (NoRouteToHostException e) {
            return Result.fail("connect_failed");
        } catch (SSLHandshakeException e) {
            return Result.fail("tls_failed");
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            return Result.fail("interrupted");
        } catch (IllegalArgumentException e) {
            return Result.fail("invalid_url");
        } catch (IOException e) {
            return Result.fail("io_error");
        } catch (Throwable t) {
            return Result.fail("client_error");
        }
    }

    /**
     * 只有确定请求未被图床处理（连接/DNS/TLS 阶段失败）或明确可重试的临时错误才允许重试；
     * timeout、IO 中断、业务错误、响应缺少 URL 等结果不明的失败一律不重试，避免重复上传。
     */
    public static boolean isRetryable(String error) {
        if (error == null) return false;
        return error.startsWith("connect_failed") || error.startsWith("connect_timeout")
                || error.startsWith("dns_failed") || error.startsWith("tls_failed")
                || error.startsWith("http_408") || error.startsWith("http_429")
                || error.startsWith("http_503");
    }

    /** 供 RelayConfig 复用的 imageHost.mcpArgs 校验（空串表示合法）。 */
    public static String mcpArgsProblem(String template) {
        return McpArgs.problem(template);
    }

    private static HttpClient buildClient(RelayConfig cfg) {
        HttpClient.Builder b = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(5));
        String proxy = cfg.imageHostProxy == null ? "" : cfg.imageHostProxy.trim();
        if (!proxy.isEmpty()) {
            URI u = URI.create(proxy);
            int port = u.getPort() > 0 ? u.getPort() : 80;
            b.proxy(ProxySelector.of(new InetSocketAddress(u.getHost(), port)));
        }
        return b.build();
    }

    private static Result uploadMultipart(HttpClient client, RelayConfig cfg, String filename, byte[] bytes,
                                          int timeoutMs)
            throws Exception {
        String boundary = "----ImageTransfer" + Long.toHexString(System.nanoTime());
        String field = cfg.imageHostFormField == null || cfg.imageHostFormField.isBlank()
                ? "file" : cfg.imageHostFormField.trim();
        String safeName = filename.replace("\"", "_").replace("\r", "_").replace("\n", "_");
        String mime = mimeOf(filename);
        ByteArrayOutputStream out = new ByteArrayOutputStream(bytes.length + 1024);
        // 1A：先写普通文本表单字段（如 expire=72h、reqtype=fileupload、time=72h），再写文件字段。
        String rawFields = RelayConfig.unwrapListBrackets(cfg.imageHostFormFields);
        if (rawFields == null) rawFields = "";
        if (!rawFields.isEmpty()) {
            for (String part : rawFields.split(";")) {
                String p = part.trim();
                if (p.isEmpty()) continue;
                int eq = p.indexOf('=');
                if (eq <= 0 || eq == p.length() - 1) continue;
                appendTextPart(out, boundary, p.substring(0, eq).trim(), p.substring(eq + 1).trim());
            }
        }
        out.write(("--" + boundary + "\r\n").getBytes(StandardCharsets.UTF_8));
        out.write(("Content-Disposition: form-data; name=\"" + field + "\"; filename=\"" + safeName + "\"\r\n")
                .getBytes(StandardCharsets.UTF_8));
        out.write(("Content-Type: " + mime + "\r\n\r\n").getBytes(StandardCharsets.UTF_8));
        out.write(bytes);
        out.write(("\r\n--" + boundary + "--\r\n").getBytes(StandardCharsets.UTF_8));

        HttpRequest.Builder rb = HttpRequest.newBuilder(URI.create(cfg.imageHostUploadUrl.trim()))
                .timeout(Duration.ofMillis(Math.max(500, timeoutMs)))
                .header("Content-Type", "multipart/form-data; boundary=" + boundary)
                .POST(HttpRequest.BodyPublishers.ofByteArray(out.toByteArray()));
        addAuthHeaders(rb, cfg);
        HttpResponse<String> resp = client.send(rb.build(), HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
        String body = resp.body() == null ? "" : resp.body();
        String contentType = resp.headers().firstValue("Content-Type").orElse("").trim();
        if (resp.statusCode() < 200 || resp.statusCode() >= 300) {
            return Result.fail(httpFailure(resp.statusCode(), body));
        }
        String path = cfg.imageHostResponseUrlPath == null ? "" : cfg.imageHostResponseUrlPath.trim();
        String fmt = cfg.imageHostResponseFormat == null ? "json"
                : cfg.imageHostResponseFormat.trim().toLowerCase(java.util.Locale.ROOT);
        // 1B：纯文本响应，仅接受单个 http(s) URL。
        if ("text".equals(fmt)) {
            String url = plainTextUrl(body);
            if (url != null) return Result.ok(url);
            if (body.isBlank()) return Result.fail("empty_response: HTTP " + resp.statusCode() + " 响应为空");
            return Result.fail("text_response_not_url: " + responseSummary(resp.statusCode(), contentType, body));
        }
        if (body.isBlank()) return Result.fail("empty_response: HTTP " + resp.statusCode() + " 响应为空");
        JsonElement root = parse(body);
        if (root == null) {
            if ("auto".equals(fmt)) {
                String url = plainTextUrl(body);
                if (url != null) return Result.ok(url);
                return Result.fail("auto_failed: response_not_json; " + responseSummary(resp.statusCode(), contentType, body));
            }
            return Result.fail("response_not_json: " + responseSummary(resp.statusCode(), contentType, body));
        }
        if (!root.isJsonObject() && !root.isJsonArray()) {
            if ("auto".equals(fmt)) {
                String url = plainTextUrl(body);
                if (url != null) return Result.ok(url);
                return Result.fail("auto_failed: response_not_json; " + responseSummary(resp.statusCode(), contentType, body));
            }
            return Result.fail("response_not_json: " + responseSummary(resp.statusCode(), contentType, body));
        }
        if (path.isEmpty()) {
            String url = plainTextUrl(body);
            if (url != null) return Result.ok(url);
            return Result.fail("response_url_path_missing: imageHost.responseUrlPath 为空（HTTP "
                    + resp.statusCode() + "）");
        }
        String url = stringAt(root, path);
        if (isHttpUrl(url)) return Result.ok(url);
        if ("auto".equals(fmt)) {
            String plain = plainTextUrl(body);
            if (plain != null) return Result.ok(plain);
        }
        JsonElement value = at(root, path);
        String reason;
        if (value == null || value.isJsonNull()) {
            reason = "response_url_missing: 路径 " + snippet(path) + " 不存在（HTTP " + resp.statusCode() + "）";
        } else if (!value.isJsonPrimitive()) {
            reason = "response_url_not_string: 路径 " + snippet(path) + " 不是字符串（HTTP " + resp.statusCode() + "）";
        } else {
            reason = "response_url_invalid: 路径 " + snippet(path) + " 不是 http(s) URL（HTTP "
                    + resp.statusCode() + "）";
        }
        String hint = errorText(root, body);
        if (!hint.isBlank()) reason += "；响应消息：" + snippet(hint);
        return Result.fail(reason);
    }

    private static void appendTextPart(ByteArrayOutputStream out, String boundary, String name, String value)
            throws IOException {
        String safeName = name.replace("\"", "_").replace("\r", "_").replace("\n", "_");
        String safeValue = value.replace("\r", " ").replace("\n", " ");
        out.write(("--" + boundary + "\r\n").getBytes(StandardCharsets.UTF_8));
        out.write(("Content-Disposition: form-data; name=\"" + safeName + "\"\r\n\r\n")
                .getBytes(StandardCharsets.UTF_8));
        out.write(safeValue.getBytes(StandardCharsets.UTF_8));
        out.write("\r\n".getBytes(StandardCharsets.UTF_8));
    }

    /** 纯文本响应只接受去空白后的单个 http(s) URL，避免把 HTML/错误页误当外链。 */
    private static String plainTextUrl(String body) {
        if (body == null) return null;
        String s = body.trim();
        if (s.isEmpty() || s.length() > 1000) return null;
        for (int i = 0; i < s.length(); i++) {
            if (Character.isWhitespace(s.charAt(i))) return null;
        }
        return isHttpUrl(s) ? s : null;
    }

    private static Result uploadMcp(HttpClient client, RelayConfig cfg, Path file, String filename, byte[] bytes,
                                   int timeoutMs)
            throws Exception {
        JsonObject args = McpArgs.build(cfg.imageHostMcpArgs, filename, bytes,
                cfg.imageHostMcpFormat, cfg.imageHostDirectoryPath);
        JsonObject params = new JsonObject();
        params.addProperty("name", cfg.imageHostMcpTool);
        params.add("arguments", args);
        JsonObject reqBody = new JsonObject();
        reqBody.addProperty("jsonrpc", "2.0");
        reqBody.addProperty("id", 1);
        reqBody.addProperty("method", "tools/call");
        reqBody.add("params", params);

        HttpRequest.Builder rb = HttpRequest.newBuilder(URI.create(cfg.imageHostUploadUrl.trim()))
                .timeout(Duration.ofMillis(Math.max(500, timeoutMs)))
                .header("Content-Type", "application/json")
                .header("Accept", "application/json, text/event-stream")
                .POST(HttpRequest.BodyPublishers.ofString(reqBody.toString(), StandardCharsets.UTF_8));
        addAuthHeaders(rb, cfg);
        HttpResponse<String> resp = client.send(rb.build(), HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
        String body = resp.body() == null ? "" : resp.body();
        String contentType = resp.headers().firstValue("Content-Type").orElse("").trim();
        if (resp.statusCode() < 200 || resp.statusCode() >= 300) {
            return Result.fail(httpFailure(resp.statusCode(), body));
        }
        if (body.isBlank()) return Result.fail("empty_response: HTTP " + resp.statusCode() + " 响应为空");
        JsonElement root = parse(body);
        if (root == null || !root.isJsonObject()) {
            return Result.fail("response_not_json: " + responseSummary(resp.statusCode(), contentType, body));
        }
        if (root != null && root.isJsonObject() && root.getAsJsonObject().has("error")) {
            String msg = firstText(root, "error.message", "error");
            if (!msg.isBlank()) return Result.fail("mcp_error: " + snippet(msg));
        }
        JsonElement result = at(root, "result");
        if (result != null && result.isJsonObject() && result.getAsJsonObject().has("isError")
                && result.getAsJsonObject().get("isError").getAsBoolean()) {
            String msg = firstText(root, "result.content[0].text", "result.error.message", "error.message");
            return Result.fail("mcp_tool_error: " + snippet(msg.isBlank() ? "result.isError=true" : msg));
        }
        String path = cfg.imageHostResponseUrlPath == null ? "" : cfg.imageHostResponseUrlPath.trim();
        if (path.isEmpty()) path = "result.structuredContent.url";
        String url = stringAt(root, path);
        if (!isHttpUrl(url)) {
            // MCP 兼容：result.content[].text 可能是纯 URL、JSON 字符串或 JSON 对象
            url = mcpContentUrl(root, cfg.imageHostMcpTextUrlPath);
        }
        if (isHttpUrl(url)) return Result.ok(url);
        String reason = "mcp_url_missing: 路径 " + snippet(path) + " 未取到 http(s) URL";
        String hint = mcpContentHint(root);
        if (!hint.isBlank()) reason += "；响应消息：" + snippet(hint);
        return Result.fail(reason);
    }

    private static String mcpContentUrl(JsonElement root, String textPath) {
        JsonElement result = at(root, "result");
        if (result == null || !result.isJsonObject()) return null;
        JsonElement content = result.getAsJsonObject().get("content");
        if (content == null || !content.isJsonArray()) return null;
        for (JsonElement item : content.getAsJsonArray()) {
            if (item == null || !item.isJsonObject()) continue;
            JsonElement text = item.getAsJsonObject().get("text");
            if (text == null || !text.isJsonPrimitive() || !text.getAsJsonPrimitive().isString()) continue;
            String url = urlFromMcpText(text.getAsString(), textPath);
            if (url != null) return url;
        }
        return null;
    }

    private static String urlFromMcpText(String text, String textPath) {
        if (text == null) return null;
        String s = text.trim();
        if (s.isEmpty()) return null;
        String direct = plainTextUrl(s);
        if (direct != null) return direct;
        try {
            JsonElement inner = JsonParser.parseString(s);
            if (inner.isJsonPrimitive() && inner.getAsJsonPrimitive().isString()) {
                String u = inner.getAsString().trim();
                return isHttpUrl(u) ? u : null;
            }
            if (inner.isJsonObject()) {
                String p = textPath == null || textPath.isBlank() ? "url" : textPath.trim();
                String u = stringAt(inner, p);
                return isHttpUrl(u) ? u : null;
            }
        } catch (Exception ignored) {
        }
        return null;
    }

    private static String mcpContentHint(JsonElement root) {
        JsonElement result = at(root, "result");
        if (result != null && result.isJsonObject()) {
            JsonElement content = result.getAsJsonObject().get("content");
            if (content != null && content.isJsonArray()) {
                for (JsonElement item : content.getAsJsonArray()) {
                    if (item == null || !item.isJsonObject()) continue;
                    JsonElement text = item.getAsJsonObject().get("text");
                    if (text != null && text.isJsonPrimitive() && text.getAsJsonPrimitive().isString()
                            && !text.getAsString().isBlank()) {
                        return text.getAsString();
                    }
                }
            }
        }
        return firstText(root, "result.error.message", "error.message", "error");
    }

    private static void addAuthHeaders(HttpRequest.Builder rb, RelayConfig cfg) {
        String tpl = RelayConfig.unwrapListBrackets(cfg.imageHostAuthHeader);
        if (tpl == null) tpl = "";
        if (tpl.isEmpty() && cfg.imageHostIsMcp()
                && cfg.imageHostApiKey != null && !cfg.imageHostApiKey.isBlank()) {
            tpl = "Authorization: Bearer {apiKey}";
        }
        if (tpl.isEmpty()) return;
        for (String part : tpl.split(";")) {
            String p = part.trim();
            if (p.isEmpty()) continue;
            int colon = p.indexOf(':');
            if (colon <= 0) continue;
            String name = p.substring(0, colon).trim();
            String value = p.substring(colon + 1).trim()
                    .replace("{apiKey}", cfg.imageHostApiKey == null ? "" : cfg.imageHostApiKey)
                    .replace("{apiSecret}", cfg.imageHostApiSecret == null ? "" : cfg.imageHostApiSecret);
            if (!name.isEmpty()) rb.header(name, value);
        }
    }

    private static String mimeOf(String filename) {
        return McpArgs.mimeOf(filename);
    }

    private static JsonElement parse(String body) {
        if (body == null || body.isBlank()) return null;
        try {
            return JsonParser.parseString(body);
        } catch (Exception e) {
            return null;
        }
    }

    private static boolean isHttpUrl(String url) {
        if (url == null) return false;
        String u = url.trim();
        return (u.startsWith("http://") || u.startsWith("https://")) && u.length() <= 1000;
    }

    private static String errorText(JsonElement root, String body) {
        String msg = firstText(root, "message", "error", "msg", "data.error", "data.message",
                "result.error.message", "error.message");
        return msg.isBlank() ? "" : msg;
    }

    /** 非 2xx 的错误原因：优先 JSON 错误字段，其次响应正文，最后给出空响应原因；保留 http_<status> 前缀。 */
    private static String httpFailure(int status, String body) {
        String hint = errorText(parse(body), body);
        if (hint.isBlank() && body != null) hint = body.trim();
        if (hint.isBlank()) return "http_" + status + ": empty_response";
        return "http_" + status + ": " + snippet(hint);
    }

    /** 2xx 但解析/取 URL 失败时的安全摘要：不输出请求头/请求体，正文和 Content-Type 都截断并脱敏。 */
    private static String responseSummary(int status, String contentType, String body) {
        StringBuilder sb = new StringBuilder("HTTP ").append(status);
        if (contentType != null && !contentType.isBlank()) {
            sb.append(", content-type=").append(snippet(contentType));
        }
        if (body != null && !body.isBlank()) {
            sb.append(", body=").append(snippet(body));
        } else {
            sb.append(", body=<empty>");
        }
        return sb.toString();
    }

    private static String snippet(String s) {
        if (s == null) return "";
        String t = s.replaceAll("\\s+", " ").trim();
        // 失败摘要里也可能出现图床的删除令牌/密钥或签名 URL；先脱敏再截断。
        t = t.replaceAll("(?i)(\"?(?:delete_token|token|api_?key|api_?secret|secret|authorization|password|passwd)\"?\\s*[:=]\\s*\"?)[^\"\\s,;&}]+", "$1***");
        t = t.replaceAll("(?i)([?&](?:key|token|delete_token|secret|signature|sig)=)[^&\\s]+", "$1***");
        if (t.length() > 160) t = t.substring(0, 160) + "…";
        return t;
    }

    private static String firstText(JsonElement root, String... paths) {
        if (root == null) return "";
        for (String p : paths) {
            String v = stringAt(root, p);
            if (v != null && !v.isBlank()) return v;
        }
        return "";
    }

    private static String stringAt(JsonElement root, String path) {
        JsonElement el = at(root, path);
        if (el == null || el.isJsonNull()) return "";
        if (el.isJsonPrimitive()) {
            try {
                return el.getAsString();
            } catch (Exception e) {
                return "";
            }
        }
        return "";
    }

    private static JsonElement at(JsonElement root, String path) {
        if (root == null || path == null || path.isBlank()) return null;
        JsonElement cur = root;
        for (String seg : path.split("\\.")) {
            if (cur == null) return null;
            String name = seg;
            int lb = seg.indexOf('[');
            int rb = seg.indexOf(']');
            if (lb >= 0 && rb > lb) {
                name = seg.substring(0, lb);
                String idxStr = seg.substring(lb + 1, rb);
                if (!name.isEmpty()) {
                    if (!cur.isJsonObject()) return null;
                    cur = cur.getAsJsonObject().get(name);
                    if (cur == null) return null;
                }
                try {
                    int idx = Integer.parseInt(idxStr);
                    if (cur.isJsonArray()) {
                        JsonArray arr = cur.getAsJsonArray();
                        if (idx < 0 || idx >= arr.size()) return null;
                        cur = arr.get(idx);
                    } else {
                        return null;
                    }
                } catch (NumberFormatException e) {
                    return null;
                }
            } else {
                if (!cur.isJsonObject()) return null;
                cur = cur.getAsJsonObject().get(name);
            }
        }
        return cur;
    }
}
