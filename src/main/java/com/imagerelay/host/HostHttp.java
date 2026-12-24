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
import java.util.Base64;
import java.util.List;
import javax.net.ssl.SSLHandshakeException;

/** 第三方图床 HTTP 客户端：multipart 表单上传 / mcp 工具调用。 */
public final class HostHttp {

    public record Result(boolean ok, String url, String error) {
        public static Result ok(String url) {
            return new Result(true, url, "");
        }

        public static Result fail(String error) {
            return new Result(false, "", error == null ? "unknown" : error);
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
        ByteArrayOutputStream out = new ByteArrayOutputStream(bytes.length + 512);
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
        if (resp.statusCode() < 200 || resp.statusCode() >= 300) {
            return Result.fail("http_" + resp.statusCode() + snippet(errorText(parse(body), body)));
        }
        JsonElement root = parse(body);
        String path = cfg.imageHostResponseUrlPath == null ? "" : cfg.imageHostResponseUrlPath.trim();
        String url = stringAt(root, path);
        if (isHttpUrl(url)) return Result.ok(url);
        return Result.fail(snippet(errorText(root, body)));
    }

    private static Result uploadMcp(HttpClient client, RelayConfig cfg, Path file, String filename, byte[] bytes,
                                   int timeoutMs)
            throws Exception {
        JsonObject args = new JsonObject();
        args.addProperty("imageBase64", Base64.getEncoder().encodeToString(bytes));
        args.addProperty("filename", filename);
        if (cfg.imageHostMcpFormat != null && !cfg.imageHostMcpFormat.isBlank()) {
            args.addProperty("format", cfg.imageHostMcpFormat.trim());
        }
        if (cfg.imageHostDirectoryPath != null && !cfg.imageHostDirectoryPath.isBlank()) {
            args.addProperty("directoryPath", cfg.imageHostDirectoryPath.trim());
        }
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
        if (resp.statusCode() < 200 || resp.statusCode() >= 300) {
            return Result.fail("http_" + resp.statusCode() + snippet(errorText(parse(body), body)));
        }
        JsonElement root = parse(body);
        if (root != null && root.isJsonObject() && root.getAsJsonObject().has("error")) {
            String msg = firstText(root, "error.message", "error");
            if (!msg.isBlank()) return Result.fail(snippet(msg));
        }
        JsonElement result = at(root, "result");
        if (result != null && result.isJsonObject() && result.getAsJsonObject().has("isError")
                && result.getAsJsonObject().get("isError").getAsBoolean()) {
            return Result.fail(snippet(firstText(root, "result.content[0].text", "result.error.message", "error.message")));
        }
        String path = cfg.imageHostResponseUrlPath == null ? "" : cfg.imageHostResponseUrlPath.trim();
        if (path.isEmpty()) path = "result.structuredContent.url";
        String url = stringAt(root, path);
        if (!isHttpUrl(url)) {
            // MCP 兼容：result.content[0].text 里可能是一段 JSON 字符串
            String text = stringAt(root, "result.content[0].text");
            if (text != null && !text.isBlank()) {
                try {
                    JsonElement inner = JsonParser.parseString(text);
                    url = stringAt(inner, "url");
                } catch (Exception ignored) {
                }
            }
        }
        if (isHttpUrl(url)) return Result.ok(url);
        return Result.fail(snippet(firstText(root, "result.content[0].text", "error.message", "error")));
    }

    private static void addAuthHeaders(HttpRequest.Builder rb, RelayConfig cfg) {
        String tpl = cfg.imageHostAuthHeader == null ? "" : cfg.imageHostAuthHeader.trim();
        if (tpl.isEmpty() && cfg.imageHostIsMcp()) {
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
        String lower = filename == null ? "" : filename.toLowerCase(java.util.Locale.ROOT);
        if (lower.endsWith(".png")) return "image/png";
        if (lower.endsWith(".jpg") || lower.endsWith(".jpeg")) return "image/jpeg";
        if (lower.endsWith(".gif")) return "image/gif";
        if (lower.endsWith(".webp")) return "image/webp";
        if (lower.endsWith(".bmp")) return "image/bmp";
        return "application/octet-stream";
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

    private static String snippet(String s) {
        if (s == null) return "";
        String t = s.replaceAll("\\s+", " ").trim();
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
