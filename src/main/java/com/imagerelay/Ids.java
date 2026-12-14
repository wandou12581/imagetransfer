package com.imagerelay;

import net.minecraft.resources.ResourceLocation;

/** 跨版本构造 ResourceLocation（1.20.5 用构造器，1.21+ 用 fromNamespaceAndPath）。 */
public final class Ids {

    private Ids() {
    }

    public static ResourceLocation of(String namespace, String path) {
        return IdsBackend.of(namespace, path);
    }
}
