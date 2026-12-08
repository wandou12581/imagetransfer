package com.imagerelay;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

class UtilTest {

    @Test
    void globSupportsStarAndQuestionMark() {
        assertTrue(Util.globMatch("*skin*", "myskin.png"));
        assertTrue(Util.globMatch("*skin*", "MY_SKIN.PNG"));
        assertTrue(Util.globMatch("*皮肤*", "我的皮肤.png"));
        assertFalse(Util.globMatch("*skin*", "skn.png"));
        assertTrue(Util.globMatch("0?.png", "01.png"));
        assertFalse(Util.globMatch("0?.png", "001.png"));
        assertTrue(Util.globMatch("*", "anything"));
    }

    @Test
    void sanitizeKeepsChineseButReplacesIllegalChars() {
        assertEquals("我的皮肤", Util.sanitizeName("我的皮肤", 64));
        assertEquals("a_b_c", Util.sanitizeName("a/b:c", 64));
        assertEquals("_CON", Util.sanitizeName("CON", 64));
        assertTrue(Util.sanitizeName("x".repeat(200), 64).length() <= 64);
        assertEquals("_", Util.sanitizeName("..", 64));
    }

    @Test
    void baseNameStripsDirectoriesAndDecodesSpaces() {
        assertEquals("my skin.png", Util.baseName("C:\\Users\\x\\Desktop\\my%20skin.png"));
        assertEquals("a.png", Util.baseName("file:///home/u/a.png"));
    }
}
