package com.imagecache;

import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/**
 * 文本模式每条消息的处理状态。
 *
 * <pre>
 * PENDING --接收--> PREVIEW --原图--> FULL
 *    |                  |
 *    +----拒收----> REJECTED（终态，所有按钮都变“重复操作”）
 * </pre>
 *
 * 接收后仍可点“原图”升级；拒收后不再允许任何下载。
 */
public final class Handled {

    public enum State {
        PREVIEW, FULL, REJECTED
    }

    private static final Map<String, State> STATES = new ConcurrentHashMap<>();
    private static final Map<String, Long> DEADLINES = new ConcurrentHashMap<>();
    private static final java.util.Set<String> DOWNLOADING = ConcurrentHashMap.newKeySet();
    private static final java.util.Set<String> TRACKED = ConcurrentHashMap.newKeySet();
    private static final int LIMIT = 5000;

    private Handled() {
    }

    /** 每条新消息调用：登记超时。0 秒表示不限时。 */
    public static void track(String token, String id) {
        int seconds = ImageCacheMod.CONFIG == null ? 0 : ImageCacheMod.CONFIG.textModeTimeoutSeconds;
        if (seconds <= 0) return;
        TRACKED.add(token);
        DEADLINES.put(token, System.currentTimeMillis() + seconds * 1000L);
    }

    public static State state(String token) {
        return token == null ? null : STATES.get(token);
    }

    public static void set(String token, State state) {
        if (token == null) return;
        STATES.put(token, state);
        DEADLINES.remove(token);
        IDS.remove(token);
        if (STATES.size() > LIMIT) {
            var it = STATES.keySet().iterator();
            int drop = STATES.size() - LIMIT;
            while (it.hasNext() && drop-- > 0) {
                String evicted = it.next();
                it.remove();
                DEADLINES.remove(evicted);
                IDS.remove(evicted);
                DOWNLOADING.remove(evicted);
            }
        }
    }

    /** 每秒调用一次：把到期且仍 PENDING 的消息按配置结算。 */
    public static void tick() {
        long now = System.currentTimeMillis();
        for (var it = DEADLINES.entrySet().iterator(); it.hasNext(); ) {
            var e = it.next();
            if (e.getValue() > now) continue;
            it.remove();
            String token = e.getKey();
            if (STATES.containsKey(token)) continue;
            String action = ImageCacheMod.CONFIG == null ? "reject" : ImageCacheMod.CONFIG.textModeTimeoutAction;
            TextMode.reportTimeout();
            if ("accept".equalsIgnoreCase(action)) {
                String id = lastId(token);
                STATES.put(token, State.PREVIEW);
                if (id.startsWith("host:")) {
                    String shortCode = id.substring("host:".length());
                    TextMode.reportDownloading(shortCode, true);
                    ClientCommands.acceptInternalHost(shortCode);
                } else {
                    TextMode.reportDownloading(id, true);
                    ClientCommands.acceptInternal(id);
                }
            } else {
                IDS.remove(token);
                STATES.put(token, State.REJECTED);
            }
        }
    }

    // 超时需要知道 id：track 时按 token 单独存
    private static final Map<String, String> IDS = new ConcurrentHashMap<>();

    public static void rememberId(String token, String id) {
        if (IDS.size() > LIMIT) IDS.clear();
        IDS.put(token, id);
    }

    private static String lastId(String token) {
        String id = IDS.remove(token);
        return id == null ? "" : id;
    }

    public static void clear() {
        STATES.clear();
        DEADLINES.clear();
        IDS.clear();
        DOWNLOADING.clear();
        TRACKED.clear();
    }

    public static String status() {
        return "已处理=" + STATES.size();
    }

    public static void markDownloading(String token) {
        if (token == null) return;
        DOWNLOADING.add(token);
        // 下载期间暂停消息超时，避免下到一半被判“已超时”
        DEADLINES.remove(token);
    }

    public static boolean isDownloading(String token) {
        return token != null && DOWNLOADING.contains(token);
    }

    public static void endDownloading(String token) {
        if (token == null) return;
        DOWNLOADING.remove(token);
        // 失败后没有终态时重新计时，给玩家重试窗口
        if (!STATES.containsKey(token) && TRACKED.contains(token)) {
            int seconds = ImageCacheMod.CONFIG == null ? 0 : ImageCacheMod.CONFIG.textModeTimeoutSeconds;
            if (seconds > 0) {
                DEADLINES.put(token, System.currentTimeMillis() + seconds * 1000L);
            }
        }
    }
}
