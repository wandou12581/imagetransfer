package com.imagerelay.net;

/**
 * 累积一次上传的分块（复刻自 AtomChat，MIT，见 README 署名）。
 * 纯逻辑，可单测分块顺序/越界规则。
 */
public final class MediaUploadBuffer {
    private final int expected;
    private final byte[] data;
    private int written;
    private boolean failed;

    public MediaUploadBuffer(int expectedBytes, int maxBytes) {
        if (expectedBytes <= 0 || expectedBytes > maxBytes) {
            this.expected = 0;
            this.data = new byte[0];
            this.failed = true;
            return;
        }
        this.expected = expectedBytes;
        this.data = new byte[expectedBytes];
    }

    public boolean write(int offset, byte[] chunk) {
        if (failed || chunk == null || chunk.length == 0) {
            failed = true;
            return false;
        }
        if (offset != written || offset < 0 || (long) offset + chunk.length > data.length) {
            failed = true;
            return false;
        }
        System.arraycopy(chunk, 0, data, offset, chunk.length);
        written += chunk.length;
        return true;
    }

    public boolean isComplete() {
        return !failed && written == expected && expected > 0;
    }

    public int size() {
        return written;
    }

    public byte[] bytes() {
        return isComplete() ? data : null;
    }
}
