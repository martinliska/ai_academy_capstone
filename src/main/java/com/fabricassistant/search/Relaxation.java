package com.fabricassistant.search;

import com.fabricassistant.domain.PatternType;
import com.fabricassistant.query.Constraint;
import com.fabricassistant.query.FiberRequirement;

import java.util.List;
import java.util.Locale;
import java.util.Optional;

/**
 * One step of loosening a {@link SearchFilter}: the actions the search agent can take with its
 * {@code relax_constraint} tool. Each step removes or widens one hard SQL filter. The boosts stay,
 * so fabrics that still match the dropped criterion keep ranking first, and every result is still
 * verified against the <em>original</em> request, so its caveats show what was given up.
 */
public enum Relaxation {

    FIBER_PERCENTAGE(Constraint.FIBERS, "Lower each fibre minimum of 50% or more by 15 points (100% cotton -> at least 85%)"),
    FIBER_PRESENCE(Constraint.FIBERS, "Only require the requested fibres to be present in any amount"),
    WEIGHT_WIDEN(Constraint.WEIGHT, "Widen the weight range by 20% on both ends"),
    WEIGHT_REMOVE(Constraint.WEIGHT, "Drop the weight filter"),
    ACCENT_COLOR(Constraint.ACCENT_COLOR, "Stop requiring the pattern/accent colours (they still rank first)"),
    PATTERN_TYPE(Constraint.PATTERN, "Accept any pattern instead of the named pattern types"),
    PATTERNED(Constraint.PATTERN, "Accept both solid and patterned cloth"),
    BASE_COLOR(Constraint.BASE_COLOR, "Stop requiring the ground colour (it still ranks first)"),
    WEAVE(Constraint.WEAVE, "Stop requiring the weave");

    private final Constraint constraint;
    private final String description;

    Relaxation(Constraint constraint, String description) {
        this.constraint = constraint;
        this.description = description;
    }

    public Constraint constraint() {
        return constraint;
    }

    public String description() {
        return description;
    }

    public static Optional<Relaxation> parse(String value) {
        if (value == null) return Optional.empty();
        try {
            return Optional.of(valueOf(value.trim().toUpperCase(Locale.ROOT).replace(' ', '_').replace('-', '_')));
        } catch (IllegalArgumentException e) {
            return Optional.empty();
        }
    }

    /** The loosened filter, or empty when this step changes nothing (already relaxed, or never constrained). */
    public Optional<SearchFilter> apply(SearchFilter f) {
        SearchFilter out = switch (this) {
            case FIBER_PERCENTAGE -> f.withFibers(f.fibers().stream()
                    .map(r -> r.minPercentage() >= 50 ? new FiberRequirement(r.fiber(), r.minPercentage() - 15) : r).toList());
            case FIBER_PRESENCE -> f.withFibers(f.fibers().stream().map(r -> new FiberRequirement(r.fiber(), 1)).toList());
            case WEIGHT_WIDEN -> f.weightGsm() == null ? f : f.withWeight(f.weightGsm().widen(0.2));
            case WEIGHT_REMOVE -> f.withWeight(null);
            case ACCENT_COLOR -> f.withAccentColors(List.of());
            case PATTERN_TYPE -> f.withPatternTypes(List.of(),
                    f.patterned() != null ? f.patterned() : f.patternTypes().isEmpty() ? null
                            : Boolean.valueOf(f.patternTypes().stream().anyMatch(PatternType::isPatterned)));
            case PATTERNED -> f.withPatternTypes(List.of(), null);
            case BASE_COLOR -> f.withBaseColors(List.of());
            case WEAVE -> f.withWeaves(List.of());
        };
        return out.equals(f) ? Optional.empty() : Optional.of(out);
    }
}
