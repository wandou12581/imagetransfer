package com.imagerelay;

import java.io.BufferedOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.io.SequenceInputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.Base64;
import java.util.Collections;
import java.util.List;

/**
 * 把 ChatImage 传来的 base64 分块合并成原始字节。
 * 注意：分块的 base64 边界不保证 4 字节对齐，所以必须先拼接再整体解码。
 */
public final class ImageMerger {

    private ImageMerger() {
    }

    public record Result(long size, String hash) {
    }

    public static Result merge(List<Path> parts, Path tmp) throws IOException {
        List<InputStream> streams = new ArrayList<>(parts.size());
        try {
            for (Path p : parts) {
                streams.add(Files.newInputStream(p));
            }
            MessageDigest md = MessageDigest.getInstance("SHA-256");
            long size = 0;
            try (InputStream raw = Base64.getDecoder().wrap(
                    new SequenceInputStream(Collections.enumeration(streams)));
                 OutputStream out = new BufferedOutputStream(Files.newOutputStream(tmp))) {
                byte[] buf = new byte[64 * 1024];
                int n;
                while ((n = raw.read(buf)) > 0) {
                    md.update(buf, 0, n);
                    out.write(buf, 0, n);
                    size += n;
                }
            }
            return new Result(size, Util.hex(md.digest()));
        } catch (java.security.NoSuchAlgorithmException e) {
            throw new IOException(e);
        }
    }
}
