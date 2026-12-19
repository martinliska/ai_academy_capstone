package com.fabricassistant.normalize;

import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

class WeightParserTest {

    @Test
    void gramsPerSquareMetre() {
        assertThat(WeightParser.parse("280 gsm", null).gsm()).isEqualTo(280);
        assertThat(WeightParser.parse("270 g/m2", 150)).isEqualTo(new WeightParser.Weight(270, 405));
        assertThat(WeightParser.parse("265 g/m²", null).gsm()).isEqualTo(265);
    }

    @Test
    void gramsPerLinearMetreUsesWidth() {
        WeightParser.Weight w = WeightParser.parse("420 gr/ml", 150);
        assertThat(w.glm()).isEqualTo(420);
        assertThat(w.gsm()).isEqualTo(280);
        assertThat(WeightParser.parse("280 gr/ml", 140).gsm()).isEqualTo(200);
    }

    @Test
    void gramsPerLinearMetreAssumesStandardWidth() {
        assertThat(WeightParser.parse("300 g/mt", null).gsm()).isEqualTo(200);
    }

    @Test
    void ouncesPerSquareYard() {
        assertThat(WeightParser.parse("9 oz", null).gsm()).isEqualTo(305);
        assertThat(WeightParser.parse("11oz", null).gsm()).isEqualTo(373);
    }

    @Test
    void bareNumberIsGsmAndGarbageIsNull() {
        assertThat(WeightParser.parse("250", null).gsm()).isEqualTo(250);
        assertThat(WeightParser.parse("medium", null).gsm()).isNull();
    }

    @Test
    void width() {
        assertThat(WeightParser.parseWidthCm("150 cm")).contains(150);
        assertThat(WeightParser.parseWidthCm(null)).isEmpty();
    }
}
