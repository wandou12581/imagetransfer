package com.imagerelay.net;

import net.fabricmc.fabric.api.networking.v1.PayloadTypeRegistry;
import net.minecraft.network.RegistryFriendlyByteBuf;
import net.minecraft.network.codec.StreamCodec;
import net.minecraft.network.protocol.common.custom.CustomPacketPayload;
import net.minecraft.resources.ResourceLocation;

import java.util.UUID;

/**
 * 服务端托管媒体的自定义载荷（结构参考 AtomChat，MIT，见 README 署名）。
 *
 * <pre>
 * C2S UploadStart(uploadId, name, totalBytes)
 * C2S UploadChunk(uploadId, offset, data)       // 24 KiB/块
 * C2S UploadFinish(uploadId)  → S2C UploadResult(uploadId, mediaId, error)
 * C2S Fetch(mediaId)          → S2C Data(mediaId, offset, totalBytes, data)… 或 Missing
 * </pre>
 */
public final class MediaPayloads {

    public static final String MOD_ID = "image_relay";

    private MediaPayloads() {
    }

    private static <T extends CustomPacketPayload> CustomPacketPayload.Type<T> mediaType(String path) {
        return new CustomPacketPayload.Type<>(ResourceLocation.fromNamespaceAndPath(MOD_ID, path));
    }

    public record UploadStart(UUID uploadId, String name, int totalBytes) implements CustomPacketPayload {
        public static final CustomPacketPayload.Type<UploadStart> TYPE = mediaType("media_upload_start");
        public static final StreamCodec<RegistryFriendlyByteBuf, UploadStart> CODEC = StreamCodec.of(
                (buf, p) -> {
                    buf.writeUUID(p.uploadId());
                    buf.writeUtf(p.name() == null ? "" : p.name(), 128);
                    buf.writeInt(p.totalBytes());
                },
                buf -> new UploadStart(buf.readUUID(), buf.readUtf(128), buf.readInt()));

        @Override
        public CustomPacketPayload.Type<? extends CustomPacketPayload> type() {
            return TYPE;
        }
    }

    public record UploadChunk(UUID uploadId, int offset, byte[] data) implements CustomPacketPayload {
        public static final CustomPacketPayload.Type<UploadChunk> TYPE = mediaType("media_upload_chunk");
        public static final StreamCodec<RegistryFriendlyByteBuf, UploadChunk> CODEC = StreamCodec.of(
                (buf, p) -> {
                    buf.writeUUID(p.uploadId());
                    buf.writeInt(p.offset());
                    buf.writeByteArray(p.data());
                },
                buf -> new UploadChunk(buf.readUUID(), buf.readInt(), buf.readByteArray(MediaIds.CHUNK_BYTES)));

        @Override
        public CustomPacketPayload.Type<? extends CustomPacketPayload> type() {
            return TYPE;
        }
    }

    public record UploadFinish(UUID uploadId) implements CustomPacketPayload {
        public static final CustomPacketPayload.Type<UploadFinish> TYPE = mediaType("media_upload_finish");
        public static final StreamCodec<RegistryFriendlyByteBuf, UploadFinish> CODEC = StreamCodec.of(
                (buf, p) -> buf.writeUUID(p.uploadId()),
                buf -> new UploadFinish(buf.readUUID()));

        @Override
        public CustomPacketPayload.Type<? extends CustomPacketPayload> type() {
            return TYPE;
        }
    }

    public record UploadResult(UUID uploadId, String mediaId, String error) implements CustomPacketPayload {
        public static final CustomPacketPayload.Type<UploadResult> TYPE = mediaType("media_upload_result");
        public static final StreamCodec<RegistryFriendlyByteBuf, UploadResult> CODEC = StreamCodec.of(
                (buf, p) -> {
                    buf.writeUUID(p.uploadId());
                    buf.writeUtf(p.mediaId() == null ? "" : p.mediaId(), 128);
                    buf.writeUtf(p.error() == null ? "" : p.error(), 64);
                },
                buf -> new UploadResult(buf.readUUID(), buf.readUtf(128), buf.readUtf(64)));

        @Override
        public CustomPacketPayload.Type<? extends CustomPacketPayload> type() {
            return TYPE;
        }
    }

    public record Fetch(String mediaId) implements CustomPacketPayload {
        public static final CustomPacketPayload.Type<Fetch> TYPE = mediaType("media_fetch");
        public static final StreamCodec<RegistryFriendlyByteBuf, Fetch> CODEC = StreamCodec.of(
                (buf, p) -> buf.writeUtf(p.mediaId() == null ? "" : p.mediaId(), 128),
                buf -> new Fetch(buf.readUtf(128)));

        @Override
        public CustomPacketPayload.Type<? extends CustomPacketPayload> type() {
            return TYPE;
        }
    }

    public record Data(String mediaId, int offset, int totalBytes, byte[] data) implements CustomPacketPayload {
        public static final CustomPacketPayload.Type<Data> TYPE = mediaType("media_data");
        public static final StreamCodec<RegistryFriendlyByteBuf, Data> CODEC = StreamCodec.of(
                (buf, p) -> {
                    buf.writeUtf(p.mediaId() == null ? "" : p.mediaId(), 128);
                    buf.writeInt(p.offset());
                    buf.writeInt(p.totalBytes());
                    buf.writeByteArray(p.data());
                },
                buf -> new Data(buf.readUtf(128), buf.readInt(), buf.readInt(),
                        buf.readByteArray(MediaIds.CHUNK_BYTES)));

        @Override
        public CustomPacketPayload.Type<? extends CustomPacketPayload> type() {
            return TYPE;
        }
    }

    public record Missing(String mediaId) implements CustomPacketPayload {
        public static final CustomPacketPayload.Type<Missing> TYPE = mediaType("media_missing");
        public static final StreamCodec<RegistryFriendlyByteBuf, Missing> CODEC = StreamCodec.of(
                (buf, p) -> buf.writeUtf(p.mediaId() == null ? "" : p.mediaId(), 128),
                buf -> new Missing(buf.readUtf(128)));

        @Override
        public CustomPacketPayload.Type<? extends CustomPacketPayload> type() {
            return TYPE;
        }
    }

    public static void registerCodecs() {
        PayloadTypeRegistry.playC2S().register(UploadStart.TYPE, UploadStart.CODEC);
        PayloadTypeRegistry.playC2S().register(UploadChunk.TYPE, UploadChunk.CODEC);
        PayloadTypeRegistry.playC2S().register(UploadFinish.TYPE, UploadFinish.CODEC);
        PayloadTypeRegistry.playC2S().register(Fetch.TYPE, Fetch.CODEC);
        PayloadTypeRegistry.playS2C().register(UploadResult.TYPE, UploadResult.CODEC);
        PayloadTypeRegistry.playS2C().register(Data.TYPE, Data.CODEC);
        PayloadTypeRegistry.playS2C().register(Missing.TYPE, Missing.CODEC);
    }
}
