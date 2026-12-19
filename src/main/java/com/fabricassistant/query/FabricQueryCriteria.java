package com.fabricassistant.query;

import com.fabricassistant.domain.ColorFamily;
import com.fabricassistant.domain.GarmentType;
import com.fabricassistant.domain.IntRange;
import com.fabricassistant.domain.PatternType;
import com.fabricassistant.domain.WeaveTexture;

import java.util.EnumSet;
import java.util.List;
import java.util.Set;

/** Structured intent extracted from a natural-language prompt (FR-3.1). */
public record FabricQueryCriteria(
        List<FiberRequirement> requiredFibers,
        IntRange weightGsmRange,
        List<GarmentType> garmentTypes,
        List<ColorFamily> baseColors,
        List<ColorFamily> accentColors,
        List<PatternType> patternTypes,
        Boolean isPatterned,
        List<WeaveTexture> weaves,
        String semanticTextQuery,
        String visualQuery,
        Set<Constraint> explicitConstraints) {

    public FabricQueryCriteria {
        requiredFibers = requiredFibers == null ? List.of() : List.copyOf(requiredFibers);
        garmentTypes = garmentTypes == null ? List.of() : List.copyOf(garmentTypes);
        baseColors = baseColors == null ? List.of() : List.copyOf(baseColors);
        accentColors = accentColors == null ? List.of() : List.copyOf(accentColors);
        patternTypes = patternTypes == null ? List.of() : List.copyOf(patternTypes);
        weaves = weaves == null ? List.of() : List.copyOf(weaves);
        explicitConstraints = explicitConstraints == null || explicitConstraints.isEmpty()
                ? EnumSet.noneOf(Constraint.class) : EnumSet.copyOf(explicitConstraints);
    }

    public boolean isExplicit(Constraint c) {
        return explicitConstraints.contains(c);
    }

    /** True when colour/pattern intent is present, i.e. the image-vector signal is worth using. */
    public boolean hasVisualIntent() {
        return !baseColors.isEmpty() || !accentColors.isEmpty() || !patternTypes.isEmpty() || Boolean.TRUE.equals(isPatterned);
    }

    /** Criteria for a raw prompt with no structure: lexical + vector search only. */
    public static FabricQueryCriteria rawOnly(String query) {
        return new FabricQueryCriteria(null, null, null, null, null, null, null, null, query, query, null);
    }
}
