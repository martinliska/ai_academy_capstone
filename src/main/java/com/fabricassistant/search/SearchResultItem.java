package com.fabricassistant.search;

import com.fabricassistant.domain.MatchType;

import java.util.List;

/** One swatch card (FR-5.2 / API 5.1). */
public record SearchResultItem(
        long fabricId,
        String mill,
        String catalogue,
        String skuCode,
        String composition,
        Integer weightGsm,
        String baseColor,
        List<String> accentColors,
        String patternType,
        String weaveTexture,
        String imageUrl,
        String sourceUrl,
        MatchType matchType,
        double score,
        String badge,
        List<String> matchReasons,
        List<String> caveats,
        String matchExplanation,
        String retrievalTier,
        ScoreBreakdown scoreBreakdown) {

    public record ScoreBreakdown(Integer lexicalRank, Double lexicalScore, Integer textVectorRank, Double textVectorScore,
                                 Integer imageVectorRank, Double imageVectorScore, double attributeScore) {
    }
}
