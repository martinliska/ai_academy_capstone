package com.fabricassistant.query;

import com.fabricassistant.domain.ColorFamily;
import com.fabricassistant.domain.Fiber;
import com.fabricassistant.domain.GarmentType;
import com.fabricassistant.domain.IntRange;
import com.fabricassistant.domain.PatternType;
import com.fabricassistant.domain.WeaveTexture;
import com.fabricassistant.normalize.ColorNormalizer;
import com.fabricassistant.normalize.CompositionParser;
import com.fabricassistant.normalize.PatternNormalizer;

import java.util.ArrayList;
import java.util.EnumSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Deterministic parser. Used when no chat model is configured and as the fallback when the LLM
 * parser fails, so search keeps working with sensible filters.
 */
public final class RuleBasedQueryParser {

    private static final Pattern FIBER_WORD = Pattern.compile(
            "\\b(cotton|wool|merino|linen|silk|cashmere|mohair|alpaca|elastane|stretch|spandex|lycra|polyester|nylon|polyamide|viscose|rayon|cupro|bemberg|modal)\\b");
    private static final Pattern PCT_FIBER = Pattern.compile("(\\d{1,3})\\s*%\\s*(?:of\\s+)?" + FIBER_WORD.pattern());
    private static final Pattern PURE_FIBER = Pattern.compile("\\b(pure|all|100 percent)[\\s-]+" + FIBER_WORD.pattern());
    private static final Pattern MIN_FIBER = Pattern.compile("(?:at least|min(?:imum)?|over|more than)\\s*(\\d{1,3})\\s*%\\s*" + FIBER_WORD.pattern());
    private static final Pattern GSM = Pattern.compile("(\\d{2,3})\\s*(?:gsm|g/m2|g/m²|grams?|gr|g)\\b");
    private static final Pattern GSM_RANGE = Pattern.compile("(\\d{2,3})\\s*(?:-|–|to)\\s*(\\d{2,3})\\s*(?:gsm|g/m2|g/m²|grams?|gr|g)\\b");
    private static final Pattern OZ = Pattern.compile("(\\d{1,2}(?:\\.\\d)?)\\s*(?:oz|ounce)");
    private static final Pattern GENERIC_PATTERN = Pattern.compile("\\b(pattern|patterned|print|printed|design)\\b");
    private static final Pattern OR_CONNECTOR = Pattern.compile("\\b(or)\\b|/");

    private static final Map<String, GarmentType> GARMENTS = new LinkedHashMap<>();

    static {
        GARMENTS.put("sport coat", GarmentType.JACKET);
        GARMENTS.put("sports jacket", GarmentType.JACKET);
        GARMENTS.put("overcoat", GarmentType.OVERCOAT);
        GARMENTS.put("topcoat", GarmentType.OVERCOAT);
        GARMENTS.put("coat", GarmentType.OVERCOAT);
        GARMENTS.put("jacket", GarmentType.JACKET);
        GARMENTS.put("blazer", GarmentType.JACKET);
        GARMENTS.put("suit", GarmentType.SUITING);
        GARMENTS.put("suiting", GarmentType.SUITING);
        GARMENTS.put("shirt", GarmentType.SHIRTING);
        GARMENTS.put("shirting", GarmentType.SHIRTING);
        GARMENTS.put("trousers", GarmentType.TROUSERS);
        GARMENTS.put("trouser", GarmentType.TROUSERS);
        GARMENTS.put("pants", GarmentType.TROUSERS);
        GARMENTS.put("chinos", GarmentType.TROUSERS);
        GARMENTS.put("lining", GarmentType.LINING);
    }

    /** Colours that, named alone with a windowpane or stripe, describe the lines rather than the ground. */
    private static final Set<ColorFamily> LINE_COLOURS = EnumSet.of(ColorFamily.RED, ColorFamily.ORANGE,
            ColorFamily.YELLOW, ColorFamily.PINK, ColorFamily.PURPLE);

    private RuleBasedQueryParser() {
    }

    public static FabricQueryCriteria parse(String query) {
        String q = query.toLowerCase(Locale.ROOT).trim();
        Set<Constraint> explicit = EnumSet.noneOf(Constraint.class);

        // Fibres
        Map<Fiber, Integer> fibers = new LinkedHashMap<>();
        Matcher m = PCT_FIBER.matcher(q);
        while (m.find()) fiber(m.group(2)).ifPresent(f -> fibers.put(f, clampPct(m.group(1))));
        Matcher pure = PURE_FIBER.matcher(q);
        while (pure.find()) fiber(pure.group(2)).ifPresent(f -> fibers.put(f, 100));
        Matcher min = MIN_FIBER.matcher(q);
        while (min.find()) fiber(min.group(2)).ifPresent(f -> fibers.put(f, clampPct(min.group(1))));
        Matcher bare = FIBER_WORD.matcher(q);
        List<Fiber> bareOnly = new ArrayList<>();
        while (bare.find()) {
            fiber(bare.group(1)).filter(f -> !fibers.containsKey(f) && !bareOnly.contains(f)).ifPresent(bareOnly::add);
        }
        // One fibre named without a percentage asks for a majority of it ("cotton jacket"); several
        // ("wool silk and linen") describe a blend, so each only has to be present. "stretch" = some elastane.
        for (Fiber f : bareOnly) {
            fibers.put(f, f == Fiber.ELASTANE || bareOnly.stream().filter(b -> b != Fiber.ELASTANE).count() > 1 ? 1 : 50);
        }
        // "Super 130s" grades wool fineness, so it names wool without saying it.
        if (q.matches("(?s).*\\bsuper\\s?\\d{2,3}'?s\\b.*")) fibers.putIfAbsent(Fiber.WOOL, 50);
        List<FiberRequirement> required = fibers.entrySet().stream()
                .map(e -> new FiberRequirement(e.getKey(), e.getValue())).toList();
        if (!required.isEmpty()) explicit.add(Constraint.FIBERS);

        // Garments
        List<GarmentType> garments = new ArrayList<>();
        String garmentScan = q;
        for (var e : GARMENTS.entrySet()) {
            Matcher gm = Pattern.compile("\\b" + Pattern.quote(e.getKey()) + "(e?s)?\\b").matcher(garmentScan);
            if (gm.find()) {
                if (!garments.contains(e.getValue())) garments.add(e.getValue());
                garmentScan = gm.replaceAll(" ");
            }
        }

        // Weight: explicit numbers win over garment-inferred ranges
        IntRange weight = null;
        Matcher range = GSM_RANGE.matcher(q);
        Matcher gsm = GSM.matcher(q);
        Matcher oz = OZ.matcher(q);
        if (range.find()) {
            weight = new IntRange(Integer.parseInt(range.group(1)), Integer.parseInt(range.group(2)));
            explicit.add(Constraint.WEIGHT);
        } else if (gsm.find()) {
            int v = Integer.parseInt(gsm.group(1));
            weight = new IntRange((int) Math.round(v * 0.9), (int) Math.round(v * 1.1));
            explicit.add(Constraint.WEIGHT);
        } else if (oz.find()) {
            int v = (int) Math.round(Double.parseDouble(oz.group(1)) * 33.906);
            weight = new IntRange((int) Math.round(v * 0.9), (int) Math.round(v * 1.1));
            explicit.add(Constraint.WEIGHT);
        } else if (q.matches("(?s).*\\b(light ?weight|summer|tropical|breathable)\\b.*")
                || q.matches("(?s).*\\bnot (too |very |overly )?(heavy|warm)\\b.*")) { // "not too heavy"
            weight = new IntRange(null, 260);
        } else if (q.matches("(?s).*\\b(heavy ?weight|heavy|winter|warm)\\b.*")) {
            weight = new IntRange(300, null);
        }
        if (weight == null && !garments.isEmpty()) {
            weight = garments.getFirst().gsmRange();
            for (GarmentType g : garments) weight = weight.union(g.gsmRange());
        }

        // Patterns and weaves
        List<PatternType> patterns = new ArrayList<>();
        for (var e : PatternNormalizer.patternWords().entrySet()) {
            if (q.matches("(?s).*\\b" + Pattern.quote(e.getKey()) + "(s|ed)?\\b.*") && !patterns.contains(e.getValue())) {
                if (e.getValue() == PatternType.SOLID && e.getKey().equals("plain") && q.contains("plain weave")) continue;
                if (e.getKey().equals("uni")) continue; // too ambiguous in English prompts
                patterns.add(e.getValue());
            }
        }
        boolean genericPattern = GENERIC_PATTERN.matcher(q).find();
        List<WeaveTexture> weaves = PatternNormalizer.weave(q).map(List::of).orElse(List.of());
        if (!weaves.isEmpty()) explicit.add(Constraint.WEAVE);

        // Colours: base vs accent
        List<ColorNormalizer.Mention> mentions = ColorNormalizer.findAll(q.replace('-', ' ')); // "powder-blue"
        Set<ColorFamily> base = new LinkedHashSet<>();
        Set<ColorFamily> accent = new LinkedHashSet<>();
        int withIdx = indexOfWord(q, "with");
        int onIdx = indexOfWord(q, " on ");
        boolean patternMentioned = !patterns.isEmpty() || genericPattern;
        for (int i = 0; i < mentions.size(); i++) {
            ColorNormalizer.Mention c = mentions.get(i);
            boolean afterWith = withIdx >= 0 && c.start() > withIdx;
            boolean beforeOn = onIdx >= 0 && c.start() < onIdx;
            boolean alternative = i > 0 && OR_CONNECTOR.matcher(q.substring(mentions.get(i - 1).end(), c.start())).find();
            if (afterWith || beforeOn) {
                accent.add(c.color());
            } else if (i > 0 && patternMentioned && !alternative && !base.isEmpty()) {
                accent.add(c.color());
            } else {
                base.add(c.color());
            }
        }
        // A lone colour is normally the ground ("navy pinstripe" is navy cloth), but a bright one named with a
        // line pattern describes the lines: "red windowpane" is red lines on any ground.
        if (base.isEmpty() && !accent.isEmpty() && onIdx < 0 && withIdx < 0) {
            base.addAll(accent);
            accent.clear();
        }
        boolean linePattern = patterns.contains(PatternType.WINDOWPANE) || patterns.contains(PatternType.STRIPE);
        if (mentions.size() == 1 && accent.isEmpty() && linePattern && LINE_COLOURS.containsAll(base)) {
            accent.addAll(base);
            base.clear();
        }
        accent.removeAll(base);
        if (!base.isEmpty()) explicit.add(Constraint.BASE_COLOR);
        if (!accent.isEmpty()) explicit.add(Constraint.ACCENT_COLOR);

        Boolean patterned = null;
        if (patterns.contains(PatternType.SOLID) && patterns.size() == 1) {
            patterned = false;
        } else if (!patterns.isEmpty() || genericPattern || !accent.isEmpty()) {
            patterned = true;
            patterns.remove(PatternType.SOLID);
        }
        if (!patterns.isEmpty() || patterned != null) explicit.add(Constraint.PATTERN);

        String visual = visualPhrase(base, accent, patterns, patterned, weaves);
        return new FabricQueryCriteria(required, weight, garments, List.copyOf(base), List.copyOf(accent), patterns,
                patterned, weaves, query.trim(), visual, explicit);
    }

    static String visualPhrase(Set<ColorFamily> base, Set<ColorFamily> accent, List<PatternType> patterns,
                               Boolean patterned, List<WeaveTexture> weaves) {
        if (base.isEmpty() && accent.isEmpty() && patterns.isEmpty() && patterned == null) return null;
        StringBuilder sb = new StringBuilder();
        base.stream().findFirst().ifPresent(c -> sb.append(c.label()).append(' '));
        sb.append(weaves.isEmpty() ? "woven" : weaves.getFirst().name().toLowerCase(Locale.ROOT).replace('_', ' '));
        sb.append(" fabric");
        if (Boolean.FALSE.equals(patterned)) return sb.append(", solid").toString();
        if (!accent.isEmpty() || !patterns.isEmpty() || Boolean.TRUE.equals(patterned)) {
            sb.append(" with");
            accent.forEach(c -> sb.append(' ').append(c.label()));
            sb.append(' ').append(patterns.isEmpty() ? "pattern" : patterns.getFirst().label());
        }
        return sb.toString();
    }

    private static Optional<Fiber> fiber(String word) {
        return switch (word) {
            case "stretch", "spandex", "lycra" -> Optional.of(Fiber.ELASTANE);
            case "merino" -> Optional.of(Fiber.WOOL);
            default -> CompositionParser.fiberOf(word);
        };
    }

    private static int clampPct(String s) {
        return Math.max(1, Math.min(100, Integer.parseInt(s)));
    }

    private static int indexOfWord(String q, String word) {
        Matcher m = Pattern.compile(word.isBlank() ? word : "\\b" + Pattern.quote(word.trim()) + "\\b").matcher(q);
        return m.find() ? m.start() : -1;
    }
}
