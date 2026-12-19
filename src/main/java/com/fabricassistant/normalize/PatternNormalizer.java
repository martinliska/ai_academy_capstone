package com.fabricassistant.normalize;

import com.fabricassistant.domain.PatternType;
import com.fabricassistant.domain.WeaveTexture;

import java.util.LinkedHashMap;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;

/** Maps free-form pattern / weave words to enums. */
public final class PatternNormalizer {

    private static final Map<String, PatternType> PATTERNS = new LinkedHashMap<>();
    private static final Map<String, WeaveTexture> WEAVES = new LinkedHashMap<>();

    static {
        // Order matters: more specific first.
        PATTERNS.put("windowpane", PatternType.WINDOWPANE);
        PATTERNS.put("window pane", PatternType.WINDOWPANE);
        PATTERNS.put("houndstooth", PatternType.HOUNDSTOOTH);
        PATTERNS.put("hounds tooth", PatternType.HOUNDSTOOTH);
        PATTERNS.put("dogtooth", PatternType.HOUNDSTOOTH);
        PATTERNS.put("pied de poule", PatternType.HOUNDSTOOTH);
        PATTERNS.put("herringbone", PatternType.HERRINGBONE);
        PATTERNS.put("chevron", PatternType.HERRINGBONE);
        PATTERNS.put("glen", PatternType.CHECK);
        PATTERNS.put("prince of wales", PatternType.CHECK);
        PATTERNS.put("gingham", PatternType.CHECK);
        PATTERNS.put("tartan", PatternType.CHECK);
        PATTERNS.put("plaid", PatternType.CHECK);
        PATTERNS.put("check", PatternType.CHECK);
        PATTERNS.put("checked", PatternType.CHECK);
        PATTERNS.put("pinstripe", PatternType.STRIPE);
        PATTERNS.put("chalkstripe", PatternType.STRIPE);
        PATTERNS.put("bengal", PatternType.STRIPE);
        PATTERNS.put("stripe", PatternType.STRIPE);
        PATTERNS.put("striped", PatternType.STRIPE);
        PATTERNS.put("birdseye", PatternType.MICRO_PATTERN);
        PATTERNS.put("nailhead", PatternType.MICRO_PATTERN);
        PATTERNS.put("micro", PatternType.MICRO_PATTERN);
        PATTERNS.put("pin dot", PatternType.MICRO_PATTERN);
        PATTERNS.put("dot", PatternType.MICRO_PATTERN);
        PATTERNS.put("floral", PatternType.FLORAL);
        PATTERNS.put("paisley", PatternType.FLORAL);
        PATTERNS.put("flower", PatternType.FLORAL);
        PATTERNS.put("solid", PatternType.SOLID);
        PATTERNS.put("plain", PatternType.SOLID);
        PATTERNS.put("uni", PatternType.SOLID);

        WEAVES.put("linen weave", WeaveTexture.LINEN_WEAVE);
        WEAVES.put("hopsack", WeaveTexture.HOPSACK);
        WEAVES.put("basket", WeaveTexture.BASKETWEAVE);
        WEAVES.put("seersucker", WeaveTexture.SEERSUCKER);
        WEAVES.put("gabardine", WeaveTexture.GABARDINE);
        WEAVES.put("flannel", WeaveTexture.FLANNEL);
        WEAVES.put("twill", WeaveTexture.TWILL);
        WEAVES.put("serge", WeaveTexture.SERGE);
        WEAVES.put("poplin", WeaveTexture.POPLIN);
        WEAVES.put("oxford", WeaveTexture.OXFORD);
        WEAVES.put("satin", WeaveTexture.SATIN);
        WEAVES.put("tweed", WeaveTexture.TWEED);
        WEAVES.put("denim", WeaveTexture.DENIM);
        WEAVES.put("corduroy", WeaveTexture.CORDUROY);
        WEAVES.put("velvet", WeaveTexture.VELVET);
        WEAVES.put("jersey", WeaveTexture.JERSEY);
        WEAVES.put("dobby", WeaveTexture.DOBBY);
        WEAVES.put("plain weave", WeaveTexture.PLAIN);
    }

    private PatternNormalizer() {
    }

    public static Optional<PatternType> pattern(String raw) {
        if (raw == null || raw.isBlank()) return Optional.empty();
        try {
            return Optional.of(PatternType.valueOf(raw.trim().toUpperCase(Locale.ROOT).replace(' ', '_')));
        } catch (IllegalArgumentException ignored) {
            String s = raw.toLowerCase(Locale.ROOT);
            return PATTERNS.entrySet().stream().filter(e -> s.matches("(?s).*\\b" + e.getKey() + "s?\\b.*"))
                    .map(Map.Entry::getValue).findFirst();
        }
    }

    public static Optional<WeaveTexture> weave(String raw) {
        if (raw == null || raw.isBlank()) return Optional.empty();
        try {
            return Optional.of(WeaveTexture.valueOf(raw.trim().toUpperCase(Locale.ROOT).replace(' ', '_')));
        } catch (IllegalArgumentException ignored) {
            String s = raw.toLowerCase(Locale.ROOT);
            return WEAVES.entrySet().stream().filter(e -> s.matches("(?s).*\\b" + e.getKey() + "\\b.*"))
                    .map(Map.Entry::getValue).findFirst();
        }
    }

    public static Map<String, PatternType> patternWords() {
        return PATTERNS;
    }
}
