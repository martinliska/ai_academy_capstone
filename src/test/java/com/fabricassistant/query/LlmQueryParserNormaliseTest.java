package com.fabricassistant.query;

import com.fabricassistant.domain.ColorFamily;
import com.fabricassistant.domain.Fiber;
import com.fabricassistant.domain.IntRange;
import com.fabricassistant.domain.PatternType;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

class LlmQueryParserNormaliseTest {

    @Test
    void cleansModelOutputAndInfersWeightFromGarment() {
        LlmQueryCriteria raw = new LlmQueryCriteria(
                List.of(new LlmQueryCriteria.Fiber("cotton", 100), new LlmQueryCriteria.Fiber("unobtainium", 5)),
                null, null, List.of("jacket"), List.of("light blue"), List.of("RED", "light blue"),
                List.of("Windowpane", "plaid-ish"), null, List.of(), "light blue red cotton jacket", "",
                List.of("FIBERS", "BASE_COLOR", "ACCENT_COLOR", "WEIGHT", "GARMENT"));
        FabricQueryCriteria c = LlmQueryParser.normalise("light blue 100% cotton jacket with a red windowpane", raw);
        assertThat(c.requiredFibers()).containsExactly(new FiberRequirement(Fiber.COTTON, 100));
        assertThat(c.baseColors()).containsExactly(ColorFamily.LIGHT_BLUE);
        assertThat(c.accentColors()).containsExactly(ColorFamily.RED);
        assertThat(c.isPatterned()).isTrue();
        assertThat(c.weightGsmRange()).isEqualTo(new IntRange(220, 380));
        assertThat(c.explicitConstraints()).doesNotContain(Constraint.WEIGHT);
        assertThat(c.visualQuery()).isNull();
    }

    private static LlmQueryCriteria answer(List<LlmQueryCriteria.Fiber> fibers, Integer min, Integer max) {
        return new LlmQueryCriteria(fibers, min, max, List.of(), List.of("BEIGE"), List.of(), List.of(), null,
                List.of(), null, null, List.of("FIBERS", "WEIGHT", "BASE_COLOR"));
    }

    @Test
    void dropsFibresTheRequestNeverMentions() {
        FabricQueryCriteria c = LlmQueryParser.normalise("light blue hopsack",
                answer(List.of(new LlmQueryCriteria.Fiber("COTTON", 50)), null, null));
        assertThat(c.requiredFibers()).isEmpty();
        assertThat(c.explicitConstraints()).doesNotContain(Constraint.FIBERS);
        // ...but keeps fibres implied by words the rule parser knows
        assertThat(LlmQueryParser.normalise("stretch navy chinos",
                answer(List.of(new LlmQueryCriteria.Fiber("ELASTANE", 1)), null, null)).requiredFibers())
                .containsExactly(new FiberRequirement(Fiber.ELASTANE, 1));
    }

    @Test
    void statedWeightsAreParsedInCodeNotByTheModel() {
        FabricQueryCriteria c = LlmQueryParser.normalise("khaki cotton twill 9oz", answer(List.of(), 260, 300));
        assertThat(c.weightGsmRange()).isEqualTo(new IntRange(275, 336)); // 9 oz/yd2 = 305 g/m2, +/-10%
        assertThat(c.explicitConstraints()).contains(Constraint.WEIGHT);
    }

    @Test
    void aGenericPatternMeansAnyPattern() {
        LlmQueryCriteria raw = new LlmQueryCriteria(List.of(), null, null, List.of(), List.of("LIGHT_BLUE"), List.of("RED"),
                List.of("OTHER"), null, List.of(), null, null, List.of("BASE_COLOR", "ACCENT_COLOR", "PATTERN"));
        FabricQueryCriteria c = LlmQueryParser.normalise("light blue with red pattern", raw);
        assertThat(c.patternTypes()).isEmpty();
        assertThat(c.isPatterned()).isTrue();
    }

    private static LlmQueryCriteria said(List<LlmQueryCriteria.Fiber> fibers, List<String> base, List<String> accent,
                                         List<String> patterns, Boolean patterned, List<String> weaves) {
        return new LlmQueryCriteria(fibers, null, null, List.of(), base, accent, patterns, patterned, weaves, null, null,
                List.of("FIBERS", "BASE_COLOR", "ACCENT_COLOR", "PATTERN", "WEAVE"));
    }

    @Test
    void solidOnlyWhenTheRequestSaysSo() {
        FabricQueryCriteria c = LlmQueryParser.normalise("white poplin shirt",
                said(List.of(), List.of("WHITE"), List.of(), List.of("SOLID"), false, List.of("POPLIN")));
        assertThat(c.patternTypes()).isEmpty();
        assertThat(c.isPatterned()).isNull();
        assertThat(c.explicitConstraints()).doesNotContain(Constraint.PATTERN);
        assertThat(c.weaves()).containsExactly(com.fabricassistant.domain.WeaveTexture.POPLIN);
        FabricQueryCriteria plain = LlmQueryParser.normalise("plain white poplin shirt",
                said(List.of(), List.of("WHITE"), List.of(), List.of("SOLID"), false, List.of()));
        assertThat(plain.isPatterned()).isFalse();
    }

    @Test
    void onlyColoursTheRequestNames() {
        // a colour invented for a stripe nobody coloured
        FabricQueryCriteria chalk = LlmQueryParser.normalise("charcoal chalkstripe suit",
                said(List.of(), List.of("CHARCOAL"), List.of("LIGHT_GREY"), List.of("STRIPE"), true, List.of()));
        assertThat(chalk.baseColors()).containsExactly(ColorFamily.CHARCOAL);
        assertThat(chalk.accentColors()).isEmpty();
        // with one colour the rules decide ground vs lines, and map the name ("camel" is tan, not brown)
        assertThat(LlmQueryParser.normalise("pink gingham shirt",
                said(List.of(), List.of(), List.of("PINK"), List.of("CHECK"), true, List.of())).baseColors())
                .containsExactly(ColorFamily.PINK);
        assertThat(LlmQueryParser.normalise("camel overcoat",
                said(List.of(), List.of("BROWN"), List.of(), List.of(), null, List.of())).baseColors())
                .containsExactly(ColorFamily.TAN);
        // with several, the model's split is kept
        FabricQueryCriteria two = LlmQueryParser.normalise("powder-blue cloth with a crimson windowpane",
                said(List.of(), List.of("LIGHT_BLUE"), List.of("RED"), List.of("WINDOWPANE"), true, List.of()));
        assertThat(two.baseColors()).containsExactly(ColorFamily.LIGHT_BLUE);
        assertThat(two.accentColors()).containsExactly(ColorFamily.RED);
        assertThat(two.patternTypes()).containsExactly(PatternType.WINDOWPANE);
    }

    @Test
    void fibrePercentagesComeFromTheText() {
        FabricQueryCriteria blend = LlmQueryParser.normalise("summer jacket in wool silk and linen", said(List.of(
                new LlmQueryCriteria.Fiber("WOOL", 50), new LlmQueryCriteria.Fiber("SILK", 50), new LlmQueryCriteria.Fiber("LINEN", 50)),
                List.of(), List.of(), List.of(), null, List.of()));
        assertThat(blend.requiredFibers()).extracting(FiberRequirement::minPercentage).containsOnly(1);
        assertThat(LlmQueryParser.normalise("all cotton for a sports coat",
                said(List.of(new LlmQueryCriteria.Fiber("COTTON", 50)), List.of(), List.of(), List.of(), null, List.of()))
                .requiredFibers()).containsExactly(new FiberRequirement(Fiber.COTTON, 100));
    }
}
