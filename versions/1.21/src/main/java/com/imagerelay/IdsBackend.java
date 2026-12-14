package com.imagerelay;

import net.minecraft.resources.ResourceLocation;

/** 1.21+ 的 ResourceLocation 构造。 */
public final class IdsBackend {

    private IdsBackend() {
    }

    public static ResourceLocation of(String namespace, String path) {
        return ResourceLocation.fromNamespaceAndPath(namespace, path);
    }
}
