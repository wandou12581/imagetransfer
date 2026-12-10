package com.imagecache;

import java.util.Collections;
import java.util.LinkedHashSet;
import java.util.Set;

/**
 * 本次会话里“我自己上传过”的 mediaId。用于文本模式：自己发的图不弹 [接收]/[拒收]。
 * 只在内存里，进出游戏即清空。
 */
public final class OwnImages {

    private static final Set<String> IDS = Collections.synchronizedSet(new LinkedHashSet<>());

    private OwnImages() {
    }

    public static void add(String id) {
        if (id != null && !id.isEmpty()) IDS.add(id);
    }

    public static boolean contains(String id) {
        return id != null && IDS.contains(id);
    }
}
