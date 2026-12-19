package com.fabricassistant.search;

import com.fabricassistant.query.RuleBasedQueryParser;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

class SearchServiceUnitTest {

    @Test
    void tsQueryDropsStopwordsAndKeepsSkus() {
        assertThat(SearchService.tsQuery("light blue with red pattern 100% cotton for a jacket"))
                .isEqualTo("light | blue | red | pattern | 100 | cotton | jacket");
        assertThat(SearchService.tsQuery("AUR-1013")).isEqualTo("aur | 1013 | aur1013");
        assertThat(SearchService.tsQuery("for a")).isNull();
    }

    @Test
    void skuTokens() {
        assertThat(SearchService.skuTokens("show me AUR-1013 and hf_2004 in 220-380 gsm light-blue"))
                .containsExactly("aur-1013", "hf_2004");
    }

    @Test
    void relaxationTiersLoosenProgressively() {
        var c = RuleBasedQueryParser.parse("light blue with red pattern 100% cotton for a jacket");
        List<SearchFilter> tiers = SearchService.tiers(c, List.of());
        assertThat(tiers).extracting(SearchFilter::tier).containsExactly("STRICT", "RELAXED", "BROAD");
        assertThat(tiers.get(0).fibers().getFirst().minPercentage()).isEqualTo(100);
        assertThat(tiers.get(0).accentColorsAll()).isNotEmpty();
        assertThat(tiers.get(1).fibers().getFirst().minPercentage()).isEqualTo(85);
        assertThat(tiers.get(1).accentColorsAll()).isEmpty();
        assertThat(tiers.get(1).weightGsm().min()).isEqualTo(176);
        assertThat(tiers.get(2).baseColors()).isEmpty();
        assertThat(tiers.get(2).fibers().getFirst().minPercentage()).isEqualTo(1);
        assertThat(tiers.get(2).boosts().accentColors()).isNotEmpty();
    }
}
