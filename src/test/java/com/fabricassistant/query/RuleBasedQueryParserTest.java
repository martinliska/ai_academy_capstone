package com.fabricassistant.query;

import com.fabricassistant.domain.ColorFamily;
import com.fabricassistant.domain.Fiber;
import com.fabricassistant.domain.GarmentType;
import com.fabricassistant.domain.IntRange;
import com.fabricassistant.domain.PatternType;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

class RuleBasedQueryParserTest {

    @Test
    void specExample() {
        FabricQueryCriteria c = RuleBasedQueryParser.parse("light blue with red pattern 100% cotton for a jacket");
        assertThat(c.requiredFibers()).containsExactly(new FiberRequirement(Fiber.COTTON, 100));
        assertThat(c.baseColors()).containsExactly(ColorFamily.LIGHT_BLUE);
        assertThat(c.accentColors()).containsExactly(ColorFamily.RED);
        assertThat(c.isPatterned()).isTrue();
        assertThat(c.garmentTypes()).containsExactly(GarmentType.JACKET);
        assertThat(c.weightGsmRange()).isEqualTo(new IntRange(220, 380));
        assertThat(c.explicitConstraints()).contains(Constraint.FIBERS, Constraint.BASE_COLOR, Constraint.ACCENT_COLOR, Constraint.PATTERN)
                .doesNotContain(Constraint.WEIGHT, Constraint.GARMENT);
        assertThat(c.visualQuery()).isEqualTo("light blue woven fabric with red pattern");
    }

    @Test
    void groundColourBeforePatternWordStaysBase() {
        FabricQueryCriteria c = RuleBasedQueryParser.parse("navy pinstripe suit");
        assertThat(c.baseColors()).containsExactly(ColorFamily.NAVY);
        assertThat(c.accentColors()).isEmpty();
        assertThat(c.patternTypes()).containsExactly(PatternType.STRIPE);
        assertThat(c.weightGsmRange()).isEqualTo(GarmentType.SUITING.gsmRange());
    }

    @Test
    void onSplitsAccentFromGround() {
        FabricQueryCriteria c = RuleBasedQueryParser.parse("red windowpane on light blue");
        assertThat(c.baseColors()).containsExactly(ColorFamily.LIGHT_BLUE);
        assertThat(c.accentColors()).containsExactly(ColorFamily.RED);
        assertThat(c.patternTypes()).containsExactly(PatternType.WINDOWPANE);
    }

    @Test
    void alternativesAreAllBaseColours() {
        FabricQueryCriteria c = RuleBasedQueryParser.parse("navy or charcoal wool suit");
        assertThat(c.baseColors()).containsExactly(ColorFamily.NAVY, ColorFamily.CHARCOAL);
        assertThat(c.requiredFibers()).containsExactly(new FiberRequirement(Fiber.WOOL, 50));
        assertThat(c.isPatterned()).isNull();
    }

    @Test
    void explicitWeightBeatsGarmentInference() {
        FabricQueryCriteria c = RuleBasedQueryParser.parse("280gsm navy jacket");
        assertThat(c.weightGsmRange()).isEqualTo(new IntRange(252, 308));
        assertThat(c.isExplicit(Constraint.WEIGHT)).isTrue();
        assertThat(RuleBasedQueryParser.parse("9oz cotton trousers").weightGsmRange()).isEqualTo(new IntRange(275, 336));
    }

    @Test
    void severalBareFibresDescribeABlend() {
        FabricQueryCriteria c = RuleBasedQueryParser.parse("summer jacket in wool silk and linen");
        assertThat(c.requiredFibers()).containsExactly(new FiberRequirement(Fiber.WOOL, 1),
                new FiberRequirement(Fiber.SILK, 1), new FiberRequirement(Fiber.LINEN, 1));
        assertThat(c.weightGsmRange()).isEqualTo(new IntRange(null, 260));
    }

    @Test
    void stretchAndSolid() {
        FabricQueryCriteria c = RuleBasedQueryParser.parse("plain white stretch cotton shirt");
        assertThat(c.requiredFibers()).contains(new FiberRequirement(Fiber.ELASTANE, 1), new FiberRequirement(Fiber.COTTON, 50));
        assertThat(c.isPatterned()).isFalse();
        assertThat(c.baseColors()).containsExactly(ColorFamily.WHITE);
    }

    @Test
    void superNumbersMeanWool() {
        assertThat(RuleBasedQueryParser.parse("Super 130s navy suiting").requiredFibers())
                .containsExactly(new FiberRequirement(Fiber.WOOL, 50));
        assertThat(RuleBasedQueryParser.parse("super 150's wool and cashmere").requiredFibers())
                .extracting(FiberRequirement::fiber).contains(Fiber.WOOL, Fiber.CASHMERE);
        assertThat(RuleBasedQueryParser.parse("superb navy cotton").requiredFibers())
                .extracting(FiberRequirement::fiber).containsExactly(Fiber.COTTON);
    }

    @Test
    void aLoneBrightColourWithALinePatternIsTheLines() {
        FabricQueryCriteria red = RuleBasedQueryParser.parse("red windowpane");
        assertThat(red.baseColors()).isEmpty();
        assertThat(red.accentColors()).containsExactly(ColorFamily.RED);
        FabricQueryCriteria navy = RuleBasedQueryParser.parse("navy pinstripe suit");
        assertThat(navy.baseColors()).containsExactly(ColorFamily.NAVY);
        assertThat(navy.accentColors()).isEmpty();
        assertThat(RuleBasedQueryParser.parse("pink gingham shirt").baseColors()).containsExactly(ColorFamily.PINK);
    }

    @Test
    void notTooHeavyIsLight() {
        assertThat(RuleBasedQueryParser.parse("not too heavy charcoal wool for a three-piece").weightGsmRange())
                .isEqualTo(new IntRange(null, 260));
        assertThat(RuleBasedQueryParser.parse("heavy navy overcoat").weightGsmRange()).isEqualTo(new IntRange(300, null));
    }
}
