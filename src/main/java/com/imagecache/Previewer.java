package com.imagecache;

import javax.imageio.IIOImage;
import javax.imageio.ImageIO;
import javax.imageio.ImageWriteParam;
import javax.imageio.ImageWriter;
import javax.imageio.stream.ImageOutputStream;
import java.awt.Color;
import java.awt.Graphics2D;
import java.awt.RenderingHints;
import java.awt.image.BufferedImage;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;

/**
 * 发送端生成预览：缩到最长边 maxEdge、输出 JPEG。解不了（webp 等）返回 null，调用方回退只传原图。
 */
public final class Previewer {

    private Previewer() {
    }

    public static byte[] make(byte[] src, int maxEdge, int quality) {
        try {
            BufferedImage img = ImageIO.read(new ByteArrayInputStream(src));
            if (img == null || img.getWidth() <= 0 || img.getHeight() <= 0) return null;
            int w = img.getWidth();
            int h = img.getHeight();
            double scale = Math.min(1.0, maxEdge / (double) Math.max(w, h));
            int nw = Math.max(1, (int) Math.round(w * scale));
            int nh = Math.max(1, (int) Math.round(h * scale));
            BufferedImage dst = new BufferedImage(nw, nh, BufferedImage.TYPE_INT_RGB);
            Graphics2D g = dst.createGraphics();
            g.setRenderingHint(RenderingHints.KEY_INTERPOLATION, RenderingHints.VALUE_INTERPOLATION_BILINEAR);
            g.setRenderingHint(RenderingHints.KEY_RENDERING, RenderingHints.VALUE_RENDER_QUALITY);
            g.setColor(Color.WHITE);
            g.fillRect(0, 0, nw, nh);
            g.drawImage(img, 0, 0, nw, nh, null);
            g.dispose();
            return writeJpeg(dst, quality);
        } catch (Throwable t) {
            return null;
        }
    }

    private static byte[] writeJpeg(BufferedImage img, int quality) {
        ImageWriter writer = null;
        try {
            var it = ImageIO.getImageWritersByFormatName("jpg");
            if (!it.hasNext()) return null;
            writer = it.next();
            ImageWriteParam param = writer.getDefaultWriteParam();
            param.setCompressionMode(ImageWriteParam.MODE_EXPLICIT);
            param.setCompressionQuality(Math.max(0.1f, Math.min(1.0f, quality / 100f)));
            ByteArrayOutputStream out = new ByteArrayOutputStream();
            try (ImageOutputStream ios = ImageIO.createImageOutputStream(out)) {
                writer.setOutput(ios);
                writer.write(null, new IIOImage(img, null, null), param);
            }
            return out.toByteArray();
        } catch (Throwable t) {
            return null;
        } finally {
            if (writer != null) writer.dispose();
        }
    }
}
