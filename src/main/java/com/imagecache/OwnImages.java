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

    private static final int LIMIT = 5000;

    public static void add(String id) {
        if (id == null || id.isEmpty()) return;
        synchronized (IDS) {
            if (IDS.size() >= LIMIT) {
                var it = IDS.iterator();
                int drop = IDS.size() - LIMIT + 1;
                while (it.hasNext() && drop-- > 0) {
                    it.next();
                    it.remove();
                }
            }
            IDS.add(id);
        }
    }

    public static boolean contains(String id) {
        return id != null && IDS.contains(id);
    }
}
