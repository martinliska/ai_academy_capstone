package com.fabricassistant.normalize;

import com.fabricassistant.domain.ColorFamily;
import com.fabricassistant.domain.PatternType;
import com.fabricassistant.domain.WeaveTexture;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

class ColorAndPatternNormalizerTest {

    @Test
    void colours() {
        assertThat(ColorNormalizer.normalize("sky blue")).contains(ColorFamily.LIGHT_BLUE);
        assertThat(ColorNormalizer.normalize("LIGHT_BLUE")).contains(ColorFamily.LIGHT_BLUE);
        assertThat(ColorNormalizer.normalize("bordeaux")).contains(ColorFamily.BURGUNDY);
        assertThat(ColorNormalizer.normalize("mid grey")).contains(ColorFamily.GREY);
        assertThat(ColorNormalizer.normalize("camel")).contains(ColorFamily.TAN);
        assertThat(ColorNormalizer.normalize("bottle green")).contains(ColorFamily.GREEN);
        assertThat(ColorNormalizer.normalize("anthracite melange")).contains(ColorFamily.CHARCOAL);
        assertThat(ColorNormalizer.normalize("mystery")).isEmpty();
    }

    @Test
    void patternsAndWeaves() {
        assertThat(PatternNormalizer.pattern("glen check")).contains(PatternType.CHECK);
        assertThat(PatternNormalizer.pattern("chalkstripe")).contains(PatternType.STRIPE);
        assertThat(PatternNormalizer.pattern("Window pane")).contains(PatternType.WINDOWPANE);
        assertThat(PatternNormalizer.pattern("WINDOWPANE")).contains(PatternType.WINDOWPANE);
        assertThat(PatternNormalizer.weave("linen weave")).contains(WeaveTexture.LINEN_WEAVE);
        assertThat(PatternNormalizer.weave("Stretch cotton gabardine")).contains(WeaveTexture.GABARDINE);
    }
}
