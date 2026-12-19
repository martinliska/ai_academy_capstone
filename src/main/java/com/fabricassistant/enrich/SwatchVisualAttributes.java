package com.fabricassistant.enrich;

import com.fasterxml.jackson.annotation.JsonPropertyDescription;

import java.util.List;

/** Structured VLM output for one swatch (FR-2.2). Enum-valued fields are strings and normalised afterwards. */
public record SwatchVisualAttributes(
        @JsonPropertyDescription("Dominant ground colour family, one of: WHITE, CREAM, BEIGE, TAN, BROWN, LIGHT_GREY, GREY, CHARCOAL, BLACK, LIGHT_BLUE, BLUE, NAVY, TEAL, GREEN, OLIVE, YELLOW, ORANGE, RED, BURGUNDY, PINK, PURPLE")
        String visualBaseColor,
        @JsonPropertyDescription("Free-form name of the ground colour as a tailor would say it, e.g. 'powder blue'")
        String rawColorLabel,
        @JsonPropertyDescription("Secondary / pattern colour families, same vocabulary as visualBaseColor; empty for solids")
        List<String> visualAccentColors,
        @JsonPropertyDescription("One of: SOLID, STRIPE, CHECK, WINDOWPANE, HERRINGBONE, HOUNDSTOOTH, MICRO_PATTERN, FLORAL, OTHER")
        String patternType,
        @JsonPropertyDescription("Weave if visible, one of: PLAIN, TWILL, POPLIN, OXFORD, FLANNEL, HOPSACK, LINEN_WEAVE, SERGE, GABARDINE, SATIN, SEERSUCKER, BASKETWEAVE, TWEED, DENIM, CORDUROY, VELVET, JERSEY, DOBBY, OTHER")
        String weaveTexture,
        @JsonPropertyDescription("1-2 objective sentences on colours, pattern and texture. No marketing language, no fibre claims.")
        String visualSummary) {
}
