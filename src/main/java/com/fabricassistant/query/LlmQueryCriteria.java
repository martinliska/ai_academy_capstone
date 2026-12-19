package com.fabricassistant.query;

import com.fasterxml.jackson.annotation.JsonPropertyDescription;

import java.util.List;

/**
 * Wire format for the LLM's structured output. Values are plain strings so a slightly-off enum
 * value from the model degrades to "ignored" instead of failing the whole parse; it is validated
 * and normalised into {@link FabricQueryCriteria} by {@link LlmQueryParser}.
 */
public record LlmQueryCriteria(
        @JsonPropertyDescription("Fibre requirements. Use minPercentage 100 for 'pure'/'100%'; for a fibre named without a percentage use 50.")
        List<Fiber> requiredFibers,
        @JsonPropertyDescription("Explicit weight lower bound in g/m2, only if the user gave a weight. Convert oz/yd2 with 1 oz = 34 g/m2.")
        Integer weightGsmMin,
        @JsonPropertyDescription("Explicit weight upper bound in g/m2, only if the user gave a weight.")
        Integer weightGsmMax,
        @JsonPropertyDescription("Garments the cloth is for: JACKET, SUITING, SHIRTING, TROUSERS, OVERCOAT, LINING")
        List<String> garmentTypes,
        @JsonPropertyDescription("Ground colour families requested (alternatives if the user says 'or')")
        List<String> baseColors,
        @JsonPropertyDescription("Pattern / secondary colour families, e.g. the 'red' in 'blue with red stripes'")
        List<String> accentColors,
        @JsonPropertyDescription("Specific patterns requested: SOLID, STRIPE, CHECK, WINDOWPANE, HERRINGBONE, HOUNDSTOOTH, MICRO_PATTERN, FLORAL, OTHER")
        List<String> patternTypes,
        @JsonPropertyDescription("true if the user wants any pattern, false if they want a solid/plain cloth, null if unspecified")
        Boolean isPatterned,
        @JsonPropertyDescription("Weaves requested, e.g. TWILL, POPLIN, OXFORD, FLANNEL, HOPSACK, LINEN_WEAVE, SERGE, GABARDINE, SEERSUCKER, TWEED, HERRINGBONE is a pattern not a weave")
        List<String> weaves,
        @JsonPropertyDescription("Cleaned descriptive query for full-text and semantic search (keep weave, mill, feel and use words)")
        String semanticTextQuery,
        @JsonPropertyDescription("Short visual phrase for image search, e.g. 'light blue woven fabric with red pattern'")
        String visualQuery,
        @JsonPropertyDescription("Which criteria the user stated explicitly (not inferred): FIBERS, WEIGHT, GARMENT, BASE_COLOR, ACCENT_COLOR, PATTERN, WEAVE")
        List<String> explicitConstraints) {

    public record Fiber(
            @JsonPropertyDescription("COTTON, WOOL, LINEN, SILK, CASHMERE, MOHAIR, ALPACA, ELASTANE, POLYESTER, POLYAMIDE, VISCOSE, CUPRO, MODAL")
            String fiber,
            Integer minPercentage) {
    }
}
