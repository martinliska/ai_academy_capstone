package com.fabricassistant.search;

import com.fabricassistant.query.RuleBasedQueryParser;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

class RelaxationTest {

    private final SearchFilter strict = SearchService.tiers(
            RuleBasedQueryParser.parse("light blue with red pattern 100% cotton for a jacket"), List.of()).getFirst();

    @Test
    void eachStepLoosensOneFilterAndKeepsTheBoosts() {
        SearchFilter f = Relaxation.FIBER_PERCENTAGE.apply(strict).orElseThrow();
        assertThat(f.fibers().getFirst().minPercentage()).isEqualTo(85);
        assertThat(f.accentColorsAll()).isEqualTo(strict.accentColorsAll());
        assertThat(Relaxation.FIBER_PRESENCE.apply(f).orElseThrow().fibers().getFirst().minPercentage()).isEqualTo(1);

        SearchFilter w = Relaxation.WEIGHT_WIDEN.apply(strict).orElseThrow();
        assertThat(w.weightGsm().min()).isEqualTo(176);
        assertThat(Relaxation.WEIGHT_REMOVE.apply(w).orElseThrow().weightGsm()).isNull();

        SearchFilter a = Relaxation.ACCENT_COLOR.apply(strict).orElseThrow();
        assertThat(a.accentColorsAll()).isEmpty();
        assertThat(a.boosts().accentColors()).isNotEmpty();
    }

    @Test
    void stepsThatChangeNothingAreRejected() {
        assertThat(Relaxation.WEAVE.apply(strict)).isEmpty(); // no weave asked for
        SearchFilter noWeight = Relaxation.WEIGHT_REMOVE.apply(strict).orElseThrow();
        assertThat(Relaxation.WEIGHT_WIDEN.apply(noWeight)).isEmpty();
        assertThat(Relaxation.WEIGHT_REMOVE.apply(noWeight)).isEmpty();
    }

    @Test
    void parsesLooseSpelling() {
        assertThat(Relaxation.parse("weight-widen")).contains(Relaxation.WEIGHT_WIDEN);
        assertThat(Relaxation.parse("colour")).isEmpty();
    }
}
