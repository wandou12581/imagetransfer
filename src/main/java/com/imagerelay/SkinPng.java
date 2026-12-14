package com.imagerelay;

/** 皮肤 PNG 的轻量识别：只读文件头，不解码像素。 */
public final class SkinPng {

    private SkinPng() {
    }

    /** @return {宽,高}；不是 PNG 或尺寸不是 64×64/128×128 时返回 null。 */
    public static int[] dims(byte[] data) {
        if (data == null || data.length < 33) return null;
        int[] sig = {0x89, 0x50, 0x4E, 0x47, 0x0D, 0x0A, 0x1A, 0x0A};
        for (int i = 0; i < sig.length; i++) {
            if ((data[i] & 0xFF) != sig[i]) return null;
        }
        // 第一个块必须是 IHDR
        if (data[12] != 'I' || data[13] != 'H' || data[14] != 'D' || data[15] != 'R') return null;
        int w = readInt(data, 16);
        int h = readInt(data, 20);
        if ((w == 64 && h == 64) || (w == 128 && h == 128)) return new int[]{w, h};
        return null;
    }

    /** 是否 APNG（含 acTL 块）；APNG 不当皮肤处理。 */
    public static boolean isAnimated(byte[] data) {
        if (data == null) return false;
        int limit = Math.min(data.length - 4, 8192);
        for (int i = 8; i < limit; i++) {
            if (data[i] == 'a' && data[i + 1] == 'c' && data[i + 2] == 'T' && data[i + 3] == 'L') {
                return true;
            }
        }
        return false;
    }

    private static int readInt(byte[] d, int off) {
        return ((d[off] & 0xFF) << 24) | ((d[off + 1] & 0xFF) << 16)
                | ((d[off + 2] & 0xFF) << 8) | (d[off + 3] & 0xFF);
    }
}
