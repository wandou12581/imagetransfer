package com.imagecache;

import net.minecraft.ChatFormatting;
import net.minecraft.client.Minecraft;
import net.minecraft.network.chat.Component;
import net.minecraft.network.chat.MutableComponent;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicLong;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** 图床外链消息的解析与交互（CICode 的 URL 里带 #it=短码 标记）。 */
public final class HostChat {

    public static final class Ref {
        public final int start;
        public final int end;
        public final String rawUrl;
        public final String cleanUrl;
        public final String shortCode;

        Ref(int start, int end, String rawUrl, String cleanUrl, String shortCode) {
            this.start = start;
            this.end = end;
            this.rawUrl = rawUrl;
            this.cleanUrl = cleanUrl;
            this.shortCode = shortCode;
        }
    }

    private static final Pattern CICODE = Pattern.compile("\\[\\[CICode,([^\\]]*?)\\]\\]", Pattern.DOTALL);
    private static final Pattern URL_ATTR = Pattern.compile("(?:^|,)\\s*url=([^,\\]]+)");
    private static final AtomicLong SEQ = new AtomicLong();
    private static final Map<String, String> URL_TO_SHORT = new ConcurrentHashMap<>();
    private static final Map<String, Long> LAST_FAIL = new ConcurrentHashMap<>();
    private static final Map<String, Long> LAST_BUTTON = new ConcurrentHashMap<>();
    private static final long WINDOW_MS = 3000L;
    private static final long BUTTON_WINDOW_MS = 2000L;

    private HostChat() {
    }

    public static String nextToken() {
        return "h" + Long.toHexString(SEQ.incrementAndGet()) + Integer.toHexString((int) (Math.random() * 0xFFFF));
    }

    /** 找出文本里所有带 #it=短码 / &it=短码 的 CICode。 */
    public static List<Ref> parseRefs(String text) {
        List<Ref> out = new ArrayList<>();
        if (text == null || !text.contains("CICode")) return out;
        Matcher m = CICODE.matcher(text);
        while (m.find()) {
            String inner = m.group(1);
            Matcher um = URL_ATTR.matcher(inner);
            if (!um.find()) continue;
            String rawUrl = um.group(1).trim();
            int pos = rawUrl.indexOf("#it=");
            if (pos < 0) pos = rawUrl.indexOf("&it=");
            if (pos < 0) continue;
            int vs = pos + 4;
            int ve = vs;
            while (ve < rawUrl.length()) {
                char c = rawUrl.charAt(ve);
                if ((c >= 'a' && c <= 'z') || (c >= 'A' && c <= 'Z') || (c >= '0' && c <= '9')) ve++;
                else break;
            }
            if (ve - vs < 4 || ve - vs > 16) continue;
            String sc = rawUrl.substring(vs, ve);
            String clean = rawUrl.substring(0, pos);
            out.add(new Ref(m.start(), m.end(), rawUrl, clean, sc));
        }
        return out;
    }

    public static boolean hasHostMessage(String text) {
        return !parseRefs(text).isEmpty();
    }

    /** ChatImage 模式：1 参 addMessage 时登记 URL→短码，并单独发一行 [下载原图]（不改消息组件，避开 ChatImage 重建）。 */
    public static void noteMessage(String text) {
        List<Ref> refs = parseRefs(text);
        if (refs.isEmpty()) return;
        long now = System.currentTimeMillis();
        for (Ref r : refs) {
            URL_TO_SHORT.put(r.rawUrl, r.shortCode);
            URL_TO_SHORT.put(r.cleanUrl, r.shortCode);
            if (HostManager.isOwnShortCode(r.shortCode)) continue;
            Long last = LAST_BUTTON.get(r.shortCode);
            if (last != null && now - last < BUTTON_WINDOW_MS) continue;
            if (LAST_BUTTON.size() > 2000) {
                LAST_BUTTON.entrySet().removeIf(e -> now - e.getValue() > BUTTON_WINDOW_MS);
            }
            LAST_BUTTON.put(r.shortCode, now);
            String token = nextToken();
            Handled.set(token, Handled.State.PREVIEW);
            Minecraft mc = Minecraft.getInstance();
            mc.execute(() -> {
                if (mc.player == null) return;
                mc.player.displayClientMessage(TextMode.downloadHostButton(r.shortCode, token), false);
            });
        }
    }

    /** 纯文本模式的一行：灰白 [图片 短码] + [接收][原图][拒收]（自己发的显示“你发送的”）。 */
    public static MutableComponent textLine(String shortCode, String token, boolean own) {
        MutableComponent line = Component.literal("[图片 " + shortCode + "] ").withStyle(ChatFormatting.GRAY);
        if (own) {
            line.append(Component.literal("（你发送的）").withStyle(ChatFormatting.AQUA));
            return line;
        }
        line.append(com.imagerelay.Ui.runCommandButton("[接收]", ChatFormatting.GREEN,
                "/it haccept " + shortCode + " " + token, "下载预览（较快）"));
        line.append(Component.literal(" "));
        line.append(com.imagerelay.Ui.runCommandButton("[原图]", ChatFormatting.AQUA,
                "/it hfull " + shortCode + " " + token, "下载完整原图（较慢、较大）"));
        line.append(Component.literal(" "));
        line.append(com.imagerelay.Ui.runCommandButton("[拒收]", ChatFormatting.RED,
                "/it hreject " + shortCode + " " + token, "不下载这张图"));
        return line;
    }

    /** ChatImage HTTP 加载失败（ClientStorage.AddImageError 钩子）→ 聊天栏提示 + [重试]。 */
    public static void onPreviewLoadFailed(String url) {
        if (url == null) return;
        String sc = URL_TO_SHORT.get(url);
        if (sc == null) {
            int h = url.indexOf('#');
            if (h > 0) sc = URL_TO_SHORT.get(url.substring(0, h));
        }
        if (sc == null) {
            int a = url.indexOf("&it=");
            if (a > 0) sc = URL_TO_SHORT.get(url.substring(0, a));
        }
        if (sc == null) return;
        long now = System.currentTimeMillis();
        Long last = LAST_FAIL.get(sc);
        if (last != null && now - last < WINDOW_MS) return;
        LAST_FAIL.put(sc, now);
        final String code = sc;
        Minecraft.getInstance().execute(() -> TextMode.reportHostLoadFailed(code, nextToken()));
    }

    /** /it hretry：重新加载图片（先重试图床，失败回落服务端）。 */
    public static void retryLoading(String shortCode) {
        TextMode.reportHostReloading();
        HostManager.lookup(shortCode, info -> {
            if (info == null || !info.ok()) {
                TextMode.reportHostLoadFailed(shortCode, nextToken());
                return;
            }
            String previewUrl = !info.previewUrl.isEmpty() ? info.previewUrl : info.originalUrl;
            if (previewUrl.isEmpty()) {
                TextMode.reportHostLoadFailed(shortCode, nextToken());
                return;
            }
            String sep = previewUrl.contains("#") ? "&" : "#";
            String raw = previewUrl + sep + "it=" + shortCode;
            URL_TO_SHORT.put(raw, shortCode);
            URL_TO_SHORT.put(previewUrl, shortCode);
            HostManager.rememberUrls(info.mediaId, info.previewUrl, info.originalUrl);
            String token = nextToken();
            final String rawUrl = raw;
            MediaTransfer.submit(info.mediaId, raw, true, () -> {
                var player = Minecraft.getInstance().player;
                if (player != null) {
                    player.displayClientMessage(Component.literal(
                            "[[CICode,url=" + rawUrl + ",name=图片]]"), false);
                }
            }, reason -> {
                if ("missing".equals(reason)) {
                    TextMode.reportHostLost(shortCode);
                } else {
                    TextMode.reportHostLoadFailed(shortCode, token);
                }
            });
        });
    }

    public static void cleanup() {
        long now = System.currentTimeMillis();
        LAST_FAIL.entrySet().removeIf(e -> now - e.getValue() > 30_000L);
        LAST_BUTTON.entrySet().removeIf(e -> now - e.getValue() > BUTTON_WINDOW_MS);
    }
}
