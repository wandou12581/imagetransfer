package com.imagerelay;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * key = value + # 注释 的扁平配置。加载时补默认值并回写（注释里带单位）。
 */
public final class RelayConfig {

    // ---- 总开关 ----
    public boolean enabled = true;
    public boolean autoDisableWhenChatImagePresent = true;

    // ---- 存储 ----
    public String storagePath = "image-relay";
    public int maxImageMB = 2;
    public int maxTotalGB = 16;
    public int ttlDays = 30;
    public int maxChunksPerImage = 512;

    // ---- 带宽（服务器出站）----
    public int serverToClientKbps = 1024;
    /** 媒体下载总出口上限（Kbps），0 = 不限。 */
    public int mediaKbpsTotal = 2048;
    /** 单个观看者上限（Kbps），0 = 不限。 */
    public int mediaKbpsPerViewer = 512;
    /** 自动重载检查间隔（秒）；0 = 关闭，只用手动命令。 */
    public int autoReloadSeconds = 0;
    public int perPlayerTotalKbps = 2048;
    public int globalKbps = 16384;
    public int chunkBytes = 16384;
    public boolean slowStart = true;

    // ---- 入站统计 ----
    public int clientToServerWarnKbps = 0;

    // ---- 频率 ----
    public int maxSendsPerMinute = 6;
    public int concurrentUploadsPerPlayer = 2;

    // ---- 提示 ----
    public boolean notifySender = true;
    public int noticeCooldownSeconds = 5;
    public String tooLargeMessage = "图片文件过大（%size% MB），请发送小于 %limit% MB 的图片";
    public String rateLimitedMessage = "发送图片太快了，请 %sec% 秒后再试";
    public String tooManyChunksMessage = "图片分块数量异常，已拒绝";
    public String duplicatePathMessage = "该图片路径已被其他玩家占用，请改名后重发";

    // ---- pin ----
    public List<String> pinGlobs = new ArrayList<>(List.of("*skin*", "*cape*", "*皮肤*"));
    public boolean pinnedUseOriginalName = true;
    public int pinnedNameMaxLen = 64;
    public int pinMaxTotalMB = 256;
    public boolean pinOnlyForOps = false;

    // ---- 皮肤 ----
    public boolean skinEnabled = true;
    public int skinMaxKB = 512;
    public int skinUploadCooldownSeconds = 10;
    public int skinTokenMinutes = 10;
    public int skinTtlDays = 0;
    public int skinMaxTotalMB = 64;
    public int skinMaxPerPlayer = 10;

    // ---- 图床（第三方 API，仅服务端）----
    public boolean imageHostEnabled = false;
    /** multipart | mcp */
    public String imageHostRequestType = "multipart";
    public String imageHostUploadUrl = "";
    /** 多个头用 ; 分隔，占位 {apiKey} / {apiSecret} */
    public String imageHostAuthHeader = "";
    public String imageHostResponseUrlPath = "";
    public String imageHostApiKey = "";
    public String imageHostApiSecret = "";
    public String imageHostProxy = "";
    public String imageHostDirectoryPath = "";
    public String imageHostFormField = "file";
    public String imageHostMcpTool = "upload_image";
    public String imageHostMcpFormat = "original";
    public int imageHostTimeoutMs = 15000;
    public int imageHostMaxAttempts = 3;
    public int imageHostRetryBackoffMs = 1000;
    public int imageHostPublishTimeoutSeconds = 20;
    public int imageHostQueueCapacity = 64;
    public int imageHostHostIndexRetentionDays = 30;

    // ---- 日志 ----
    public String logLevel = "info";
    public boolean logRejectedUploads = true;

    /** 未识别的键，原样保留写回。 */
    private final Map<String, String> unknown = new LinkedHashMap<>();

    public long maxImageBytes() {
        return (long) maxImageMB * 1024L * 1024L;
    }

    public long maxTotalBytes() {
        return (long) maxTotalGB * 1024L * 1024L * 1024L;
    }

    public long pinMaxBytes() {
        return (long) pinMaxTotalMB * 1024L * 1024L;
    }

    public long skinMaxBytes() {
        return (long) skinMaxKB * 1024L;
    }

    public long skinTtlMillis() {
        return (long) skinTtlDays * 24L * 3600L * 1000L;
    }

    public long ttlMillis() {
        return (long) ttlDays * 24L * 3600L * 1000L;
    }

    public boolean imageHostIsMcp() {
        return "mcp".equalsIgnoreCase(imageHostRequestType);
    }

    /** 图床配置是否完整可用；不可用时不会走图床，继续走现有中继。 */
    public boolean imageHostActive() {
        if (!imageHostEnabled) return false;
        if (imageHostUploadUrl == null || imageHostUploadUrl.isBlank()) return false;
        if (imageHostIsMcp()) {
            return imageHostApiKey != null && !imageHostApiKey.isBlank();
        }
        if (!"multipart".equalsIgnoreCase(imageHostRequestType)) return false;
        return imageHostResponseUrlPath != null && !imageHostResponseUrlPath.isBlank();
    }

    public String imageHostConfigProblem() {
        if (!imageHostEnabled) return "未启用";
        if (imageHostUploadUrl == null || imageHostUploadUrl.isBlank()) return "缺少 imageHost.uploadUrl";
        if (!imageHostIsMcp() && !"multipart".equalsIgnoreCase(imageHostRequestType)) {
            return "imageHost.requestType 只能是 multipart 或 mcp";
        }
        if (imageHostIsMcp() && (imageHostApiKey == null || imageHostApiKey.isBlank())) {
            return "缺少 imageHost.apiKey";
        }
        if (!imageHostIsMcp() && (imageHostResponseUrlPath == null || imageHostResponseUrlPath.isBlank())) {
            return "缺少 imageHost.responseUrlPath";
        }
        return "";
    }

    /** 每 tick 的字节预算。 */
    public double bytesPerTick(int kbps) {
        return kbps * 1000.0 / 8.0 / 20.0;
    }

    public static RelayConfig load(Path file) {
        RelayConfig c = new RelayConfig();
        Map<String, String> kv = new LinkedHashMap<>();
        if (Files.exists(file)) {
            try {
                for (String line : Files.readAllLines(file, StandardCharsets.UTF_8)) {
                    String s = line.trim();
                    if (s.isEmpty() || s.startsWith("#") || s.startsWith("//")) continue;
                    int eq = s.indexOf('=');
                    if (eq <= 0) continue;
                    kv.put(s.substring(0, eq).trim(), s.substring(eq + 1).trim());
                }
            } catch (IOException e) {
                ImageRelay.LOGGER.warn("[ImageRelay] 读取配置失败，使用默认值: {}", e.getMessage());
            }
        }
        c.apply(kv);
        c.write(file);
        return c;
    }

    private void apply(Map<String, String> kv) {
        for (Map.Entry<String, String> e : kv.entrySet()) {
            String k = e.getKey();
            String v = e.getValue();
            try {
                switch (k) {
                    case "enabled" -> enabled = bool(v, enabled);
                    case "autoDisableWhenChatImagePresent" -> autoDisableWhenChatImagePresent = bool(v, autoDisableWhenChatImagePresent);
                    case "storagePath" -> storagePath = v;
                    case "maxImageMB" -> maxImageMB = integer(v, maxImageMB);
                    case "maxTotalGB" -> maxTotalGB = integer(v, maxTotalGB);
                    case "ttlDays" -> ttlDays = integer(v, ttlDays);
                    case "maxChunksPerImage" -> maxChunksPerImage = integer(v, maxChunksPerImage);
                    case "serverToClientKbps" -> serverToClientKbps = integer(v, serverToClientKbps);
                    case "mediaKbpsTotal" -> mediaKbpsTotal = integer(v, mediaKbpsTotal);
                    case "mediaKbpsPerViewer" -> mediaKbpsPerViewer = integer(v, mediaKbpsPerViewer);
                    case "autoReloadSeconds" -> autoReloadSeconds = integer(v, autoReloadSeconds);
                    case "perPlayerTotalKbps" -> perPlayerTotalKbps = integer(v, perPlayerTotalKbps);
                    case "globalKbps" -> globalKbps = integer(v, globalKbps);
                    case "chunkBytes" -> chunkBytes = integer(v, chunkBytes);
                    case "slowStart" -> slowStart = bool(v, slowStart);
                    case "clientToServerWarnKbps" -> clientToServerWarnKbps = integer(v, clientToServerWarnKbps);
                    case "maxSendsPerMinute" -> maxSendsPerMinute = integer(v, maxSendsPerMinute);
                    case "concurrentUploadsPerPlayer" -> concurrentUploadsPerPlayer = integer(v, concurrentUploadsPerPlayer);
                    case "notifySender" -> notifySender = bool(v, notifySender);
                    case "noticeCooldownSeconds" -> noticeCooldownSeconds = integer(v, noticeCooldownSeconds);
                    case "tooLargeMessage" -> tooLargeMessage = v;
                    case "rateLimitedMessage" -> rateLimitedMessage = v;
                    case "tooManyChunksMessage" -> tooManyChunksMessage = v;
                    case "duplicatePathMessage" -> duplicatePathMessage = v;
                    case "pinGlobs" -> {
                        pinGlobs = new ArrayList<>();
                        for (String p : v.split(",")) {
                            String t = p.trim();
                            if (!t.isEmpty()) pinGlobs.add(t);
                        }
                    }
                    case "pinnedUseOriginalName" -> pinnedUseOriginalName = bool(v, pinnedUseOriginalName);
                    case "pinnedNameMaxLen" -> pinnedNameMaxLen = integer(v, pinnedNameMaxLen);
                    case "pinMaxTotalMB" -> pinMaxTotalMB = integer(v, pinMaxTotalMB);
                    case "pinOnlyForOps" -> pinOnlyForOps = bool(v, pinOnlyForOps);
                    case "skinEnabled" -> skinEnabled = bool(v, skinEnabled);
                    case "skinMaxKB" -> skinMaxKB = integer(v, skinMaxKB);
                    case "skinUploadCooldownSeconds" -> skinUploadCooldownSeconds = integer(v, skinUploadCooldownSeconds);
                    case "skinTokenMinutes" -> skinTokenMinutes = integer(v, skinTokenMinutes);
                    case "skinTtlDays" -> skinTtlDays = integer(v, skinTtlDays);
                    case "skinMaxTotalMB" -> skinMaxTotalMB = integer(v, skinMaxTotalMB);
                    case "skinMaxPerPlayer" -> skinMaxPerPlayer = integer(v, skinMaxPerPlayer);
                    case "imageHost.enabled" -> imageHostEnabled = bool(v, imageHostEnabled);
                    case "imageHost.requestType" -> imageHostRequestType = v;
                    case "imageHost.uploadUrl" -> imageHostUploadUrl = v;
                    case "imageHost.authHeader" -> imageHostAuthHeader = v;
                    case "imageHost.responseUrlPath" -> imageHostResponseUrlPath = v;
                    case "imageHost.apiKey" -> imageHostApiKey = v;
                    case "imageHost.apiSecret" -> imageHostApiSecret = v;
                    case "imageHost.proxy" -> imageHostProxy = v;
                    case "imageHost.directoryPath" -> imageHostDirectoryPath = v;
                    case "imageHost.formField" -> imageHostFormField = v;
                    case "imageHost.mcpTool" -> imageHostMcpTool = v;
                    case "imageHost.mcpFormat" -> imageHostMcpFormat = v;
                    case "imageHost.timeoutMs" -> imageHostTimeoutMs = integer(v, imageHostTimeoutMs);
                    case "imageHost.maxAttempts" -> imageHostMaxAttempts = integer(v, imageHostMaxAttempts);
                    case "imageHost.retryBackoffMs" -> imageHostRetryBackoffMs = integer(v, imageHostRetryBackoffMs);
                    case "imageHost.publishTimeoutSeconds" -> imageHostPublishTimeoutSeconds = integer(v, imageHostPublishTimeoutSeconds);
                    case "imageHost.queueCapacity" -> imageHostQueueCapacity = integer(v, imageHostQueueCapacity);
                    case "imageHost.hostIndexRetentionDays" -> imageHostHostIndexRetentionDays = integer(v, imageHostHostIndexRetentionDays);
                    case "logLevel" -> logLevel = v;
                    case "logRejectedUploads" -> logRejectedUploads = bool(v, logRejectedUploads);
                    default -> unknown.put(k, v);
                }
            } catch (Exception ex) {
                ImageRelay.LOGGER.warn("[ImageRelay] 配置项 {} = {} 无效，保留默认值", k, v);
            }
        }
        // 夹取到安全范围
        maxImageMB = clamp(maxImageMB, 0, 64);
        maxTotalGB = clamp(maxTotalGB, 1, 4096);
        ttlDays = clamp(ttlDays, 1, 3650);
        maxChunksPerImage = clamp(maxChunksPerImage, 1, 8192);
        serverToClientKbps = clamp(serverToClientKbps, 0, 1_000_000);
        mediaKbpsTotal = clamp(mediaKbpsTotal, 0, 1_000_000);
        mediaKbpsPerViewer = clamp(mediaKbpsPerViewer, 0, 1_000_000);
        autoReloadSeconds = clamp(autoReloadSeconds, 0, 3600);
        perPlayerTotalKbps = clamp(perPlayerTotalKbps, 0, 1_000_000);
        globalKbps = clamp(globalKbps, 0, 10_000_000);
        chunkBytes = clamp(chunkBytes, 3000, 24000);
        // base64 需要 3 的倍数，保证每块都能独立解码
        chunkBytes = chunkBytes - (chunkBytes % 3);
        maxSendsPerMinute = clamp(maxSendsPerMinute, 0, 1000);
        concurrentUploadsPerPlayer = clamp(concurrentUploadsPerPlayer, 1, 32);
        noticeCooldownSeconds = clamp(noticeCooldownSeconds, 0, 3600);
        pinnedNameMaxLen = clamp(pinnedNameMaxLen, 8, 200);
        pinMaxTotalMB = clamp(pinMaxTotalMB, 0, 4096);
        skinMaxKB = clamp(skinMaxKB, 16, 2048);
        skinUploadCooldownSeconds = clamp(skinUploadCooldownSeconds, 0, 600);
        skinTokenMinutes = clamp(skinTokenMinutes, 1, 120);
        skinTtlDays = clamp(skinTtlDays, 0, 3650);
        skinMaxTotalMB = clamp(skinMaxTotalMB, 0, 4096);
        skinMaxPerPlayer = clamp(skinMaxPerPlayer, 1, 500);
        imageHostRequestType = imageHostRequestType == null ? "multipart" : imageHostRequestType.trim();
        if (!"mcp".equalsIgnoreCase(imageHostRequestType)) imageHostRequestType = "multipart";
        else imageHostRequestType = "mcp";
        if (imageHostFormField == null || imageHostFormField.isBlank()) imageHostFormField = "file";
        if (imageHostMcpTool == null || imageHostMcpTool.isBlank()) imageHostMcpTool = "upload_image";
        if (imageHostMcpFormat == null) imageHostMcpFormat = "original";
        imageHostTimeoutMs = clamp(imageHostTimeoutMs, 1000, 120000);
        imageHostMaxAttempts = clamp(imageHostMaxAttempts, 1, 10);
        imageHostRetryBackoffMs = clamp(imageHostRetryBackoffMs, 0, 60000);
        imageHostPublishTimeoutSeconds = clamp(imageHostPublishTimeoutSeconds, 3, 120);
        imageHostQueueCapacity = clamp(imageHostQueueCapacity, 1, 1024);
        imageHostHostIndexRetentionDays = clamp(imageHostHostIndexRetentionDays, 0, 3650);
    }

    public void write(Path file) {
        StringBuilder sb = new StringBuilder();
        sb.append("# ============================================================\n");
        sb.append("#  Image Relay —— 仅服务端          configVersion = 1\n");
        sb.append("#  MC 1.21.1 / Fabric\n");
        sb.append("#  单位：Kbps = 千比特/秒；MB = 1024*1024 字节；GB = 1024^3 字节\n");
        sb.append("#  0 = 不限制；改完执行 /imagerelay reload 生效（storagePath 需重启）\n");
        sb.append("#  缺失的键会自动补默认值并回写；本文件由模组生成，注释请勿删改后依赖\n");
        sb.append("# ============================================================\n\n");

        sb.append("# ---------- 总开关 ----------\n");
        sb.append("# true = 启用中转；false = 完全不注册通道（客户端会一直等直到超时）\n");
        sb.append("enabled = ").append(enabled).append('\n');
        sb.append("# 检测到官方 chatimage 服务端已装时是否自动停用（同通道二选一）\n");
        sb.append("autoDisableWhenChatImagePresent = ").append(autoDisableWhenChatImagePresent).append("\n\n");

        sb.append("# ---------- 存储 ----------\n");
        sb.append("# 相对服务端根目录（eula.txt 所在目录）的存储目录；改动需重启\n");
        sb.append("storagePath = ").append(storagePath).append('\n');
        sb.append("# 单图上限，单位 MB；超过则拒收并私聊提醒发送者\n");
        sb.append("maxImageMB = ").append(maxImageMB).append('\n');
        sb.append("# 磁盘配额，单位 GB；超出后按最久未使用（LRU）淘汰\n");
        sb.append("maxTotalGB = ").append(maxTotalGB).append('\n');
        sb.append("# 保留时长，单位 天；这是上限，不是保证（受 maxTotalGB 约束）\n");
        sb.append("ttlDays = ").append(ttlDays).append('\n');
        sb.append("# 单图分块上限，单位 块；挡住伪造 total 的脏包（2 MB 约 129 块）\n");
        sb.append("maxChunksPerImage = ").append(maxChunksPerImage).append("\n\n");

        sb.append("# ---------- 带宽（服务器出站：server -> client）----------\n");
        sb.append("# 每个观看者每张图的上限，单位 Kbps；1024 = 1 Mbps\n");
        sb.append("serverToClientKbps = ").append(serverToClientKbps).append('\n');
        sb.append("# 同一玩家所有传输会话合计上限，单位 Kbps；0 = 不限制\n");
        sb.append("perPlayerTotalKbps = ").append(perPlayerTotalKbps).append('\n');
        sb.append("# 全服出站总上限，单位 Kbps；0 = 不限制\n");
        sb.append("globalKbps = ").append(globalKbps).append('\n');
        sb.append("# 新媒体下载的总出口上限，单位 Kbps；0 = 不限\n");
        sb.append("mediaKbpsTotal = ").append(mediaKbpsTotal).append('\n');
        sb.append("# 新媒体下载的单人上限，单位 Kbps；0 = 不限\n");
        sb.append("mediaKbpsPerViewer = ").append(mediaKbpsPerViewer).append('\n');
        sb.append("# 自动重载检查间隔（秒），0 = 只用手动命令\n");
        sb.append("autoReloadSeconds = ").append(autoReloadSeconds).append('\n');
        sb.append("# 单块原始字节数，单位 字节（自动取 3 的倍数，base64 后约 ×1.33）\n");
        sb.append("chunkBytes = ").append(chunkBytes).append('\n');
        sb.append("# 慢启动：先发 1 块让客户端立刻显示进度\n");
        sb.append("slowStart = ").append(slowStart).append("\n\n");

        sb.append("# ---------- 入站（只统计，服务端无法让客户端发慢）----------\n");
        sb.append("# 单次上传速率超过该值时打 WARN，单位 Kbps；0 = 不记录\n");
        sb.append("clientToServerWarnKbps = ").append(clientToServerWarnKbps).append("\n\n");

        sb.append("# ---------- 频率限制 ----------\n");
        sb.append("# 每人每分钟最多发图数，单位 张/分钟；0 = 不限制\n");
        sb.append("maxSendsPerMinute = ").append(maxSendsPerMinute).append('\n');
        sb.append("# 每人同时进行的上传数，单位 个\n");
        sb.append("concurrentUploadsPerPlayer = ").append(concurrentUploadsPerPlayer).append("\n\n");

        sb.append("# ---------- 提示（私有系统消息，只发给发送者）----------\n");
        sb.append("notifySender = ").append(notifySender).append('\n');
        sb.append("# 同一玩家同类提醒的冷却，单位 秒；0 = 不冷却\n");
        sb.append("noticeCooldownSeconds = ").append(noticeCooldownSeconds).append('\n');
        sb.append("# 占位符：%size% 实际大小(MB) %limit% 配置上限(MB) %sec% 秒数\n");
        sb.append("tooLargeMessage = ").append(tooLargeMessage).append('\n');
        sb.append("rateLimitedMessage = ").append(rateLimitedMessage).append('\n');
        sb.append("tooManyChunksMessage = ").append(tooManyChunksMessage).append('\n');
        sb.append("duplicatePathMessage = ").append(duplicatePathMessage).append("\n\n");

        sb.append("# ---------- pin（命中 glob 的图片不因 TTL 删除）----------\n");
        sb.append("# 逗号分隔的 glob（* 与 ?，不区分大小写），匹配原始文件名\n");
        sb.append("pinGlobs = ").append(String.join(", ", pinGlobs)).append('\n');
        sb.append("# pin 图是否用原始文件名存盘（pinned/<名称>.<8位哈希>.bin）\n");
        sb.append("pinnedUseOriginalName = ").append(pinnedUseOriginalName).append('\n');
        sb.append("# 文件名主体最大长度，单位 字符\n");
        sb.append("pinnedNameMaxLen = ").append(pinnedNameMaxLen).append('\n');
        sb.append("# pin 图片总量上限，单位 MB；超出后按最旧取消 pin\n");
        sb.append("pinMaxTotalMB = ").append(pinMaxTotalMB).append('\n');
        sb.append("# 仅 OP 的图片自动 pin；false = 所有人都自动 pin（有滥用风险）\n");
        sb.append("pinOnlyForOps = ").append(pinOnlyForOps).append("\n\n");

        sb.append("# ---------- 皮肤 ----------\n");
        sb.append("# 皮肤识别/上传/切换总开关\n");
        sb.append("skinEnabled = ").append(skinEnabled).append('\n');
        sb.append("# 皮肤文件上限，单位 KB\n");
        sb.append("skinMaxKB = ").append(skinMaxKB).append('\n');
        sb.append("# 每玩家上传冷却，单位 秒；0 = 不限制\n");
        sb.append("skinUploadCooldownSeconds = ").append(skinUploadCooldownSeconds).append('\n');
        sb.append("# 皮肤切换链接有效期，单位 分钟\n");
        sb.append("skinTokenMinutes = ").append(skinTokenMinutes).append('\n');
        sb.append("# 皮肤文件保留天数；0 = 永久保留\n");
        sb.append("skinTtlDays = ").append(skinTtlDays).append('\n');
        sb.append("# 皮肤文件总容量上限，单位 MB；0 = 不限\n");
        sb.append("skinMaxTotalMB = ").append(skinMaxTotalMB).append('\n');
        sb.append("# 每人最多保留的皮肤数\n");
        sb.append("skinMaxPerPlayer = ").append(skinMaxPerPlayer).append('\n');

        sb.append("# ---------- 图床（第三方 API，仅服务端）----------\n");
        sb.append("# 以下键只能改配置文件（不能用命令）：\n");
        sb.append("# enabled / requestType / uploadUrl / authHeader / responseUrlPath / apiKey / apiSecret /\n");
        sb.append("# proxy / formField / mcpTool / mcpFormat / directoryPath\n");
        sb.append("# 默认关闭；开启后服务端接收上传再转图床，观看走图床外链，失败回落本地中继\n");
        sb.append("imageHost.enabled = ").append(imageHostEnabled).append('\n');
        sb.append("# 上传协议：multipart（表单上传）| mcp（通过工具调用接口上传）\n");
        sb.append("imageHost.requestType = ").append(imageHostRequestType).append('\n');
        sb.append("# 上传接口地址\n");
        sb.append("imageHost.uploadUrl = ").append(imageHostUploadUrl).append('\n');
        sb.append("# 认证头模板；多个头用 ; 分隔，占位 {apiKey} / {apiSecret}；留空时 mcp 默认 Authorization: Bearer {apiKey}\n");
        sb.append("imageHost.authHeader = ").append(imageHostAuthHeader).append('\n');
        sb.append("# 从 JSON 响应取外链的字段路径（multipart 必填，如 data.url；mcp 默认 result.structuredContent.url）\n");
        sb.append("imageHost.responseUrlPath = ").append(imageHostResponseUrlPath).append('\n');
        sb.append("# API 密钥；仅配置文件，日志不输出、命令 list 不显示\n");
        sb.append("imageHost.apiKey = ").append(imageHostApiKey).append('\n');
        sb.append("# 第二密钥；可为空（认证头占位 {apiSecret} 时使用）\n");
        sb.append("imageHost.apiSecret = ").append(imageHostApiSecret).append('\n');
        sb.append("# 服务端访问图床用的 HTTP(S) 代理，可空（如 http://127.0.0.1:7897）\n");
        sb.append("imageHost.proxy = ").append(imageHostProxy).append('\n');
        sb.append("# multipart 专用：表单文件字段名（默认 file）\n");
        sb.append("imageHost.formField = ").append(imageHostFormField).append('\n');
        sb.append("# ---------- MCP 专用 ----------\n");
        sb.append("# 工具名（保持默认即可）\n");
        sb.append("imageHost.mcpTool = ").append(imageHostMcpTool).append('\n');
        sb.append("# format 参数（默认 original；留空则不传）\n");
        sb.append("imageHost.mcpFormat = ").append(imageHostMcpFormat).append('\n');
        sb.append("# 目标目录（留空=服务端默认）\n");
        sb.append("imageHost.directoryPath = ").append(imageHostDirectoryPath).append('\n');
        sb.append("# 以下运行参数也可用 /imagetransfer server set 修改\n");
        sb.append("imageHost.timeoutMs = ").append(imageHostTimeoutMs).append('\n');
        sb.append("imageHost.maxAttempts = ").append(imageHostMaxAttempts).append('\n');
        sb.append("imageHost.retryBackoffMs = ").append(imageHostRetryBackoffMs).append('\n');
        sb.append("imageHost.publishTimeoutSeconds = ").append(imageHostPublishTimeoutSeconds).append('\n');
        sb.append("imageHost.queueCapacity = ").append(imageHostQueueCapacity).append('\n');
        sb.append("imageHost.hostIndexRetentionDays = ").append(imageHostHostIndexRetentionDays).append('\n');

        sb.append("# ---------- 日志 ----------\n");
        sb.append("logLevel = ").append(logLevel).append('\n');
        sb.append("logRejectedUploads = ").append(logRejectedUploads).append('\n');

        if (!unknown.isEmpty()) {
            sb.append("\n# ---------- 未识别的键（原样保留，可能是旧版或手写错误）----------\n");
            for (Map.Entry<String, String> e : unknown.entrySet()) {
                sb.append(e.getKey()).append(" = ").append(e.getValue()).append('\n');
            }
        }

        try {
            Path parent = file.getParent();
            if (parent != null) Files.createDirectories(parent);
            Files.writeString(file, sb.toString(), StandardCharsets.UTF_8);
        } catch (IOException e) {
            ImageRelay.LOGGER.warn("[ImageRelay] 写配置失败: {}", e.getMessage());
        }
    }

    private static boolean bool(String v, boolean def) {
        String s = v.toLowerCase(Locale.ROOT);
        if (s.equals("true") || s.equals("yes") || s.equals("on") || s.equals("1")) return true;
        if (s.equals("false") || s.equals("no") || s.equals("off") || s.equals("0")) return false;
        return def;
    }

    private static int integer(String v, int def) {
        try {
            return Integer.parseInt(v.trim());
        } catch (NumberFormatException e) {
            return def;
        }
    }

    private static int clamp(int v, int min, int max) {
        return Math.max(min, Math.min(max, v));
    }
}
