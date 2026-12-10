package com.imagecache;

import com.imagerelay.net.MediaIds;
import net.fabricmc.loader.api.FabricLoader;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;

/**
 * 调试用自测：在 config/imagetransfer/selftest.flag 存在时，跑一次“下载不存在图片”的失败路径，
 * 并在 2 秒后自动点一次重试，用来验证失败提示与重试逻辑（不参与正常游戏）。
 */
public final class Selftest {

    private static boolean done;
    private static long retryAt;
    private static String testId;
    private static String testToken;

    private Selftest() {
    }

    public static void tick() {
        if (retryAt > 0 && System.currentTimeMillis() >= retryAt) {
            retryAt = 0;
            ImageCacheMod.LOGGER.info("[Selftest] 自动重试 {}", testId);
            ClientCommands.download(testId, testToken);
            return;
        }
        if (done) return;
        if (net.minecraft.client.Minecraft.getInstance().player == null) return;
        Path flag = FabricLoader.getInstance().getConfigDir().resolve("imagetransfer/selftest.flag");
        if (!Files.exists(flag)) return;
        done = true;
        try {
            Files.delete(flag);
        } catch (IOException ignored) {
        }
        testId = "0".repeat(64) + ".png";
        testToken = "selftest" + System.currentTimeMillis();
        Handled.rememberId(testToken, testId);
        Handled.set(testToken, Handled.State.PREVIEW);
        ImageCacheMod.LOGGER.info("[Selftest] 开始失败路径测试 id={}", testId);
        TextMode.reportDownloading(testId, false);
        MediaTransfer.submitSave(testId, MediaIds.urlFor(testId),
                () -> ImageCacheMod.LOGGER.info("[Selftest] 意外成功"),
                reason -> {
                    ImageCacheMod.LOGGER.info("[Selftest] 失败 reason={}", reason);
                    TextMode.reportErrorWithRetry(testId, testToken, "原图已丢失", "/it dl " + testId + " " + testToken);
                    retryAt = System.currentTimeMillis() + 2000;
                });
    }
}
