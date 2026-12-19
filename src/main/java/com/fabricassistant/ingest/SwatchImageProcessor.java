package com.fabricassistant.ingest;

import javax.imageio.ImageIO;
import java.awt.Graphics2D;
import java.awt.RenderingHints;
import java.awt.image.BufferedImage;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.UncheckedIOException;

/**
 * Produces the cropped variant used for visual extraction and embeddings (FR-1.3):
 * trims uniform near-white / near-black margins, then keeps the central square
 * (dropping the outer band where mills print labels and codes) and resizes it.
 */
public final class SwatchImageProcessor {

    private static final int MARGIN_TOLERANCE = 18;
    private static final double CENTER_FRACTION = 0.8;
    private static final int OUTPUT_SIZE = 512;

    private SwatchImageProcessor() {
    }

    public static BufferedImage decode(byte[] bytes) {
        try {
            BufferedImage img = ImageIO.read(new ByteArrayInputStream(bytes));
            if (img == null) throw new IllegalArgumentException("Unsupported image format");
            return img;
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    public static BufferedImage crop(BufferedImage source) {
        BufferedImage trimmed = trimMargins(source);
        int side = (int) (Math.min(trimmed.getWidth(), trimmed.getHeight()) * CENTER_FRACTION);
        side = Math.max(1, side);
        int x = (trimmed.getWidth() - side) / 2;
        int y = (trimmed.getHeight() - side) / 2;
        BufferedImage center = trimmed.getSubimage(x, y, side, side);
        int size = Math.min(OUTPUT_SIZE, side);
        BufferedImage out = new BufferedImage(size, size, BufferedImage.TYPE_INT_RGB);
        Graphics2D g = out.createGraphics();
        g.setRenderingHint(RenderingHints.KEY_INTERPOLATION, RenderingHints.VALUE_INTERPOLATION_BILINEAR);
        g.drawImage(center, 0, 0, size, size, null);
        g.dispose();
        return out;
    }

    static BufferedImage trimMargins(BufferedImage img) {
        int w = img.getWidth();
        int h = img.getHeight();
        int top = 0, bottom = h - 1, left = 0, right = w - 1;
        while (top < bottom && isMarginRow(img, top)) top++;
        while (bottom > top && isMarginRow(img, bottom)) bottom--;
        while (left < right && isMarginCol(img, left, top, bottom)) left++;
        while (right > left && isMarginCol(img, right, top, bottom)) right--;
        if (right - left < w / 4 || bottom - top < h / 4) return img; // trimmed too much: keep original
        return img.getSubimage(left, top, right - left + 1, bottom - top + 1);
    }

    private static boolean isMarginRow(BufferedImage img, int y) {
        for (int x = 0; x < img.getWidth(); x += Math.max(1, img.getWidth() / 64)) {
            if (!isMarginPixel(img.getRGB(x, y))) return false;
        }
        return true;
    }

    private static boolean isMarginCol(BufferedImage img, int x, int top, int bottom) {
        int step = Math.max(1, (bottom - top) / 64);
        for (int y = top; y <= bottom; y += step) {
            if (!isMarginPixel(img.getRGB(x, y))) return false;
        }
        return true;
    }

    private static boolean isMarginPixel(int rgb) {
        int r = (rgb >> 16) & 0xff, g = (rgb >> 8) & 0xff, b = rgb & 0xff;
        boolean white = r > 255 - MARGIN_TOLERANCE && g > 255 - MARGIN_TOLERANCE && b > 255 - MARGIN_TOLERANCE;
        boolean black = r < MARGIN_TOLERANCE && g < MARGIN_TOLERANCE && b < MARGIN_TOLERANCE;
        return white || black;
    }

    public static byte[] encode(BufferedImage img, String format) {
        try (ByteArrayOutputStream out = new ByteArrayOutputStream()) {
            ImageIO.write(img, format, out);
            return out.toByteArray();
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }
}
