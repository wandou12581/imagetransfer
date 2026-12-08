package com.imagerelay;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Base64;
import java.util.List;
import java.util.Random;

import static org.junit.jupiter.api.Assertions.*;

class ImageMergerTest {

    @TempDir
    Path dir;

    /** ChatImage 的分块边界不保证 4 字节对齐：先拼接再解码必须仍然正确。 */
    @Test
    void decodesAcrossUnalignedBase64Chunks() throws Exception {
        byte[] original = new byte[10007];
        new Random(42).nextBytes(original);
        String b64 = Base64.getEncoder().encodeToString(original);

        int[] cuts = {21847, 29905, 1, 5003}; // 故意都不是 4 的倍数组合
        List<Path> parts = new ArrayList<>();
        int index = 1;
        int pos = 0;
        for (int cut : cuts) {
            int end = Math.min(b64.length(), pos + cut);
            Path p = dir.resolve(String.format("%06d.b64", index++));
            Files.writeString(p, b64.substring(pos, end), StandardCharsets.US_ASCII);
            parts.add(p);
            pos = end;
        }
        if (pos < b64.length()) {
            Path p = dir.resolve(String.format("%06d.b64", index));
            Files.writeString(p, b64.substring(pos), StandardCharsets.US_ASCII);
            parts.add(p);
        }

        Path tmp = dir.resolve("out.tmp");
        ImageMerger.Result result = ImageMerger.merge(parts, tmp);

        assertArrayEquals(original, Files.readAllBytes(tmp));
        assertEquals(original.length, result.size());
        assertEquals(Util.sha256Hex(original), result.hash());
    }

    @Test
    void emptyPartFailsCleanly() {
        assertThrows(Exception.class, () -> ImageMerger.merge(List.of(dir.resolve("missing.b64")), dir.resolve("o.tmp")));
    }
}
