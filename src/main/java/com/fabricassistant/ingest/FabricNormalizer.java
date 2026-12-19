package com.fabricassistant.ingest;

import com.fabricassistant.domain.ColorFamily;
import com.fabricassistant.domain.Composition;
import com.fabricassistant.domain.PatternType;
import com.fabricassistant.domain.WeaveTexture;
import com.fabricassistant.enrich.SwatchVisualAttributes;
import com.fabricassistant.normalize.ColorNormalizer;
import com.fabricassistant.normalize.CompositionParser;
import com.fabricassistant.normalize.PatternNormalizer;
import com.fabricassistant.normalize.WeightParser;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;

/** Deterministic spec + attribute normalisation for a {@link RawSwatch} (FR-2.1). */
public final class FabricNormalizer {

    private FabricNormalizer() {
    }

    public record Specs(Composition composition, String compositionText, Integer weightGsm, Integer weightGlm, Integer widthCm) {
    }

    public record Visual(ColorFamily baseColor, String baseColorLabel, List<ColorFamily> accentColors,
                         PatternType patternType, WeaveTexture weave, String vlmSummary) {
    }

    public static Specs specs(RawSwatch raw) {
        Composition composition = CompositionParser.parse(raw.compositionRaw());
        String text = composition.isEmpty()
                ? (raw.compositionRaw() == null ? "Unknown" : raw.compositionRaw().trim())
                : composition.toText();
        Integer width = WeightParser.parseWidthCm(raw.widthRaw()).orElse(null);
        WeightParser.Weight weight = WeightParser.parse(raw.weightRaw(), width);
        return new Specs(composition, text, weight.gsm(), weight.glm(), width);
    }

    /** Visual attributes from mill metadata only. */
    public static Visual millVisual(RawSwatch raw) {
        ColorFamily base = ColorNormalizer.normalize(raw.colorRaw()).orElse(null);
        List<ColorFamily> accents = ColorNormalizer.normalizeAll(raw.accentColorsRaw()).stream()
                .filter(c -> c != base).toList();
        PatternType pattern = PatternNormalizer.pattern(raw.patternRaw())
                .or(() -> PatternNormalizer.pattern(raw.description()))
                .orElse(accents.isEmpty() && base != null ? PatternType.SOLID : null);
        WeaveTexture weave = PatternNormalizer.weave(raw.weaveRaw())
                .or(() -> PatternNormalizer.weave(raw.description())).orElse(null);
        return new Visual(base, raw.colorRaw(), accents, pattern, weave, null);
    }

    /**
     * VLM output wins where it contradicts the mill; mill data fills whatever the VLM could not determine, and
     * is kept where it is more specific than the VLM's answer (a mill "windowpane" the VLM calls "check").
     */
    public static Visual merge(Visual mill, SwatchVisualAttributes vlm) {
        if (vlm == null) return mill;
        // Deliberate: the image wins on ground colour even for a neighbouring shade (mill "camel" seen as brown).
        // Patterns differ: there the mill's more specific name is kept (see refines()).
        ColorFamily base = ColorNormalizer.normalize(vlm.visualBaseColor()).orElse(mill.baseColor());
        PatternType pattern = PatternNormalizer.pattern(vlm.patternType()).orElse(mill.patternType());
        if (mill.patternType() != null && refines(mill.patternType(), pattern)) pattern = mill.patternType();
        List<ColorFamily> accents = new ArrayList<>(ColorNormalizer.normalizeAll(vlm.visualAccentColors()));
        // An explicit empty list means "no accent colours"; null or only unrecognised names mean "can't tell".
        boolean vlmSaidNone = vlm.visualAccentColors() != null && vlm.visualAccentColors().isEmpty();
        boolean plain = pattern == PatternType.SOLID;
        if (accents.isEmpty() && !vlmSaidNone) accents.addAll(mill.accentColors());
        else if (!plain && pattern == mill.patternType()) {
            // Same pattern as the mill: fine lines (a white overcheck) are easy to miss in a small crop, so keep
            // the colours the mill names as well.
            for (ColorFamily c : mill.accentColors()) if (!accents.contains(c)) accents.add(c);
        }
        accents.removeIf(c -> c == base);
        if (plain) accents.clear();
        WeaveTexture weave = mill.weave() != null ? mill.weave() : PatternNormalizer.weave(vlm.weaveTexture()).orElse(null);
        String label = vlm.rawColorLabel() != null ? vlm.rawColorLabel() : mill.baseColorLabel();
        return new Visual(base, label, accents, pattern, weave, vlm.visualSummary());
    }

    /** True when {@code specific} is a kind of {@code general}, e.g. a windowpane is a check. */
    static boolean refines(PatternType specific, PatternType general) {
        if (specific == general || !specific.isPatterned()) return false;
        return switch (general) {
            case CHECK -> specific == PatternType.WINDOWPANE || specific == PatternType.HOUNDSTOOTH;
            case OTHER, MICRO_PATTERN -> true;
            default -> false;
        };
    }

    /** SHA-256 over every source field plus the image fingerprint; drives idempotent skipping (FR-1.2). */
    public static String contentHash(RawSwatch raw) {
        try {
            MessageDigest md = MessageDigest.getInstance("SHA-256");
            Map<String, String> fields = new TreeMap<>(raw.extra());
            fields.put("~sku", raw.skuCode());
            fields.put("~sourceUrl", raw.sourceUrl());
            fields.put("~composition", raw.compositionRaw());
            fields.put("~weight", raw.weightRaw());
            fields.put("~width", raw.widthRaw());
            fields.put("~color", raw.colorRaw());
            fields.put("~accents", String.join("|", raw.accentColorsRaw()));
            fields.put("~pattern", raw.patternRaw());
            fields.put("~weave", raw.weaveRaw());
            fields.put("~garment", raw.garmentHints());
            fields.put("~description", raw.description());
            fields.forEach((k, v) -> {
                md.update(k.getBytes(StandardCharsets.UTF_8));
                md.update((byte) 0);
                if (v != null) md.update(v.getBytes(StandardCharsets.UTF_8));
                md.update((byte) 1);
            });
            if (raw.image() != null) md.update(raw.image().fingerprint().getBytes(StandardCharsets.UTF_8));
            return HexFormat.of().formatHex(md.digest());
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }
}
