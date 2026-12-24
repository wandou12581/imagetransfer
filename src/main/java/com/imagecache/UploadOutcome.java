package com.imagecache;

import com.imagerelay.net.MediaIds;

/** 一次上传的最终结果：旧中继（mediaId）或图床外链（shortCode + previewUrl）。 */
public final class UploadOutcome {

    public final boolean ok;
    public final String mediaId;
    public final String shortCode;
    public final String previewUrl;
    public final String error;

    private UploadOutcome(boolean ok, String mediaId, String shortCode, String previewUrl, String error) {
        this.ok = ok;
        this.mediaId = mediaId == null ? "" : mediaId;
        this.shortCode = shortCode == null ? "" : shortCode;
        this.previewUrl = previewUrl == null ? "" : previewUrl;
        this.error = error == null ? "" : error;
    }

    public static UploadOutcome fail(String error) {
        return new UploadOutcome(false, "", "", "", error);
    }

    public static UploadOutcome relay(String mediaId) {
        return new UploadOutcome(true, mediaId, "", "", "");
    }

    public static UploadOutcome host(String mediaId, String shortCode, String previewUrl) {
        return new UploadOutcome(true, mediaId, shortCode, previewUrl, "");
    }

    public boolean isHost() {
        return ok && !shortCode.isEmpty() && !previewUrl.isEmpty();
    }

    /** 聊天里 CICode 的 url 值（host 模式带 #it=短码）。 */
    public String urlValue() {
        if (isHost()) {
            String sep = previewUrl.contains("#") ? "&" : "#";
            return previewUrl + sep + "it=" + shortCode;
        }
        return MediaIds.urlFor(mediaId);
    }

    /** 单张图的 CICode 文本。 */
    public String chatText() {
        if (!ok) return "";
        return "[[CICode,url=" + urlValue() + ",name=图片]]";
    }
}
