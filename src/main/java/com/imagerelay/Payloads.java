package com.imagerelay;

import net.minecraft.network.RegistryFriendlyByteBuf;
import net.minecraft.network.codec.ByteBufCodecs;
import net.minecraft.network.codec.StreamCodec;
import net.minecraft.network.protocol.common.custom.CustomPacketPayload;
import net.minecraft.resources.ResourceLocation;

/**
 * ChatImage 的三条通道（1.20.5+ 的 CustomPayload 形式）。
 * 我们只按协议重写，不引用 ChatImage 的代码。
 */
public final class Payloads {

    private Payloads() {
    }

    /** C2S：图片分块，载荷是一个 JSON 字符串。 */
    public record FileChunk(String json) implements CustomPacketPayload {
        public static final CustomPacketPayload.Type<FileChunk> TYPE =
                new CustomPacketPayload.Type<>(ResourceLocation.fromNamespaceAndPath("chatimage", "file_channel"));
        public static final StreamCodec<RegistryFriendlyByteBuf, FileChunk> CODEC =
                StreamCodec.composite(ByteBufCodecs.STRING_UTF8, FileChunk::json, FileChunk::new);

        @Override
        public CustomPacketPayload.Type<? extends CustomPacketPayload> type() {
            return TYPE;
        }
    }

    /**
     * 旧命名：ChatImage 1.4.7（ChatImageCode 0.12.2）的 FileChannelPacket 实际用的 ID 是
     * chatimage:get_file_channel。两个 ID 都要收，否则 1.4.7 客户端的上传会被当成未知通道丢掉。
     */
    public record FileChunkLegacy(String json) implements CustomPacketPayload {
        public static final CustomPacketPayload.Type<FileChunkLegacy> TYPE =
                new CustomPacketPayload.Type<>(ResourceLocation.fromNamespaceAndPath("chatimage", "get_file_channel"));
        public static final StreamCodec<RegistryFriendlyByteBuf, FileChunkLegacy> CODEC =
                StreamCodec.composite(ByteBufCodecs.STRING_UTF8, FileChunkLegacy::json, FileChunkLegacy::new);

        @Override
        public CustomPacketPayload.Type<? extends CustomPacketPayload> type() {
            return TYPE;
        }
    }

    /** 双向：客户端问 "url"，服务端答 "null->url" / "true->url"。 */
    public record FileInfo(String message) implements CustomPacketPayload {
        public static final CustomPacketPayload.Type<FileInfo> TYPE =
                new CustomPacketPayload.Type<>(ResourceLocation.fromNamespaceAndPath("chatimage", "file_info"));
        public static final StreamCodec<RegistryFriendlyByteBuf, FileInfo> CODEC =
                StreamCodec.composite(ByteBufCodecs.STRING_UTF8, FileInfo::message, FileInfo::new);

        @Override
        public CustomPacketPayload.Type<? extends CustomPacketPayload> type() {
            return TYPE;
        }
    }

    /** S2C：图片分块回传。 */
    public record DownloadChunk(String json) implements CustomPacketPayload {
        public static final CustomPacketPayload.Type<DownloadChunk> TYPE =
                new CustomPacketPayload.Type<>(
                        ResourceLocation.fromNamespaceAndPath("chatimage", "download_file_channel"));
        public static final StreamCodec<RegistryFriendlyByteBuf, DownloadChunk> CODEC =
                StreamCodec.composite(ByteBufCodecs.STRING_UTF8, DownloadChunk::json, DownloadChunk::new);

        @Override
        public CustomPacketPayload.Type<? extends CustomPacketPayload> type() {
            return TYPE;
        }
    }
}
