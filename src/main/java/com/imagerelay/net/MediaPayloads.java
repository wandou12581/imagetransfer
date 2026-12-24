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
        return new CustomPacketPayload.Type<>(com.imagerelay.Ids.of(MOD_ID, path));
    }

    public record UploadStart(UUID uploadId, String name, int totalBytes, boolean preview, String parentId)
            implements CustomPacketPayload {
        public static final CustomPacketPayload.Type<UploadStart> TYPE = mediaType("media_upload_start");
        public static final StreamCodec<RegistryFriendlyByteBuf, UploadStart> CODEC = StreamCodec.of(
                (buf, p) -> {
                    buf.writeUUID(p.uploadId());
                    buf.writeUtf(p.name() == null ? "" : p.name(), 128);
                    buf.writeInt(p.totalBytes());
                    buf.writeBoolean(p.preview());
                    buf.writeUtf(p.parentId() == null ? "" : p.parentId(), 128);
                },
                buf -> new UploadStart(buf.readUUID(), buf.readUtf(128), buf.readInt(),
                        buf.readBoolean(), buf.readUtf(128)));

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

    /** 只取预览；没有预览时服务端回 Missing，客户端回落原图。 */
    public record PreviewRequest(String mediaId) implements CustomPacketPayload {
        public static final CustomPacketPayload.Type<PreviewRequest> TYPE = mediaType("media_preview");
        public static final StreamCodec<RegistryFriendlyByteBuf, PreviewRequest> CODEC = StreamCodec.of(
                (buf, p) -> buf.writeUtf(p.mediaId() == null ? "" : p.mediaId(), 128),
                buf -> new PreviewRequest(buf.readUtf(128)));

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

    /** 下载开始前的一次性元信息：大小 + 单人限速，供客户端估时。 */
    public record MediaMeta(String mediaId, int totalBytes, int kbpsPerViewer, boolean preview)
            implements CustomPacketPayload {
        public static final CustomPacketPayload.Type<MediaMeta> TYPE = mediaType("media_meta");
        public static final StreamCodec<RegistryFriendlyByteBuf, MediaMeta> CODEC = StreamCodec.of(
                (buf, p) -> {
                    buf.writeUtf(p.mediaId() == null ? "" : p.mediaId(), 128);
                    buf.writeInt(p.totalBytes());
                    buf.writeInt(p.kbpsPerViewer());
                    buf.writeBoolean(p.preview());
                },
                buf -> new MediaMeta(buf.readUtf(128), buf.readInt(), buf.readInt(), buf.readBoolean()));

        @Override
        public CustomPacketPayload.Type<? extends CustomPacketPayload> type() {
            return TYPE;
        }
    }

    /** S2C：通知客户端重载自己的 client.conf（由 /imagerelay client reload 触发）。 */
    public record ClientReload() implements CustomPacketPayload {
        public static final CustomPacketPayload.Type<ClientReload> TYPE = mediaType("client_reload");
        public static final StreamCodec<RegistryFriendlyByteBuf, ClientReload> CODEC = StreamCodec.of(
                (buf, p) -> {
                },
                buf -> new ClientReload());

        @Override
        public CustomPacketPayload.Type<? extends CustomPacketPayload> type() {
            return TYPE;
        }
    }

    /** S2C：服务端转发 /imagerelay client set，让客户端改自己的配置。 */
    public record ClientConfigSet(String key, int value) implements CustomPacketPayload {
        public static final CustomPacketPayload.Type<ClientConfigSet> TYPE = mediaType("client_config_set");
        public static final StreamCodec<RegistryFriendlyByteBuf, ClientConfigSet> CODEC = StreamCodec.of(
                (buf, p) -> {
                    buf.writeUtf(p.key() == null ? "" : p.key(), 64);
                    buf.writeInt(p.value());
                },
                buf -> new ClientConfigSet(buf.readUtf(64), buf.readInt()));

        @Override
        public CustomPacketPayload.Type<? extends CustomPacketPayload> type() {
            return TYPE;
        }
    }

    /** S2C：请求客户端列出它可修改的配置（/imagerelay client list）。 */
    public record ClientConfigList() implements CustomPacketPayload {
        public static final CustomPacketPayload.Type<ClientConfigList> TYPE = mediaType("client_config_list");
        public static final StreamCodec<RegistryFriendlyByteBuf, ClientConfigList> CODEC = StreamCodec.of(
                (buf, p) -> {
                },
                buf -> new ClientConfigList());

        @Override
        public CustomPacketPayload.Type<? extends CustomPacketPayload> type() {
            return TYPE;
        }
    }

    /** S2C：让客户端上传指定本地路径的图片（/imagetransfer upload <path>）。 */
    public record ClientUpload(String path) implements CustomPacketPayload {
        public static final CustomPacketPayload.Type<ClientUpload> TYPE = mediaType("client_upload");
        public static final StreamCodec<RegistryFriendlyByteBuf, ClientUpload> CODEC = StreamCodec.of(
                (buf, p) -> buf.writeUtf(p.path() == null ? "" : p.path(), 512),
                buf -> new ClientUpload(buf.readUtf(512)));

        @Override
        public CustomPacketPayload.Type<? extends CustomPacketPayload> type() {
            return TYPE;
        }
    }

    /** C2S：上传一张皮肤（PNG 字节，单包发送）。 */
    public record SkinUpload(String name, byte[] data) implements CustomPacketPayload {
        public static final CustomPacketPayload.Type<SkinUpload> TYPE = mediaType("skin_upload");
        public static final StreamCodec<RegistryFriendlyByteBuf, SkinUpload> CODEC = StreamCodec.of(
                (buf, p) -> {
                    buf.writeUtf(p.name() == null ? "skin.png" : p.name(), 128);
                    buf.writeByteArray(p.data() == null ? new byte[0] : p.data());
                },
                buf -> new SkinUpload(buf.readUtf(128), buf.readByteArray(1024 * 1024)));

        @Override
        public CustomPacketPayload.Type<? extends CustomPacketPayload> type() {
            return TYPE;
        }
    }

    /** S2C：图床能力通告（只有注册了该载荷的新客户端才会收到）。 */
    public record HostHello(int protocolVersion, boolean active) implements CustomPacketPayload {
        public static final CustomPacketPayload.Type<HostHello> TYPE = mediaType("host_hello");
        public static final StreamCodec<RegistryFriendlyByteBuf, HostHello> CODEC = StreamCodec.of(
                (buf, p) -> {
                    buf.writeInt(p.protocolVersion());
                    buf.writeBoolean(p.active());
                },
                buf -> new HostHello(buf.readInt(), buf.readBoolean()));

        @Override
        public CustomPacketPayload.Type<? extends CustomPacketPayload> type() {
            return TYPE;
        }
    }

    /** S2C：本次上传的图床结果；mode: 0=RELAY（走现有中继），1=HOST（消息带外链）。 */
    public record HostInfo(UUID uploadId, String mediaId, int mode, String shortCode,
                           String previewUrl, String error) implements CustomPacketPayload {
        public static final int MODE_RELAY = 0;
        public static final int MODE_HOST = 1;
        public static final CustomPacketPayload.Type<HostInfo> TYPE = mediaType("host_info");
        public static final StreamCodec<RegistryFriendlyByteBuf, HostInfo> CODEC = StreamCodec.of(
                (buf, p) -> {
                    buf.writeUUID(p.uploadId());
                    buf.writeUtf(p.mediaId() == null ? "" : p.mediaId(), 128);
                    buf.writeInt(p.mode());
                    buf.writeUtf(p.shortCode() == null ? "" : p.shortCode(), 32);
                    buf.writeUtf(p.previewUrl() == null ? "" : p.previewUrl(), 1024);
                    buf.writeUtf(p.error() == null ? "" : p.error(), 256);
                },
                buf -> new HostInfo(buf.readUUID(), buf.readUtf(128), buf.readInt(),
                        buf.readUtf(32), buf.readUtf(1024), buf.readUtf(256)));

        @Override
        public CustomPacketPayload.Type<? extends CustomPacketPayload> type() {
            return TYPE;
        }
    }

    /** C2S：客户端没有生成预览（原图将直接当缩略图外链）。 */
    public record HostNoPreview(UUID uploadId, String mediaId) implements CustomPacketPayload {
        public static final CustomPacketPayload.Type<HostNoPreview> TYPE = mediaType("host_no_preview");
        public static final StreamCodec<RegistryFriendlyByteBuf, HostNoPreview> CODEC = StreamCodec.of(
                (buf, p) -> {
                    buf.writeUUID(p.uploadId());
                    buf.writeUtf(p.mediaId() == null ? "" : p.mediaId(), 128);
                },
                buf -> new HostNoPreview(buf.readUUID(), buf.readUtf(128)));

        @Override
        public CustomPacketPayload.Type<? extends CustomPacketPayload> type() {
            return TYPE;
        }
    }

    /** C2S：按短码查询图床外链。 */
    public record HostLookup(String shortCode) implements CustomPacketPayload {
        public static final CustomPacketPayload.Type<HostLookup> TYPE = mediaType("host_lookup");
        public static final StreamCodec<RegistryFriendlyByteBuf, HostLookup> CODEC = StreamCodec.of(
                (buf, p) -> buf.writeUtf(p.shortCode() == null ? "" : p.shortCode(), 32),
                buf -> new HostLookup(buf.readUtf(32)));

        @Override
        public CustomPacketPayload.Type<? extends CustomPacketPayload> type() {
            return TYPE;
        }
    }

    /** S2C：短码 → 媒体 id / 预览外链 / 原图外链。 */
    public record HostLookupResp(String shortCode, String mediaId, String previewUrl,
                                 String originalUrl, String error) implements CustomPacketPayload {
        public static final CustomPacketPayload.Type<HostLookupResp> TYPE = mediaType("host_lookup_resp");
        public static final StreamCodec<RegistryFriendlyByteBuf, HostLookupResp> CODEC = StreamCodec.of(
                (buf, p) -> {
                    buf.writeUtf(p.shortCode() == null ? "" : p.shortCode(), 32);
                    buf.writeUtf(p.mediaId() == null ? "" : p.mediaId(), 128);
                    buf.writeUtf(p.previewUrl() == null ? "" : p.previewUrl(), 1024);
                    buf.writeUtf(p.originalUrl() == null ? "" : p.originalUrl(), 1024);
                    buf.writeUtf(p.error() == null ? "" : p.error(), 256);
                },
                buf -> new HostLookupResp(buf.readUtf(32), buf.readUtf(128), buf.readUtf(1024),
                        buf.readUtf(1024), buf.readUtf(256)));

        @Override
        public CustomPacketPayload.Type<? extends CustomPacketPayload> type() {
            return TYPE;
        }
    }

    /** C2S：上传前告知本次上传的附加选项（relay-only / 私发时跳过全服提示）。 */
    public record UploadOptions(UUID uploadId, boolean relayOnly, boolean privateSend)
            implements CustomPacketPayload {
        public static final CustomPacketPayload.Type<UploadOptions> TYPE = mediaType("upload_options");
        public static final StreamCodec<RegistryFriendlyByteBuf, UploadOptions> CODEC = StreamCodec.of(
                (buf, p) -> {
                    buf.writeUUID(p.uploadId());
                    buf.writeBoolean(p.relayOnly());
                    buf.writeBoolean(p.privateSend());
                },
                buf -> new UploadOptions(buf.readUUID(), buf.readBoolean(), buf.readBoolean()));

        @Override
        public CustomPacketPayload.Type<? extends CustomPacketPayload> type() {
            return TYPE;
        }
    }

    /** C2S：把一张已上传的图片单独发给目标玩家（只通知目标，不广播）。 */
    public record PrivateImageSend(String targetName, String mediaId, String shortCode, String messageText)
            implements CustomPacketPayload {
        public static final CustomPacketPayload.Type<PrivateImageSend> TYPE = mediaType("private_image_send");
        public static final StreamCodec<RegistryFriendlyByteBuf, PrivateImageSend> CODEC = StreamCodec.of(
                (buf, p) -> {
                    buf.writeUtf(p.targetName() == null ? "" : p.targetName(), 64);
                    buf.writeUtf(p.mediaId() == null ? "" : p.mediaId(), 128);
                    buf.writeUtf(p.shortCode() == null ? "" : p.shortCode(), 32);
                    buf.writeUtf(p.messageText() == null ? "" : p.messageText(), 1024);
                },
                buf -> new PrivateImageSend(buf.readUtf(64), buf.readUtf(128), buf.readUtf(32), buf.readUtf(1024)));

        @Override
        public CustomPacketPayload.Type<? extends CustomPacketPayload> type() {
            return TYPE;
        }
    }

    /** S2C：只发给目标玩家的私聊图片通知。 */
    public record PrivateImageNotice(String senderName, String messageText) implements CustomPacketPayload {
        public static final CustomPacketPayload.Type<PrivateImageNotice> TYPE = mediaType("private_image_notice");
        public static final StreamCodec<RegistryFriendlyByteBuf, PrivateImageNotice> CODEC = StreamCodec.of(
                (buf, p) -> {
                    buf.writeUtf(p.senderName() == null ? "" : p.senderName(), 64);
                    buf.writeUtf(p.messageText() == null ? "" : p.messageText(), 1024);
                },
                buf -> new PrivateImageNotice(buf.readUtf(64), buf.readUtf(1024)));

        @Override
        public CustomPacketPayload.Type<? extends CustomPacketPayload> type() {
            return TYPE;
        }
    }

    /** S2C：私发请求结果，只发给发送者。 */
    public record PrivateImageResult(boolean ok, String targetName, String error) implements CustomPacketPayload {
        public static final CustomPacketPayload.Type<PrivateImageResult> TYPE = mediaType("private_image_result");
        public static final StreamCodec<RegistryFriendlyByteBuf, PrivateImageResult> CODEC = StreamCodec.of(
                (buf, p) -> {
                    buf.writeBoolean(p.ok());
                    buf.writeUtf(p.targetName() == null ? "" : p.targetName(), 64);
                    buf.writeUtf(p.error() == null ? "" : p.error(), 256);
                },
                buf -> new PrivateImageResult(buf.readBoolean(), buf.readUtf(64), buf.readUtf(256)));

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
        PayloadTypeRegistry.playC2S().register(PreviewRequest.TYPE, PreviewRequest.CODEC);
        PayloadTypeRegistry.playC2S().register(SkinUpload.TYPE, SkinUpload.CODEC);
        PayloadTypeRegistry.playS2C().register(UploadResult.TYPE, UploadResult.CODEC);
        PayloadTypeRegistry.playS2C().register(Data.TYPE, Data.CODEC);
        PayloadTypeRegistry.playS2C().register(Missing.TYPE, Missing.CODEC);
        PayloadTypeRegistry.playS2C().register(MediaMeta.TYPE, MediaMeta.CODEC);
        PayloadTypeRegistry.playS2C().register(ClientReload.TYPE, ClientReload.CODEC);
        PayloadTypeRegistry.playS2C().register(ClientConfigSet.TYPE, ClientConfigSet.CODEC);
        PayloadTypeRegistry.playS2C().register(ClientConfigList.TYPE, ClientConfigList.CODEC);
        PayloadTypeRegistry.playS2C().register(ClientUpload.TYPE, ClientUpload.CODEC);
        PayloadTypeRegistry.playC2S().register(HostNoPreview.TYPE, HostNoPreview.CODEC);
        PayloadTypeRegistry.playC2S().register(HostLookup.TYPE, HostLookup.CODEC);
        PayloadTypeRegistry.playC2S().register(UploadOptions.TYPE, UploadOptions.CODEC);
        PayloadTypeRegistry.playC2S().register(PrivateImageSend.TYPE, PrivateImageSend.CODEC);
        PayloadTypeRegistry.playS2C().register(HostHello.TYPE, HostHello.CODEC);
        PayloadTypeRegistry.playS2C().register(HostInfo.TYPE, HostInfo.CODEC);
        PayloadTypeRegistry.playS2C().register(HostLookupResp.TYPE, HostLookupResp.CODEC);
        PayloadTypeRegistry.playS2C().register(PrivateImageNotice.TYPE, PrivateImageNotice.CODEC);
        PayloadTypeRegistry.playS2C().register(PrivateImageResult.TYPE, PrivateImageResult.CODEC);
    }
}
