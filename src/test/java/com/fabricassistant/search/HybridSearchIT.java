package com.fabricassistant.search;

import com.fabricassistant.IntegrationTestBase;
import com.fabricassistant.domain.MatchType;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

class HybridSearchIT extends IntegrationTestBase {

    @Autowired
    SearchService search;

    private SearchService.Response run(String q) {
        return search.search(new SearchService.Request(q, 20, true, List.of()));
    }

    private static List<String> skus(SearchService.Response r, MatchType type) {
        return r.results().stream().filter(i -> i.matchType() == type).map(SearchResultItem::skuCode).toList();
    }

    @Test
    void specExampleReturnsVerifiedExactMatchesFirst() {
        SearchService.Response r = run("light blue with red pattern 100% cotton for a jacket");

        assertThat(skus(r, MatchType.EXACT)).containsExactlyInAnyOrder("AUR-1001", "AUR-1002", "AUR-1012");
        assertThat(r.results().subList(0, 3)).allMatch(i -> i.matchType() == MatchType.EXACT);
        assertThat(r.meta().textVectorUsed()).isTrue();
        // Fewer than 5 exact matches -> relaxation ran and near matches are tagged with caveats.
        assertThat(r.meta().tiersRun()).contains("RELAXED");
        SearchResultItem stretch = r.results().stream().filter(i -> i.skuCode().equals("AUR-1003")).findFirst().orElseThrow();
        assertThat(stretch.matchType()).isEqualTo(MatchType.PARTIAL);
        assertThat(stretch.caveats()).contains("98% Cotton / 2% Elastane (asked for 100% cotton)");
        // Wool look-alike is never presented as an exact match.
        assertThat(skus(r, MatchType.EXACT)).doesNotContain("HF-2015");
        assertThat(r.summary()).startsWith("Found 3 exact matches in 100% cotton with a light blue base and red pattern suited for jackets");
        SearchResultItem first = r.results().getFirst();
        assertThat(first.imageUrl()).startsWith("/assets/swatches/cropped/aurora/");
        assertThat(first.scoreBreakdown().attributeScore()).isGreaterThan(0.9);
    }

    @Test
    void exactOnlyWhenNearMatchesExcluded() {
        SearchService.Response r = search.search(new SearchService.Request(
                "light blue with red pattern 100% cotton for a jacket", 20, false, List.of()));
        assertThat(r.results()).isNotEmpty().allMatch(i -> i.matchType() == MatchType.EXACT);
        assertThat(r.meta().tiersRun()).containsExactly("STRICT");
    }

    @Test
    void millFilterRestrictsResults() {
        SearchService.Response r = search.search(new SearchService.Request("light blue jacket", 20, true, List.of("harrow_finch")));
        assertThat(r.results()).isNotEmpty().allMatch(i -> i.mill().equals("Harrow & Finch Weavers"));
    }

    @Test
    void skuLookupViaLexicalSearch() {
        SearchService.Response r = run("AUR-1013");
        assertThat(r.results().getFirst().skuCode()).isEqualTo("AUR-1013");
        assertThat(r.results().getFirst().scoreBreakdown().lexicalRank()).isEqualTo(1);
    }

    @Test
    void relaxationFindsCloseColoursWhenStrictTierIsEmpty() {
        // "blue" is a different colour family from the light blue stripes in the catalogue.
        SearchService.Response r = run("blue and white stripe linen cotton");
        assertThat(r.meta().tiersRun()).containsExactly("STRICT", "RELAXED", "BROAD");
        assertThat(r.results().stream().limit(5).map(SearchResultItem::skuCode)).contains("AUR-1008");
    }

    @Test
    void normalisedSpecsAreStored() {
        record Spec(String composition, Integer gsm, String base, String pattern) {
        }
        Spec s = jdbc.sql("SELECT composition_text, weight_gsm, base_color, pattern_type FROM fabrics WHERE sku_code = 'AUR-1012'")
                .query((rs, i) -> new Spec(rs.getString(1), rs.getInt(2), rs.getString(3), rs.getString(4))).single();
        assertThat(s).isEqualTo(new Spec("100% Cotton", 280, "LIGHT_BLUE", "HOUNDSTOOTH"));
        Integer gsm = jdbc.sql("SELECT weight_gsm FROM fabrics WHERE sku_code = 'AUR-1013'").query(Integer.class).single();
        assertThat(gsm).isEqualTo(305);
        String comp = jdbc.sql("SELECT composition_text FROM fabrics WHERE sku_code = 'HF-2001'").query(String.class).single();
        assertThat(comp).isEqualTo("100% Wool");
    }
}
