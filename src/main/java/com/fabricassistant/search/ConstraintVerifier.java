package com.fabricassistant.search;

import com.fabricassistant.domain.ColorFamily;
import com.fabricassistant.domain.FiberShare;
import com.fabricassistant.domain.GarmentType;
import com.fabricassistant.domain.IntRange;
import com.fabricassistant.domain.MatchType;
import com.fabricassistant.domain.PatternType;
import com.fabricassistant.query.Constraint;
import com.fabricassistant.query.FabricQueryCriteria;
import com.fabricassistant.query.FiberRequirement;

import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.stream.Collectors;

/**
 * Deterministic verification of every candidate against the criteria (FR-5.1). Whatever the
 * retrieval tier, a result is EXACT only if it satisfies every criterion it can be checked against.
 * Unknown values (e.g. a mill that publishes no weight) are reported as caveats, not failures.
 */
public final class ConstraintVerifier {

    private ConstraintVerifier() {
    }

    public static Verification verify(FabricRow f, FabricQueryCriteria c) {
        List<String> reasons = new ArrayList<>();
        List<String> caveats = new ArrayList<>();
        boolean exact = true;

        // Fibres
        for (FiberRequirement req : c.requiredFibers()) {
            BigDecimal actual = f.composition().stream().filter(s -> s.fiber() == req.fiber())
                    .map(FiberShare::percentage).reduce(BigDecimal.ZERO, BigDecimal::add);
            String asked = (req.minPercentage() >= 100 ? "100% " : req.minPercentage() > 1 ? "≥" + req.minPercentage() + "% " : "")
                    + req.fiber().label().toLowerCase(Locale.ROOT);
            if (f.composition().isEmpty()) {
                caveats.add("Composition not machine-readable (\"" + f.compositionText() + "\"); asked for " + asked);
                exact = false;
            } else if (actual.compareTo(BigDecimal.valueOf(req.minPercentage())) >= 0) {
                reasons.add(f.compositionText());
            } else {
                caveats.add(f.compositionText() + " (asked for " + asked + ")");
                exact = false;
            }
        }

        // Weight (explicit range or inferred from the garment)
        IntRange range = c.weightGsmRange();
        if (range != null) {
            String purpose = purpose(c);
            if (f.weightGsm() == null) {
                caveats.add("Weight not published by the mill");
            } else if (range.contains(f.weightGsm())) {
                reasons.add(f.weightGsm() + " GSM" + (c.isExplicit(Constraint.WEIGHT) ? " within requested " + range + " GSM"
                        : purpose == null ? "" : " suitable for " + purpose));
            } else {
                boolean lighter = range.min() != null && f.weightGsm() < range.min();
                String typical = c.isExplicit(Constraint.WEIGHT) ? "requested " + range + " GSM"
                        : "typical weight" + (purpose == null ? "" : " for " + purpose) + ", " + range + " GSM";
                caveats.add("Weight " + f.weightGsm() + " GSM (" + (lighter ? "lighter" : "heavier") + " than " + typical + ")");
                exact = false;
            }
        }

        // Ground colour
        ColorFamily base = parse(ColorFamily.class, f.baseColor());
        if (!c.baseColors().isEmpty()) {
            if (base != null && c.baseColors().contains(base)) {
                reasons.add(cap(colorLabel(f)) + " ground");
            } else {
                caveats.add((base == null ? "Colour unknown" : cap(colorLabel(f)) + " ground")
                        + " (asked for " + c.baseColors().stream().map(ColorFamily::label).collect(Collectors.joining(" or ")) + ")");
                exact = false;
            }
        }

        // Accent colours: all requested accents must be present
        List<ColorFamily> accents = f.accentColors().stream().map(a -> parse(ColorFamily.class, a)).filter(a -> a != null).toList();
        if (!c.accentColors().isEmpty()) {
            List<ColorFamily> missing = c.accentColors().stream().filter(a -> !accents.contains(a)).toList();
            if (missing.isEmpty()) {
                reasons.add(cap(join(c.accentColors())) + " accents");
            } else {
                caveats.add("No " + join(missing) + " in the pattern"
                        + (accents.isEmpty() ? "" : " (has " + join(accents) + ")"));
                exact = false;
            }
        }

        // Pattern
        PatternType pattern = parse(PatternType.class, f.patternType());
        if (!c.patternTypes().isEmpty()) {
            if (pattern != null && c.patternTypes().contains(pattern)) {
                reasons.add(cap(pattern.label()));
            } else {
                caveats.add((pattern == null ? "Pattern unknown" : cap(pattern.label()))
                        + " (asked for " + c.patternTypes().stream().map(PatternType::label).collect(Collectors.joining(" or ")) + ")");
                exact = false;
            }
        } else if (c.isPatterned() != null) {
            if (f.isPatterned() == null) {
                caveats.add("Pattern unknown");
            } else if (f.isPatterned().equals(c.isPatterned())) {
                reasons.add(c.isPatterned() ? cap(pattern == null ? "patterned" : pattern.label()) : "Solid");
            } else {
                caveats.add(c.isPatterned() ? "Solid cloth (asked for a pattern)" : cap(pattern == null ? "patterned" : pattern.label()) + " (asked for solid)");
                exact = false;
            }
        }

        // Weave: only checked when explicitly requested
        if (!c.weaves().isEmpty() && c.isExplicit(Constraint.WEAVE)) {
            String weave = f.weaveTexture();
            if (weave != null && c.weaves().stream().anyMatch(w -> w.name().equals(weave))) {
                reasons.add(cap(weave.toLowerCase(Locale.ROOT).replace('_', ' ')) + " weave");
            } else {
                caveats.add((weave == null ? "Weave unknown" : cap(weave.toLowerCase(Locale.ROOT).replace('_', ' ')))
                        + " (asked for " + c.weaves().getFirst().name().toLowerCase(Locale.ROOT).replace('_', ' ') + ")");
                exact = false;
            }
        }

        // Garment suitability: informational when no weight is known
        if (!c.garmentTypes().isEmpty() && f.weightGsm() == null) {
            boolean listed = c.garmentTypes().stream().anyMatch(g -> f.garmentTypes().contains(g.name()));
            if (listed) reasons.add("Mill lists it for " + purpose(c));
        }

        MatchType type = exact ? MatchType.EXACT : MatchType.PARTIAL;
        return new Verification(type, badge(type, f, base, accents, pattern), reasons, caveats);
    }

    private static String badge(MatchType type, FabricRow f, ColorFamily base, List<ColorFamily> accents, PatternType pattern) {
        StringBuilder sb = new StringBuilder(type == MatchType.EXACT ? "Exact match: " : "Near match: ");
        sb.append(f.compositionText());
        if (f.weightGsm() != null) sb.append(", ").append(f.weightGsm()).append(" GSM");
        if (base != null) {
            sb.append(", ").append(cap(base.label()));
            if (!accents.isEmpty()) sb.append(" / ").append(cap(join(accents)));
            if (pattern != null && pattern != PatternType.SOLID) sb.append(' ').append(cap(pattern.label()));
        }
        return sb.toString();
    }

    private static String purpose(FabricQueryCriteria c) {
        if (c.garmentTypes().isEmpty()) return null;
        return c.garmentTypes().stream().map(GarmentType::name).map(s -> switch (s) {
            case "SUITING" -> "a suit";
            case "SHIRTING" -> "a shirt";
            case "TROUSERS" -> "trousers";
            case "LINING" -> "lining";
            default -> "a " + s.toLowerCase(Locale.ROOT);
        }).collect(Collectors.joining(" or "));
    }

    private static String colorLabel(FabricRow f) {
        ColorFamily base = parse(ColorFamily.class, f.baseColor());
        return base == null ? "unknown" : base.label();
    }

    private static String join(List<ColorFamily> colors) {
        return colors.stream().map(ColorFamily::label).collect(Collectors.joining(" and "));
    }

    private static String cap(String s) {
        return s == null || s.isEmpty() ? s : Character.toUpperCase(s.charAt(0)) + s.substring(1);
    }

    private static <E extends Enum<E>> E parse(Class<E> type, String v) {
        if (v == null) return null;
        try {
            return Enum.valueOf(type, v);
        } catch (IllegalArgumentException e) {
            return null;
        }
    }
}
