package com.imagecache;

import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

class PathScannerTest {

    @Test
    void findsCicodeWithSpaces() {
        String msg = "看图 [[CICode,url=file:///C:\\Users\\a b\\1.png,name=图]] 哈哈";
        List<PathScanner.Hit> hits = PathScanner.find(msg);
        assertEquals(1, hits.size());
        assertEquals("C:\\Users\\a b\\1.png", hits.get(0).path());
        assertEquals("file:///C:\\Users\\a b\\1.png", hits.get(0).raw());
    }

    @Test
    void findsBarePathUntilWhitespace() {
        String msg = "file:///D:/x/y.png 后面还有字";
        List<PathScanner.Hit> hits = PathScanner.find(msg);
        assertEquals(1, hits.size());
        assertEquals("D:/x/y.png", hits.get(0).path());
    }

    @Test
    void findsTwoOccurrences() {
        String msg = "[[CICode,url=file:///C:/a.png]] 和 [[CICode,url=file:///C:/b.png]]";
        List<PathScanner.Hit> hits = PathScanner.find(msg);
        assertEquals(2, hits.size());
        assertEquals("C:/a.png", hits.get(0).path());
        assertEquals("C:/b.png", hits.get(1).path());
    }

    @Test
    void decodesPercent20() {
        String msg = "[[CICode,url=file:///C:/a%20b.png]]";
        assertEquals("C:/a b.png", PathScanner.find(msg).get(0).path());
    }

    @Test
    void ignoresTextWithoutScheme() {
        assertTrue(PathScanner.find("普通聊天没有图片").isEmpty());
        assertTrue(PathScanner.find(null).isEmpty());
    }
}
