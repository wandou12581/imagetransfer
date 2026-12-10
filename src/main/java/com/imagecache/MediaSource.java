package com.imagecache;

import java.util.function.Consumer;

/**
 * 「取图来源」抽象，为以后的外接图床预留（当前不实现任何网络逻辑）。
 *
 * <p>现有链路：本地缓存 → 服务端中继（image_relay 协议）。
 * 以后可加 {@code HttpHostSource}：从自建图床/CDN 拉取同一张图，
 * 消息格式不变（仍是 {@code file:///image_relay/<id>}），只是字节来源多一个。</p>
 *
 * <p>约定：{@link #fetch} 回调只在客户端主线程调用；失败原因用短字符串
 * （missing / timeout / disk_full / http_404 …）交给 UI 翻译。</p>
 */
public interface MediaSource {

    /** 这个 id 是否可能从本来源取到（用于快速回退）。 */
    boolean available(String mediaId);

    /** 取字节；preview=true 表示只要预览图。 */
    void fetch(String mediaId, boolean preview, Consumer<byte[]> ok, Consumer<String> fail);
}
