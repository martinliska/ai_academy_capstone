package com.fabricassistant.normalize;

import com.fabricassistant.domain.ColorFamily;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** Maps free-form colour names (mill labels, VLM labels, user prompts) to {@link ColorFamily}. */
public final class ColorNormalizer {

    private static final Map<String, ColorFamily> NAMES = new LinkedHashMap<>();

    static {
        put(ColorFamily.LIGHT_BLUE, "light blue", "pale blue", "sky blue", "sky", "baby blue", "powder blue", "celeste",
                "azzurro", "ice blue", "cornflower", "light-blue", "lightblue", "bleu ciel");
        put(ColorFamily.NAVY, "navy", "navy blue", "dark blue", "midnight", "midnight blue", "blu", "marine", "ink");
        put(ColorFamily.BLUE, "blue", "royal blue", "cobalt", "denim blue", "mid blue", "indigo", "french blue", "steel blue");
        put(ColorFamily.TEAL, "teal", "petrol", "turquoise", "aqua");
        put(ColorFamily.WHITE, "white", "optic white", "bianco", "snow");
        put(ColorFamily.CREAM, "cream", "ivory", "ecru", "off white", "off-white", "natural", "panna");
        put(ColorFamily.BEIGE, "beige", "sand", "stone", "oatmeal", "khaki", "taupe");
        put(ColorFamily.TAN, "tan", "camel", "caramel", "tobacco", "cognac", "fawn");
        put(ColorFamily.BROWN, "brown", "chocolate", "coffee", "mocha", "dark brown", "marrone", "rust");
        put(ColorFamily.LIGHT_GREY, "light grey", "light gray", "pale grey", "silver", "dove grey", "pearl grey");
        put(ColorFamily.GREY, "grey", "gray", "mid grey", "mid gray", "slate", "grigio", "flannel grey");
        put(ColorFamily.CHARCOAL, "charcoal", "dark grey", "dark gray", "anthracite", "antracite", "graphite");
        put(ColorFamily.BLACK, "black", "nero", "jet");
        put(ColorFamily.GREEN, "green", "forest green", "bottle green", "emerald", "sage", "verde", "mint");
        put(ColorFamily.OLIVE, "olive", "olive green", "moss", "loden", "army green");
        put(ColorFamily.YELLOW, "yellow", "mustard", "gold", "ochre", "lemon");
        put(ColorFamily.ORANGE, "orange", "terracotta", "coral", "apricot");
        put(ColorFamily.RED, "red", "scarlet", "crimson", "rosso", "cherry", "brick");
        put(ColorFamily.BURGUNDY, "burgundy", "wine", "bordeaux", "maroon", "oxblood", "claret");
        put(ColorFamily.PINK, "pink", "rose", "salmon", "blush", "fuchsia", "magenta");
        put(ColorFamily.PURPLE, "purple", "lilac", "lavender", "violet", "plum", "mauve", "aubergine");
    }

    private static void put(ColorFamily family, String... names) {
        for (String n : names) NAMES.put(n, family);
        NAMES.putIfAbsent(family.name().toLowerCase(Locale.ROOT).replace('_', ' '), family);
    }

    private static final Pattern ANY_COLOR = Pattern.compile("\\b(" + NAMES.keySet().stream()
            .sorted((a, b) -> b.length() - a.length())
            .map(Pattern::quote)
            .reduce((a, b) -> a + "|" + b).orElseThrow() + ")\\b", Pattern.CASE_INSENSITIVE);

    private ColorNormalizer() {
    }

    public static Optional<ColorFamily> normalize(String raw) {
        if (raw == null || raw.isBlank()) return Optional.empty();
        String s = raw.trim().toLowerCase(Locale.ROOT).replace('_', ' ');
        ColorFamily direct = NAMES.get(s);
        if (direct != null) return Optional.of(direct);
        try {
            return Optional.of(ColorFamily.valueOf(raw.trim().toUpperCase(Locale.ROOT).replace(' ', '_').replace('-', '_')));
        } catch (IllegalArgumentException ignored) {
            // fall through to fuzzy match
        }
        Matcher m = ANY_COLOR.matcher(s);
        return m.find() ? Optional.ofNullable(NAMES.get(m.group(1).toLowerCase(Locale.ROOT))) : Optional.empty();
    }

    /** All colour mentions in order of appearance, with their character offsets. */
    public static List<Mention> findAll(String text) {
        List<Mention> out = new ArrayList<>();
        if (text == null) return out;
        Matcher m = ANY_COLOR.matcher(text);
        while (m.find()) {
            out.add(new Mention(NAMES.get(m.group(1).toLowerCase(Locale.ROOT)), m.start(), m.end()));
        }
        return out;
    }

    public static List<ColorFamily> normalizeAll(List<String> raw) {
        if (raw == null) return List.of();
        return raw.stream().map(ColorNormalizer::normalize).flatMap(Optional::stream).distinct().toList();
    }

    public record Mention(ColorFamily color, int start, int end) {
    }
}
