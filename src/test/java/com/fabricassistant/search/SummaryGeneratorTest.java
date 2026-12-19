package com.fabricassistant.search;

import com.fabricassistant.domain.MatchType;
import com.fabricassistant.query.RuleBasedQueryParser;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

class SummaryGeneratorTest {

    private static SearchResultItem item(String sku, String comp, MatchType type) {
        return new SearchResultItem(1, "Mill", "Cat", sku, comp, 260, "LIGHT_BLUE", List.of("RED"), "CHECK", null,
                null, null, type, 0.9, "", List.of(), List.of(), "", "STRICT", null);
    }

    @Test
    void templateMatchesSpecWording() {
        var c = RuleBasedQueryParser.parse("light blue with red pattern 100% cotton for a jacket");
        var results = List.of(item("A-1", "100% Cotton", MatchType.EXACT), item("A-2", "100% Cotton", MatchType.EXACT),
                item("A-3", "100% Cotton", MatchType.EXACT), item("A-4", "100% Cotton", MatchType.EXACT),
                item("A-5", "98% Cotton / 2% Elastane", MatchType.PARTIAL));
        assertThat(SummaryGenerator.template(c, results)).isEqualTo(
                "Found 4 exact matches in 100% cotton with a light blue base and red pattern suited for jackets, plus 1 near match.");
    }

    @Test
    void groundingRejectsInventedSkusAndPercentages() {
        var results = List.of(item("AUR-1001", "100% Cotton", MatchType.EXACT));
        assertThat(SummaryGenerator.grounded("AUR-1001 is a 100% cotton windowpane.", results)).isTrue();
        assertThat(SummaryGenerator.grounded("Try AUR-9999 as well.", results)).isFalse();
        assertThat(SummaryGenerator.grounded("It is 95% cotton.", results)).isFalse();
    }
}
