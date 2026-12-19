package com.fabricassistant.ingest;

import com.fabricassistant.domain.ColorFamily;
import com.fabricassistant.domain.GarmentType;
import com.fabricassistant.domain.PatternType;
import com.fabricassistant.domain.WeaveTexture;

import java.util.Collection;
import java.util.List;
import java.util.Locale;
import java.util.StringJoiner;
import java.util.stream.Collectors;

/** Builds the canonical text that is embedded and indexed for a fabric (FR-2.3). */
public final class CanonicalText {

    private CanonicalText() {
    }

    public static String forFabric(String millName, String catalogueName, FabricRecord f) {
        StringJoiner j = new StringJoiner(". ");
        j.add("SKU: " + f.skuCode());
        j.add("Mill: " + millName);
        j.add("Catalogue: " + catalogueName);
        j.add("Composition: " + f.compositionText());
        if (f.weightGsm() != null) j.add("Weight: " + f.weightGsm() + " g/m2 (" + weightClass(f.weightGsm()) + ")");
        if (!f.garmentTypes().isEmpty()) j.add("Suitable for: " + enumWords(f.garmentTypes()));
        if (f.baseColor() != null) j.add("Colour: " + f.baseColor().label()
                + (f.baseColorLabel() != null ? " (" + f.baseColorLabel() + ")" : ""));
        if (!f.accentColors().isEmpty()) j.add("Accent colours: " + enumWords(f.accentColors()));
        if (f.patternType() != null) j.add("Pattern: " + f.patternType().label());
        if (f.weaveTexture() != null) j.add("Weave: " + f.weaveTexture().name().toLowerCase(Locale.ROOT).replace('_', ' '));
        if (f.rawDescription() != null) j.add(f.rawDescription());
        if (f.visualSummary() != null) j.add(f.visualSummary());
        return j.toString();
    }

    /** Deterministic visual summary used when no VLM is configured. */
    public static String visualSummary(ColorFamily base, String baseLabel, List<ColorFamily> accents,
                                       PatternType pattern, WeaveTexture weave) {
        if (base == null && pattern == null) return null;
        StringBuilder sb = new StringBuilder();
        String colour = baseLabel != null ? baseLabel.toLowerCase(Locale.ROOT) : base != null ? base.label() : "";
        sb.append(capitalise(colour.isBlank() ? "Fabric" : colour));
        if (weave != null && weave != WeaveTexture.OTHER) sb.append(' ').append(weave.name().toLowerCase(Locale.ROOT).replace('_', ' '));
        if (pattern == null || pattern == PatternType.SOLID) {
            sb.append(", solid");
        } else {
            sb.append(" with ");
            if (!accents.isEmpty()) sb.append(enumWords(accents).replace(", ", " and ")).append(' ');
            sb.append(pattern.label());
        }
        return sb.append('.').toString();
    }

    public static String tsAttributes(FabricRecord f) {
        StringJoiner j = new StringJoiner(" ");
        j.add(f.compositionText());
        if (f.baseColor() != null) j.add(f.baseColor().label());
        if (f.baseColorLabel() != null) j.add(f.baseColorLabel());
        f.accentColors().forEach(c -> j.add(c.label()));
        if (f.patternType() != null) j.add(f.patternType().label());
        if (f.weaveTexture() != null) j.add(f.weaveTexture().name().toLowerCase(Locale.ROOT).replace('_', ' '));
        f.garmentTypes().forEach(g -> j.add(g.name().toLowerCase(Locale.ROOT)));
        return j.toString();
    }

    private static String weightClass(int gsm) {
        if (gsm < 160) return "lightweight";
        if (gsm < 260) return "light to mid weight";
        if (gsm < 340) return "mid weight";
        return "heavyweight";
    }

    private static String enumWords(Collection<? extends Enum<?>> values) {
        return values.stream().map(v -> v.name().toLowerCase(Locale.ROOT).replace('_', ' ')).collect(Collectors.joining(", "));
    }

    private static String capitalise(String s) {
        return s.isEmpty() ? s : Character.toUpperCase(s.charAt(0)) + s.substring(1);
    }

    static List<GarmentType> sorted(Collection<GarmentType> g) {
        return g.stream().sorted().toList();
    }
}
