package com.imagerelay.host;

import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.imagerelay.RelayConfig;
import com.sun.net.httpserver.HttpServer;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Base64;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

class HostHttpMcpTest {

    private static final byte[] PNG = {(byte) 0x89, 0x50, 0x4e, 0x47, 1, 2, 3, 4, 5};

    private static final class Capture {
        volatile String body;
        volatile String auth;
    }

    private static HostHttp.Result call(Path dir, RelayConfig cfg, String responseJson, Capture captured)
            throws IOException {
        HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/mcp", ex -> {
            captured.body = new String(ex.getRequestBody().readAllBytes(), StandardCharsets.UTF_8);
            captured.auth = ex.getRequestHeaders().getFirst("Authorization");
            byte[] out = responseJson.getBytes(StandardCharsets.UTF_8);
            ex.getResponseHeaders().add("Content-Type", "application/json");
            ex.sendResponseHeaders(200, out.length);
            ex.getResponseBody().write(out);
            ex.close();
        });
        server.start();
        try {
            cfg.imageHostEnabled = true;
            cfg.imageHostRequestType = "mcp";
            cfg.imageHostUploadUrl = "http://127.0.0.1:" + server.getAddress().getPort() + "/mcp";
            cfg.imageHostTimeoutMs = 3000;
            Path file = dir.resolve("a.png");
            Files.write(file, PNG);
            return HostHttp.upload(cfg, file, "a.png");
        } finally {
            server.stop(0);
        }
    }

    private static RelayConfig base() {
        RelayConfig cfg = new RelayConfig();
        cfg.imageHostProxy = "";
        cfg.imageHostAuthHeader = "";
        cfg.imageHostApiKey = "";
        cfg.imageHostMcpArgs = "";
        cfg.imageHostMcpTextUrlPath = "url";
        cfg.imageHostMcpFormat = "original";
        cfg.imageHostDirectoryPath = "";
        return cfg;
    }

    @Test
    void templateOverridesLegacyArgsAndAnonymousNeedsNoAuth(@TempDir Path dir) throws IOException {
        RelayConfig cfg = base();
        cfg.imageHostMcpTool = "upload_file";
        cfg.imageHostMcpArgs = "{\"data\":\"{base64}\",\"filename\":\"{filename}\",\"expire\":\"72h\"}";
        Capture cap = new Capture();
        String resp = "{\"jsonrpc\":\"2.0\",\"id\":1,\"result\":{\"content\":[{\"type\":\"text\",\"text\":\"ok\"}],"
                + "\"structuredContent\":{\"url\":\"https://example.com/a.png\"}}}";
        HostHttp.Result r = call(dir, cfg, resp, cap);
        assertTrue(r.ok(), r.error());
        assertEquals("https://example.com/a.png", r.url());
        assertNull(cap.auth);
        JsonObject req = JsonParser.parseString(cap.body).getAsJsonObject();
        assertEquals("upload_file", req.getAsJsonObject("params").get("name").getAsString());
        JsonObject args = req.getAsJsonObject("params").getAsJsonObject("arguments");
        assertEquals(Base64.getEncoder().encodeToString(PNG), args.get("data").getAsString());
        assertEquals("a.png", args.get("filename").getAsString());
        assertEquals("72h", args.get("expire").getAsString());
        assertFalse(args.has("imageBase64"));
        assertFalse(args.has("format"));
    }

    @Test
    void legacyArgsAndDefaultBearerStillWork(@TempDir Path dir) throws IOException {
        RelayConfig cfg = base();
        cfg.imageHostApiKey = "test-key";
        Capture cap = new Capture();
        String resp = "{\"jsonrpc\":\"2.0\",\"id\":1,\"result\":{\"structuredContent\":{\"url\":\"https://example.com/a.png\"}}}";
        HostHttp.Result r = call(dir, cfg, resp, cap);
        assertTrue(r.ok(), r.error());
        assertEquals("Bearer test-key", cap.auth);
        JsonObject args = JsonParser.parseString(cap.body).getAsJsonObject()
                .getAsJsonObject("params").getAsJsonObject("arguments");
        assertEquals(Base64.getEncoder().encodeToString(PNG), args.get("imageBase64").getAsString());
        assertEquals("original", args.get("format").getAsString());
    }

    @Test
    void parsesContentTextJsonPlainAndCustomPath(@TempDir Path dir) throws IOException {
        RelayConfig cfg = base();
        Capture cap = new Capture();
        String jsonText = "{\\\"url\\\":\\\"https://example.com/json.png\\\",\\\"expires_at\\\":null}";
        HostHttp.Result r = call(dir, cfg,
                "{\"jsonrpc\":\"2.0\",\"id\":1,\"result\":{\"content\":[{\"type\":\"text\",\"text\":\"" + jsonText + "\"}]}}", cap);
        assertTrue(r.ok(), r.error());
        assertEquals("https://example.com/json.png", r.url());

        HostHttp.Result plain = call(dir, cfg,
                "{\"jsonrpc\":\"2.0\",\"id\":1,\"result\":{\"content\":[{\"type\":\"text\",\"text\":\"https://example.com/plain.png\"}]}}", cap);
        assertTrue(plain.ok(), plain.error());
        assertEquals("https://example.com/plain.png", plain.url());

        cfg.imageHostMcpTextUrlPath = "data.url";
        HostHttp.Result custom = call(dir, cfg,
                "{\"jsonrpc\":\"2.0\",\"id\":1,\"result\":{\"content\":[{\"type\":\"text\",\"text\":\"{\\\"data\\\":{\\\"url\\\":\\\"https://example.com/custom.png\\\"}}\"}]}}", cap);
        assertTrue(custom.ok(), custom.error());
        assertEquals("https://example.com/custom.png", custom.url());
    }

    @Test
    void reportsMcpErrorsAndMissingUrl(@TempDir Path dir) throws IOException {
        RelayConfig cfg = base();
        Capture cap = new Capture();
        HostHttp.Result toolError = call(dir, cfg,
                "{\"jsonrpc\":\"2.0\",\"id\":1,\"result\":{\"isError\":true,\"content\":[{\"type\":\"text\",\"text\":\"upload_file: missing data\"}]}}", cap);
        assertFalse(toolError.ok());
        assertTrue(toolError.error().startsWith("mcp_tool_error"), toolError.error());
        assertTrue(toolError.error().contains("missing data"));

        HostHttp.Result missing = call(dir, cfg,
                "{\"jsonrpc\":\"2.0\",\"id\":1,\"result\":{\"content\":[{\"type\":\"text\",\"text\":\"not a link\"}]}}", cap);
        assertFalse(missing.ok());
        assertTrue(missing.error().startsWith("mcp_url_missing"), missing.error());
    }

    @Test
    void configAllowsAnonymousButRejectsBadTemplateOrMissingPlaceholderKey() {
        RelayConfig cfg = base();
        cfg.imageHostEnabled = true;
        cfg.imageHostRequestType = "mcp";
        cfg.imageHostUploadUrl = "https://example.com/mcp";
        cfg.imageHostMcpArgs = "{\"data\":\"{base64}\"}";
        assertEquals("", cfg.imageHostConfigProblem());

        cfg.imageHostMcpArgs = "{\"data\":\"{bad}\"}";
        assertTrue(cfg.imageHostConfigProblem().contains("不支持的占位符"));

        cfg.imageHostMcpArgs = "{\"data\":\"{base64}\"}";
        cfg.imageHostAuthHeader = "Authorization: Bearer {apiKey}";
        assertTrue(cfg.imageHostConfigProblem().contains("缺少 imageHost.apiKey"));
        cfg.imageHostApiKey = "test-key";
        assertEquals("", cfg.imageHostConfigProblem());
    }
}
