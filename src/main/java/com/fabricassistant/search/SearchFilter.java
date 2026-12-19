package com.fabricassistant.search;

import com.fabricassistant.domain.ColorFamily;
import com.fabricassistant.domain.GarmentType;
import com.fabricassistant.domain.IntRange;
import com.fabricassistant.domain.PatternType;
import com.fabricassistant.domain.WeaveTexture;
import com.fabricassistant.query.FiberRequirement;

import java.util.List;

/**
 * Hard SQL filters for one retrieval tier plus the attribute preferences used for boosting.
 * Filters narrow the candidate set; boosts only reorder it.
 */
public record SearchFilter(
        String tier,
        List<String> millCodes,
        // hard filters
        List<FiberRequirement> fibers,
        IntRange weightGsm,
        List<ColorFamily> baseColors,
        List<ColorFamily> accentColorsAll,
        List<PatternType> patternTypes,
        Boolean patterned,
        List<WeaveTexture> weaves,
        // soft boosts
        Boosts boosts) {

    public SearchFilter withTier(String name) {
        return new SearchFilter(name, millCodes, fibers, weightGsm, baseColors, accentColorsAll, patternTypes, patterned, weaves, boosts);
    }

    public SearchFilter withFibers(List<FiberRequirement> f) {
        return new SearchFilter(tier, millCodes, f, weightGsm, baseColors, accentColorsAll, patternTypes, patterned, weaves, boosts);
    }

    public SearchFilter withWeight(IntRange w) {
        return new SearchFilter(tier, millCodes, fibers, w, baseColors, accentColorsAll, patternTypes, patterned, weaves, boosts);
    }

    public SearchFilter withBaseColors(List<ColorFamily> c) {
        return new SearchFilter(tier, millCodes, fibers, weightGsm, c, accentColorsAll, patternTypes, patterned, weaves, boosts);
    }

    public SearchFilter withAccentColors(List<ColorFamily> c) {
        return new SearchFilter(tier, millCodes, fibers, weightGsm, baseColors, c, patternTypes, patterned, weaves, boosts);
    }

    public SearchFilter withPatternTypes(List<PatternType> p, Boolean isPatterned) {
        return new SearchFilter(tier, millCodes, fibers, weightGsm, baseColors, accentColorsAll, p, isPatterned, weaves, boosts);
    }

    public SearchFilter withWeaves(List<WeaveTexture> w) {
        return new SearchFilter(tier, millCodes, fibers, weightGsm, baseColors, accentColorsAll, patternTypes, patterned, w, boosts);
    }

    public record Boosts(List<ColorFamily> baseColors, List<ColorFamily> accentColors, List<PatternType> patternTypes,
                         Boolean patterned, List<GarmentType> garments, List<WeaveTexture> weaves) {
        public boolean isEmpty() {
            return baseColors.isEmpty() && accentColors.isEmpty() && patternTypes.isEmpty() && patterned == null
                    && garments.isEmpty() && weaves.isEmpty();
        }
    }
}
