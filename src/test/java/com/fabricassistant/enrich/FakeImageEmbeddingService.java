package com.fabricassistant.enrich;

import com.fabricassistant.domain.ColorFamily;
import com.fabricassistant.normalize.ColorNormalizer;
import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

import javax.imageio.ImageIO;
import java.awt.Color;
import java.awt.image.BufferedImage;
import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.Base64;
import java.util.EnumMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * Stand-in for the CLIP/SigLIP service with the same HTTP contract. Its "shared space" is crude but
 * real: images map to a colour histogram over the colour families plus stripe/check texture, and
 * text maps colour and pattern words onto the same dimensions. So "light blue with red windowpane"
 * or a photo of such a cloth lands near the matching swatches, enough to test the image-vector path.
 */
public class FakeImageEmbeddingService implements AutoCloseable {

    public static final int DIMENSIONS = 768;
    private static final int COLOURS = ColorFamily.values().length;
    private static final int H_LINES = COLOURS;      // vertical stripes -> horizontal gradients
    private static final int V_LINES = COLOURS + 1;  // horizontal lines
    private static final int CROSS = COLOURS + 2;    // both: checks, windowpanes
    private static final Map<ColorFamily, Color> RGB = new EnumMap<>(ColorFamily.class);

    static {
        // Same palette as PlaceholderSwatchRenderer.
        int[] hex = {0xF7F7F5, 0xEEE6D2, 0xD6C6A5, 0xB98A57, 0x6B4A2F, 0xC4C6C8, 0x8D9094, 0x3F4246, 0x1C1C1E,
                0xA9C8E6, 0x3C6EB4, 0x1E2A4A, 0x2A7A7E, 0x3E7A4A, 0x6B6B3A, 0xE3C14B, 0xD9773A, 0xC23B32, 0x6E1F2C,
                0xE3A3B4, 0x6A4C8C};
        ColorFamily[] families = ColorFamily.values();
        for (int i = 0; i < families.length; i++) RGB.put(families[i], new Color(hex[i]));
    }

    private final HttpServer server;
    private final JsonMapper json = JsonMapper.builder().build();
    public volatile String model = "fake-color-clip-v1";
    public final AtomicInteger imageCalls = new AtomicInteger();
    public final AtomicInteger textCalls = new AtomicInteger();

    public FakeImageEmbeddingService() throws IOException {
        server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/", this::handle);
        server.start();
    }

    public String url() {
        return "http://127.0.0.1:" + server.getAddress().getPort();
    }

    private void handle(HttpExchange ex) throws IOException {
        try {
            String path = ex.getRequestURI().getPath();
            if (path.equals("/health")) {
                respond(ex, Map.of("status", "ok", "model", model, "dimensions", DIMENSIONS));
                return;
            }
            JsonNode body = json.readTree(ex.getRequestBody().readAllBytes());
            float[] v;
            if (path.equals("/embed/image")) {
                imageCalls.incrementAndGet();
                v = image(ImageIO.read(new ByteArrayInputStream(Base64.getDecoder().decode(body.get("image_base64").asString()))));
            } else if (path.equals("/embed/text")) {
                textCalls.incrementAndGet();
                v = text(body.get("text").asString());
            } else {
                ex.sendResponseHeaders(404, -1);
                return;
            }
            float[] copy = v;
            respond(ex, Map.of("embedding", toList(copy), "model", model));
        } finally {
            ex.close();
        }
    }

    static float[] image(BufferedImage img) {
        float[] v = new float[DIMENSIONS];
        int step = Math.max(1, img.getWidth() / 64);
        double gx = 0, gy = 0;
        int n = 0;
        for (int y = step; y < img.getHeight(); y += step) {
            for (int x = step; x < img.getWidth(); x += step) {
                int rgb = img.getRGB(x, y);
                v[nearest(rgb).ordinal()] += 1;
                gx += diff(rgb, img.getRGB(x - step, y));
                gy += diff(rgb, img.getRGB(x, y - step));
                n++;
            }
        }
        for (int i = 0; i < COLOURS; i++) v[i] /= n;
        double ex = gx / n, ey = gy / n;
        v[H_LINES] = (float) (ex * 2);
        v[V_LINES] = (float) (ey * 2);
        v[CROSS] = (float) (Math.min(ex, ey) * 3);
        return unit(v);
    }

    static float[] text(String text) {
        float[] v = new float[DIMENSIONS];
        List<ColorNormalizer.Mention> colours = ColorNormalizer.findAll(text.toLowerCase(Locale.ROOT));
        for (int i = 0; i < colours.size(); i++) v[colours.get(i).color().ordinal()] += i == 0 ? 1.0f : 0.15f;
        String t = text.toLowerCase(Locale.ROOT);
        float texture = 0.12f;
        if (t.matches("(?s).*\\b(stripes?|striped|pinstripe|chalkstripe)\\b.*")) v[H_LINES] += texture;
        if (t.matches("(?s).*\\b(check|checked|windowpane|houndstooth|gingham|tartan|plaid|pattern)\\b.*")) {
            v[H_LINES] += texture;
            v[V_LINES] += texture;
            v[CROSS] += texture;
        }
        if (colours.isEmpty() && v[H_LINES] == 0) v[DIMENSIONS - 1] = 1; // no visual content: neutral vector
        return unit(v);
    }

    private static ColorFamily nearest(int rgb) {
        int r = (rgb >> 16) & 0xff, g = (rgb >> 8) & 0xff, b = rgb & 0xff;
        ColorFamily best = null;
        long bestD = Long.MAX_VALUE;
        for (var e : RGB.entrySet()) {
            Color c = e.getValue();
            long d = sq(r - c.getRed()) + sq(g - c.getGreen()) + sq(b - c.getBlue());
            if (d < bestD) {
                bestD = d;
                best = e.getKey();
            }
        }
        return best;
    }

    private static double diff(int a, int b) {
        int d = Math.abs(((a >> 16) & 0xff) - ((b >> 16) & 0xff)) + Math.abs(((a >> 8) & 0xff) - ((b >> 8) & 0xff))
                + Math.abs((a & 0xff) - (b & 0xff));
        return Math.min(1.0, d / 120.0);
    }

    private static long sq(int x) {
        return (long) x * x;
    }

    private static float[] unit(float[] v) {
        double norm = 0;
        for (float f : v) norm += f * f;
        norm = Math.sqrt(norm);
        if (norm > 0) for (int i = 0; i < v.length; i++) v[i] /= (float) norm;
        return v;
    }

    private static List<Float> toList(float[] v) {
        Float[] boxed = new Float[v.length];
        for (int i = 0; i < v.length; i++) boxed[i] = v[i];
        return List.of(boxed);
    }

    private void respond(HttpExchange ex, Object body) throws IOException {
        byte[] bytes = json.writeValueAsString(body).getBytes(StandardCharsets.UTF_8);
        ex.getResponseHeaders().add("Content-Type", "application/json");
        ex.sendResponseHeaders(200, bytes.length);
        ex.getResponseBody().write(bytes);
    }

    @Override
    public void close() {
        server.stop(0);
    }
}
