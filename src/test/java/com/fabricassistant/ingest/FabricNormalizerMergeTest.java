package com.fabricassistant.ingest;

import com.fabricassistant.domain.ColorFamily;
import com.fabricassistant.domain.PatternType;
import com.fabricassistant.domain.WeaveTexture;
import com.fabricassistant.enrich.SwatchVisualAttributes;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

class FabricNormalizerMergeTest {

    private final FabricNormalizer.Visual mill = new FabricNormalizer.Visual(ColorFamily.LIGHT_BLUE, "sky blue",
            List.of(ColorFamily.RED, ColorFamily.WHITE), PatternType.CHECK, WeaveTexture.TWILL, null);

    private static SwatchVisualAttributes vlm(String base, List<String> accents, String pattern, String weave) {
        return new SwatchVisualAttributes(base, null, accents, pattern, weave, "summary");
    }

    @Test
    void vlmWinsForWhatItRecognises() {
        FabricNormalizer.Visual v = FabricNormalizer.merge(mill, vlm("NAVY", List.of("YELLOW"), "STRIPE", "OXFORD"));
        assertThat(v.baseColor()).isEqualTo(ColorFamily.NAVY);
        assertThat(v.accentColors()).containsExactly(ColorFamily.YELLOW);
        assertThat(v.patternType()).isEqualTo(PatternType.STRIPE);
        assertThat(v.weave()).isEqualTo(WeaveTexture.TWILL); // the mill knows the weave better than a photo
        assertThat(v.vlmSummary()).isEqualTo("summary");
    }

    @Test
    void keepsTheMillsMoreSpecificPatternAndAccents() {
        FabricNormalizer.Visual windowpane = new FabricNormalizer.Visual(ColorFamily.LIGHT_BLUE, "sky blue",
                List.of(ColorFamily.RED, ColorFamily.WHITE), PatternType.WINDOWPANE, null, null);
        FabricNormalizer.Visual v = FabricNormalizer.merge(windowpane, vlm("LIGHT_BLUE", List.of("RED"), "CHECK", null));
        assertThat(v.patternType()).isEqualTo(PatternType.WINDOWPANE);
        assertThat(v.accentColors()).containsExactly(ColorFamily.RED, ColorFamily.WHITE);
        // a herringbone the VLM can only call "other"
        FabricNormalizer.Visual herringbone = new FabricNormalizer.Visual(ColorFamily.BROWN, null, List.of(),
                PatternType.HERRINGBONE, null, null);
        assertThat(FabricNormalizer.merge(herringbone, vlm("BROWN", List.of(), "OTHER", null)).patternType())
                .isEqualTo(PatternType.HERRINGBONE);
        // ...but a real contradiction still goes to the VLM
        assertThat(FabricNormalizer.merge(windowpane, vlm("LIGHT_BLUE", List.of("RED"), "STRIPE", null)).patternType())
                .isEqualTo(PatternType.STRIPE);
    }

    @Test
    void explicitlyNoAccentsClearsThem() {
        assertThat(FabricNormalizer.merge(mill, vlm(null, List.of(), "SOLID", null)).accentColors()).isEmpty();
    }

    @Test
    void unrecognisedOrMissingValuesKeepMillData() {
        FabricNormalizer.Visual junk = FabricNormalizer.merge(mill, vlm("unknown", List.of("N/A"), "sparkly", "???"));
        assertThat(junk.baseColor()).isEqualTo(ColorFamily.LIGHT_BLUE);
        assertThat(junk.accentColors()).containsExactly(ColorFamily.RED, ColorFamily.WHITE);
        assertThat(junk.patternType()).isEqualTo(PatternType.CHECK);
        assertThat(FabricNormalizer.merge(mill, vlm(null, null, null, null)).accentColors())
                .containsExactly(ColorFamily.RED, ColorFamily.WHITE);
    }
}
