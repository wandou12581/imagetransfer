package com.imagecache;

import net.minecraft.client.Minecraft;

import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicLong;

/**
 * ChatImage 模式：每条图片消息后面补一行绿色 [下载图片]。
 * 2 秒内同一个 id 只加一次，避免重复投递/历史重放时刷屏；自己发的图不加。
 */
public final class ChatImageButtons {

    private static final Map<String, Long> LAST = new ConcurrentHashMap<>();
    private static final AtomicLong SEQ = new AtomicLong();
    private static final long WINDOW_MS = 2000L;

    private ChatImageButtons() {
    }

    /** 清理超过去重窗口的记录，防止 map 无限增长。 */
    public static void cleanup() {
        cleanup(System.currentTimeMillis());
    }

    private static void cleanup(long now) {
        LAST.entrySet().removeIf(e -> now - e.getValue() > WINDOW_MS);
    }

    public static void add(String id) {
        if (id == null || id.isEmpty()) return;
        if (OwnImages.contains(id)) return;
        long now = System.currentTimeMillis();
        Long last = LAST.get(id);
        if (last != null && now - last < WINDOW_MS) return;
        if (LAST.size() > 2000) cleanup(now);
        LAST.put(id, now);
        String token = "c" + Long.toHexString(SEQ.incrementAndGet())
                + Integer.toHexString((int) (Math.random() * 0xFFFF));
        Handled.rememberId(token, id);
        // ChatImage 模式下预览是自动拉的，消息到达即视为“预览已接收”，允许点一次下载原图
        Handled.set(token, Handled.State.PREVIEW);
        Minecraft mc = Minecraft.getInstance();
        mc.execute(() -> {
            if (mc.player == null) return;
            mc.player.displayClientMessage(TextMode.downloadButton(id, token), false);
        });
    }
}
