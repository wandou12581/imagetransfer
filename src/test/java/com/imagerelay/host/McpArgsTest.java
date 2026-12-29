package com.imagerelay.host;

import com.google.gson.JsonObject;
import org.junit.jupiter.api.Test;

import java.nio.charset.StandardCharsets;
import java.util.Base64;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class McpArgsTest {

    @Test
    void emptyTemplateIsValidAndKeepsLegacyArgs() {
        assertEquals("", McpArgs.problem(""));
        assertEquals("", McpArgs.problem("   "));
        byte[] bytes = {1, 2, 3};
        JsonObject args = McpArgs.build("", "a.png", bytes, "original", "/album");
        assertEquals(Base64.getEncoder().encodeToString(bytes), args.get("imageBase64").getAsString());
        assertEquals("a.png", args.get("filename").getAsString());
        assertEquals("original", args.get("format").getAsString());
        assertEquals("/album", args.get("directoryPath").getAsString());

        JsonObject minimal = McpArgs.build("", "a.png", bytes, "", "");
        assertEquals(2, minimal.size());
        assertFalse(minimal.has("format"));
        assertFalse(minimal.has("directoryPath"));
    }

    @Test
    void rejectsBadTemplates() {
        assertTrue(McpArgs.problem("{not json").contains("不是合法 JSON"));
        assertTrue(McpArgs.problem("[]").contains("必须是 JSON 对象"));
        assertTrue(McpArgs.problem("{\"data\":\"{unknown}\"}").contains("不支持的占位符"));
        assertTrue(McpArgs.problem("{\"filename\":\"{filename}\"}").contains("至少需要"));
        assertEquals("", McpArgs.problem("{\"data\":\"{base64}\"}"));
    }

    @Test
    void rendersPlaceholdersAndPreservesStaticTypes() {
        byte[] bytes = {9, 8, 7, 6};
        String template = "{\"data\":\"{base64}\",\"dataUrl\":\"{dataUrl}\",\"file\":{\"name\":\"{filename}\","
                + "\"mime\":\"{mime}\"},\"expire\":\"72h\",\"count\":2,\"cute\":true,\"tags\":[\"{mime}\"]}";
        assertEquals("", McpArgs.problem(template));
        JsonObject args = McpArgs.build(template, "a\"b\\c.png", bytes, "original", "/ignored");
        String b64 = Base64.getEncoder().encodeToString(bytes);
        assertEquals(b64, args.get("data").getAsString());
        assertEquals("data:image/png;base64," + b64, args.get("dataUrl").getAsString());
        assertEquals("a\"b\\c.png", args.getAsJsonObject("file").get("name").getAsString());
        assertEquals("image/png", args.getAsJsonObject("file").get("mime").getAsString());
        assertEquals("72h", args.get("expire").getAsString());
        assertEquals(2, args.get("count").getAsInt());
        assertTrue(args.get("cute").getAsBoolean());
        assertEquals("image/png", args.getAsJsonArray("tags").get(0).getAsString());
        assertFalse(args.has("format"));
        assertFalse(args.has("directoryPath"));
    }

    @Test
    void filenameIsNotReinterpretedAsPlaceholder() {
        byte[] bytes = {1};
        JsonObject args = McpArgs.build("{\"name\":\"{filename}\",\"data\":\"{base64}\"}", "{base64}.png",
                bytes, "", "");
        assertEquals("{base64}.png", args.get("name").getAsString());
        assertEquals(Base64.getEncoder().encodeToString(bytes), args.get("data").getAsString());
    }

    @Test
    void mimeFallsBackToOctetStream() {
        assertEquals("image/jpeg", McpArgs.mimeOf("A.JPG"));
        assertEquals("application/octet-stream", McpArgs.mimeOf("a.bin"));
    }
}
