package com.fabricassistant.normalize;

import com.fabricassistant.domain.Composition;
import com.fabricassistant.domain.Fiber;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

import java.math.BigDecimal;

import static org.assertj.core.api.Assertions.assertThat;

class CompositionParserTest {

    @ParameterizedTest
    @CsvSource(delimiter = '|', value = {
            "100% CO                       | 100% Cotton",
            "100% cotton                   | 100% Cotton",
            "98% cotone 2% EA              | 98% Cotton / 2% Elastane",
            "55% linen 45% cotton          | 55% Linen / 45% Cotton",
            "WO 70 / SE 30                 | 70% Wool / 30% Silk",
            "Super 130s Wool               | 100% Wool",
            "Super 150's                   | 100% Wool",
            "90% wool 10% cashmere         | 90% Wool / 10% Cashmere",
            "50% wool 30% silk 20% linen   | 50% Wool / 30% Silk / 20% Linen",
            "100% LI                       | 100% Linen",
            "97% CO 3% EA                  | 97% Cotton / 3% Elastane",
            "100% cupro                    | 100% Cupro",
            "pure virgin wool              | 100% Wool",
    })
    void normalisesMillStrings(String raw, String expected) {
        assertThat(CompositionParser.parse(raw).toText()).isEqualTo(expected);
    }

    @Test
    void sharesAlwaysSumTo100() {
        Composition c = CompositionParser.parse("33% cotton 33% linen 33% silk");
        BigDecimal total = c.shares().stream().map(s -> s.percentage()).reduce(BigDecimal.ZERO, BigDecimal::add);
        assertThat(total).isEqualByComparingTo("100");
        assertThat(c.percentageOf(Fiber.COTTON)).isEqualByComparingTo("33.33");
    }

    @Test
    void unknownCompositionIsEmpty() {
        assertThat(CompositionParser.parse("see label").isEmpty()).isTrue();
        assertThat(CompositionParser.parse(null).isEmpty()).isTrue();
    }

    @Test
    void readsSuperNumber() {
        assertThat(CompositionParser.superNumber("Super 130s Wool")).contains(130);
    }
}
