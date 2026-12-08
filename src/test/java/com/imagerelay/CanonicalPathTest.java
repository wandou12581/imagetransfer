package com.imagerelay;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

class CanonicalPathTest {

    @Test
    void windowsAndUnixFormsOfSameAbsolutePathCollapse() {
        String windows = "C:\\Users\\lenovo\\AppData\\Roaming\\.minecraft\\screenshots\\1cb8b.gif";
        String unix = "/C:/Users/lenovo/AppData/Roaming/.minecraft/screenshots/1cb8b.gif";
        assertEquals(Util.canonicalPathKey(windows), Util.canonicalPathKey(unix));
        assertEquals("c:/Users/lenovo/x.png", Util.canonicalPathKey("file:///C:/Users/lenovo/x.png"));
    }

    @Test
    void driveLetterCaseDoesNotMatter() {
        assertEquals(Util.canonicalPathKey("d:/a/b.png"), Util.canonicalPathKey("D:\\a\\b.png"));
    }

    @Test
    void unixPathWithoutDriveStaysAsIs() {
        assertEquals("/home/u/a.png", Util.canonicalPathKey("/home/u/a.png"));
    }
}
