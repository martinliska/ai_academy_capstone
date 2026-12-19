package com.fabricassistant.ingest;

import com.fabricassistant.domain.ColorFamily;
import com.fabricassistant.domain.PatternType;

import java.awt.BasicStroke;
import java.awt.Color;
import java.awt.Graphics2D;
import java.awt.image.BufferedImage;
import java.util.EnumMap;
import java.util.List;
import java.util.Map;

/**
 * Draws a schematic swatch from known attributes when a source supplies no image
 * (demo data, spec-only PDF rows). Enabled by {@code fabric.ingestion.render-placeholder-images}.
 * Placeholder images are marked in {@code raw_image_path} with a "placeholder-" prefix.
 */
public final class PlaceholderSwatchRenderer {

    private static final Map<ColorFamily, Color> RGB = new EnumMap<>(ColorFamily.class);

    static {
        RGB.put(ColorFamily.WHITE, new Color(0xF7F7F5));
        RGB.put(ColorFamily.CREAM, new Color(0xEEE6D2));
        RGB.put(ColorFamily.BEIGE, new Color(0xD6C6A5));
        RGB.put(ColorFamily.TAN, new Color(0xB98A57));
        RGB.put(ColorFamily.BROWN, new Color(0x6B4A2F));
        RGB.put(ColorFamily.LIGHT_GREY, new Color(0xC4C6C8));
        RGB.put(ColorFamily.GREY, new Color(0x8D9094));
        RGB.put(ColorFamily.CHARCOAL, new Color(0x3F4246));
        RGB.put(ColorFamily.BLACK, new Color(0x1C1C1E));
        RGB.put(ColorFamily.LIGHT_BLUE, new Color(0xA9C8E6));
        RGB.put(ColorFamily.BLUE, new Color(0x3C6EB4));
        RGB.put(ColorFamily.NAVY, new Color(0x1E2A4A));
        RGB.put(ColorFamily.TEAL, new Color(0x2A7A7E));
        RGB.put(ColorFamily.GREEN, new Color(0x3E7A4A));
        RGB.put(ColorFamily.OLIVE, new Color(0x6B6B3A));
        RGB.put(ColorFamily.YELLOW, new Color(0xE3C14B));
        RGB.put(ColorFamily.ORANGE, new Color(0xD9773A));
        RGB.put(ColorFamily.RED, new Color(0xC23B32));
        RGB.put(ColorFamily.BURGUNDY, new Color(0x6E1F2C));
        RGB.put(ColorFamily.PINK, new Color(0xE3A3B4));
        RGB.put(ColorFamily.PURPLE, new Color(0x6A4C8C));
    }

    private PlaceholderSwatchRenderer() {
    }

    public static BufferedImage render(ColorFamily base, List<ColorFamily> accents, PatternType pattern) {
        int size = 400;
        BufferedImage img = new BufferedImage(size, size, BufferedImage.TYPE_INT_RGB);
        Graphics2D g = img.createGraphics();
        g.setColor(RGB.getOrDefault(base, Color.LIGHT_GRAY));
        g.fillRect(0, 0, size, size);
        Color accent = accents.isEmpty() ? g.getColor().darker() : RGB.get(accents.getFirst());
        g.setColor(accent);
        PatternType p = pattern == null ? PatternType.SOLID : pattern;
        switch (p) {
            case STRIPE -> {
                for (int x = 10; x < size; x += 36) g.fillRect(x, 0, 4, size);
            }
            case CHECK, MICRO_PATTERN -> {
                int step = p == PatternType.CHECK ? 40 : 10;
                int w = p == PatternType.CHECK ? 6 : 2;
                for (int i = 0; i < size; i += step) {
                    g.fillRect(i, 0, w, size);
                    g.fillRect(0, i, size, w);
                }
            }
            case WINDOWPANE -> {
                g.setStroke(new BasicStroke(3));
                for (int i = 20; i < size; i += 120) {
                    g.drawLine(i, 0, i, size);
                    g.drawLine(0, i, size, i);
                }
            }
            case HERRINGBONE -> {
                g.setStroke(new BasicStroke(2));
                for (int x = 0; x < size; x += 20) {
                    for (int y = 0; y < size; y += 20) {
                        if ((x / 20) % 2 == 0) g.drawLine(x, y, x + 20, y + 20);
                        else g.drawLine(x, y + 20, x + 20, y);
                    }
                }
            }
            case HOUNDSTOOTH -> {
                for (int x = 0; x < size; x += 20) {
                    for (int y = (x / 20) % 2 * 10; y < size; y += 20) g.fillRect(x, y, 10, 10);
                }
            }
            case FLORAL, OTHER -> {
                for (int x = 25; x < size; x += 70) {
                    for (int y = 25; y < size; y += 70) g.fillOval(x, y, 22, 22);
                }
            }
            case SOLID -> {
                // no overlay
            }
        }
        g.dispose();
        return img;
    }
}
