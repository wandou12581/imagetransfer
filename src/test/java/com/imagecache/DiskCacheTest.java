package com.imagecache;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Path;
import java.util.Random;

import static org.junit.jupiter.api.Assertions.*;

class DiskCacheTest {

    @TempDir
    Path dir;

    @Test
    void writeReadAndLookup() {
        DiskCache cache = new DiskCache(dir);
        cache.load();
        byte[] data = new byte[4096];
        new Random(7).nextBytes(data);
        assertFalse(cache.has("C:\\a\\b.png"));
        assertTrue(cache.write("C:\\a\\b.png", data, 1024 * 1024, 0));
        assertTrue(cache.has("C:\\a\\b.png"));
        assertArrayEquals(data, cache.read("C:\\a\\b.png"));
        assertEquals(4096, cache.totalBytes());
    }

    @Test
    void rejectsOversizedAndSurvivesRestart() {
        DiskCache cache = new DiskCache(dir);
        cache.load();
        assertFalse(cache.write("x.png", new byte[2048], 1024, 0));
        assertTrue(cache.write("y.png", new byte[512], 1024 * 1024, 0));
        cache.save();

        DiskCache reopened = new DiskCache(dir);
        reopened.load();
        assertTrue(reopened.has("y.png"));
        assertEquals(512, reopened.totalBytes());
    }

    @Test
    void gcDropsExpiredAndLru() throws Exception {
        DiskCache cache = new DiskCache(dir);
        cache.load();
        cache.write("old.png", new byte[100], 1 << 20, 0);
        cache.write("new.png", new byte[100], 1 << 20, 0);
        cache.save();
        // ttl=0 => 全部视为过期
        assertEquals(2, cache.gc(0L, 1 << 20));
        // 重新写入后按配额清理
        cache.write("a.png", new byte[100], 1 << 20, 0);
        cache.write("b.png", new byte[100], 1 << 20, 0);
        int removed = cache.gc(60_000L, 150);
        assertTrue(removed >= 1);
        assertTrue(cache.totalBytes() <= 150);
    }

    @Test
    void keyIsStableAndUrlSpecific() {
        assertEquals(DiskCache.keyOf("C:\\a\\b.png"), DiskCache.keyOf("C:\\a\\b.png"));
        assertNotEquals(DiskCache.keyOf("C:\\a\\b.png"), DiskCache.keyOf("/C:/a/b.png"));
        assertEquals(64, DiskCache.keyOf("x").length());
    }
}
