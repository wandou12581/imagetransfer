package com.imagerelay;

import net.minecraft.resources.ResourceLocation;

/** 1.20.5/1.20.6 的 ResourceLocation 构造（构造器 public）。 */
public final class IdsBackend {

    private IdsBackend() {
    }

    public static ResourceLocation of(String namespace, String path) {
        return new ResourceLocation(namespace, path);
    }
}
