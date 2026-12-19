package com.fabricassistant.search;

/** Per-signal ranks (1-based, null = not retrieved by that signal) and raw scores for one fabric. */
public record RankedCandidate(
        long fabricId,
        Integer lexicalRank, Double lexicalScore,
        Integer textVectorRank, Double textVectorScore,
        Integer imageVectorRank, Double imageVectorScore,
        double attributeScore,
        boolean skuHit) {
}
