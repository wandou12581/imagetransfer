package com.imagerelay;

import net.fabricmc.loader.api.FabricLoader;
import net.minecraft.server.level.ServerPlayer;

import java.nio.file.Path;
import java.util.function.Supplier;

/**
 * FabricTailor 的可选桥接：只用反射调用公开 API，不打包、不抄实现（LGPL-3.0）。
 * 同时兼容：
 *   2.5.0  → SkinFetcher.setSkinFromFile(String, boolean) + SkinCommand.setSkin(player, Supplier<Property>)
 *   新版   → SkinFetcher.setSkinFromFileResult(String, boolean) + SkinCommand.setSkinResult(player, Supplier<FetchResult>)
 */
public final class SkinTailor {

    private SkinTailor() {
    }

    public static boolean available() {
        return FabricLoader.getInstance().isModLoaded("fabrictailor");
    }

    public static boolean apply(ServerPlayer player, Path file, boolean slim) {
        if (!available()) return false;
        try {
            Class<?> fetcher = Class.forName("org.samo_lego.fabrictailor.util.SkinFetcher");
            Class<?> command = Class.forName("org.samo_lego.fabrictailor.command.SkinCommand");

            // 新版 API
            try {
                var load = fetcher.getMethod("setSkinFromFileResult", String.class, boolean.class);
                var setResult = command.getMethod("setSkinResult", ServerPlayer.class, Supplier.class);
                Supplier<Object> provider = () -> invoke(load, file, slim);
                setResult.invoke(null, player, provider);
                return true;
            } catch (NoSuchMethodException ignored) {
                // 落到 2.5.x
            }

            var load = fetcher.getMethod("setSkinFromFile", String.class, boolean.class);
            var setSkin = command.getMethod("setSkin", ServerPlayer.class, Supplier.class);
            Supplier<Object> provider = () -> invoke(load, file, slim);
            setSkin.invoke(null, player, provider);
            return true;
        } catch (Throwable t) {
            ImageRelay.LOGGER.warn("[ImageTransfer] 无法调用 FabricTailor: {}", t.toString());
            return false;
        }
    }

    private static Object invoke(java.lang.reflect.Method m, Path file, boolean slim) {
        try {
            return m.invoke(null, file.toString(), slim);
        } catch (Throwable t) {
            ImageRelay.LOGGER.warn("[ImageTransfer] FabricTailor 读取皮肤失败: {}", t.toString());
            return null;
        }
    }
}
