package com.fabricassistant.enrich;

import com.fabricassistant.IntegrationTestBase;
import com.fabricassistant.ai.ScriptedChatModel;
import com.fabricassistant.domain.ColorFamily;
import com.fabricassistant.domain.MatchType;
import com.fabricassistant.ingest.IngestionJob;
import com.fabricassistant.search.SearchResultItem;
import com.fabricassistant.search.SearchService;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestInstance;
import org.springframework.ai.chat.model.ChatModel;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;

import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * The VLM enrichment and LLM query-parser paths through Spring AI, with {@link ScriptedChatModel}
 * standing in for the provider: VLM attributes winning over mill metadata, junk and failures
 * degrading to mill data, re-analysis when the VLM is enabled, and the LLM parser with its fallback.
 */
@Import(VisionAndLlmIT.Chat.class)
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
class VisionAndLlmIT extends IntegrationTestBase {

    static final ScriptedChatModel CHAT = new ScriptedChatModel();

    @TestConfiguration
    static class Chat {
        @Bean
        ChatModel scriptedChatModel() {
            return CHAT;
        }
    }

    @DynamicPropertySource
    static void vlmOn(DynamicPropertyRegistry r) {
        r.add("fabric.enrichment.vlm-enabled", () -> true);
        // Some tests fail the provider on purpose; keep the breaker from opening across test methods.
        r.add("fabric.ai.max-attempts", () -> 1);
        r.add("fabric.ai.circuit-breaker.failure-rate-threshold", () -> 100);
    }

    @Autowired
    SearchService search;

    IngestionJob enabled;
    IngestionJob again;

    @Override
    protected boolean loadSampleCatalogues() {
        return false;
    }

    @BeforeAll
    void ingestWithVlm() {
        CHAT.vision.putAll(Map.of(
                // The mill calls it khaki; the photo is clearly olive.
                "AUR-1013", """
                        {"visualBaseColor": "OLIVE", "rawColorLabel": "army olive", "visualAccentColors": [],
                         "patternType": "SOLID", "weaveTexture": "TWILL",
                         "visualSummary": "Olive green cotton twill with a fine diagonal rib."}""",
                // The mill gave no weave; the VLM fills it in.
                "AUR-1016", """
                        {"visualBaseColor": "LIGHT_BLUE", "rawColorLabel": "light blue", "visualAccentColors": ["WHITE"],
                         "patternType": "STRIPE", "weaveTexture": "OXFORD", "visualSummary": "Light blue and white striped oxford."}""",
                // Junk values must not overwrite good mill data.
                "AUR-1002", """
                        {"visualBaseColor": "unknown", "rawColorLabel": null, "visualAccentColors": ["N/A"],
                         "patternType": "sparkly", "weaveTexture": "???", "visualSummary": null}""",
                "AUR-1006", "!timeout"));
        jobs.runNow("AURORA", null, false, false);
        // Simulate rows ingested before the VLM was switched on (and other test classes' rows).
        jdbc.sql("UPDATE fabrics SET enrichment_version = NULL WHERE sku_code LIKE 'AUR-%'").update();
        CHAT.visionCalls.set(0);
        CHAT.visionCallsWithImage.set(0);
        enabled = jobs.runNow("AURORA", null, false, false);
        again = jobs.runNow("AURORA", null, false, false);
    }

    /** Leave mill-only attributes behind for the other test classes sharing this database. */
    @AfterAll
    void restoreMillAttributes() {
        CHAT.vision.clear();
        jobs.runNow("AURORA", null, false, true);
    }

    private Map<String, Object> row(String sku) {
        return jdbc.sql("SELECT base_color, base_color_label, accent_colors::text AS accents, pattern_type, weave_texture, "
                + "visual_summary, enrichment_version FROM fabrics WHERE sku_code = :s").param("s", sku).query().singleRow();
    }

    @Test
    void enablingTheVlmReanalysesEverySwatchWithItsImage() {
        assertThat(enabled.itemsUpdated()).isEqualTo(22);
        assertThat(CHAT.visionCalls.get()).isGreaterThanOrEqualTo(22 + 1); // + the retry of the failed one
        assertThat(CHAT.visionCallsWithImage.get()).isEqualTo(CHAT.visionCalls.get());
        assertThat(row("AUR-1001").get("enrichment_version")).isEqualTo("vlm:" + ScriptedChatModel.MODEL + ":p1");
    }

    @Test
    void vlmWinsOverMillMetadataForWhatItSees() {
        Map<String, Object> r = row("AUR-1013");
        assertThat(r.get("base_color")).isEqualTo("OLIVE");
        assertThat(r.get("base_color_label")).isEqualTo("army olive");
        assertThat(r.get("visual_summary")).isEqualTo("Olive green cotton twill with a fine diagonal rib.");
        assertThat(row("AUR-1016").get("weave_texture")).isEqualTo("OXFORD");
    }

    @Test
    void junkVlmValuesKeepTheMillData() {
        Map<String, Object> r = row("AUR-1002");
        assertThat(r.get("base_color")).isEqualTo("LIGHT_BLUE");
        assertThat(r.get("pattern_type")).isEqualTo("CHECK");
        assertThat((String) r.get("accents")).contains("RED", "WHITE");
    }

    @Test
    void aFailedAnalysisIsReportedKeptOnMillDataAndRetriedNextSync() {
        assertThat(enabled.status()).isEqualTo(IngestionJob.Status.COMPLETED);
        assertThat(enabled.errors()).singleElement().asString().contains("AUR-1006", "VLM analysis failed");
        assertThat(row("AUR-1006").get("base_color")).isEqualTo("LIGHT_BLUE");
        assertThat(row("AUR-1006").get("enrichment_version")).isNull();
        assertThat(again.itemsUpdated()).isEqualTo(1);
        assertThat(again.itemsSkipped()).isEqualTo(21);
    }

    @Test
    void vlmColourIsWhatSearchSees() {
        SearchService.Response r = search.search(new SearchService.Request("olive cotton twill trousers", 5, false, null));
        assertThat(r.results()).extracting(SearchResultItem::skuCode).contains("AUR-1013");
    }

    @Test
    void llmParserUnderstandsWhatTheRulesCannot() {
        String q = "powder-blue cloth with a crimson windowpane, all cotton, for a sports coat";
        CHAT.queries.put(q, """
                {"requiredFibers": [{"fiber": "COTTON", "minPercentage": 100}], "weightGsmMin": null, "weightGsmMax": null,
                 "garmentTypes": ["JACKET"], "baseColors": ["LIGHT_BLUE"], "accentColors": ["RED"],
                 "patternTypes": ["WINDOWPANE"], "isPatterned": true, "weaves": [],
                 "semanticTextQuery": "light blue cotton jacketing red windowpane",
                 "visualQuery": "light blue fabric with red windowpane",
                 "explicitConstraints": ["FIBERS", "BASE_COLOR", "ACCENT_COLOR", "PATTERN"]}""");

        SearchService.Response r = search.search(new SearchService.Request(q, 10, true, null));

        assertThat(r.meta().parser()).isEqualTo("LLM");
        assertThat(r.meta().llmTokens()).isEqualTo(150L);
        assertThat(r.results().getFirst().skuCode()).isEqualTo("AUR-1001");
        assertThat(r.results().getFirst().matchType()).isEqualTo(MatchType.EXACT);
    }

    @Test
    void offVocabularyLlmValuesAreDroppedNotFatal() {
        String q = "teal-ish hemp for a gilet";
        CHAT.queries.put(q, """
                {"requiredFibers": [{"fiber": "HEMP", "minPercentage": 100}], "garmentTypes": ["GILET"],
                 "baseColors": ["blurple"], "accentColors": [], "patternTypes": [], "weaves": [],
                 "semanticTextQuery": "hemp gilet", "explicitConstraints": ["FIBERS", "GARMENT", "BASE_COLOR"]}""");

        SearchService.Response r = search.search(new SearchService.Request(q, 5, true, null));

        assertThat(r.meta().parser()).isEqualTo("LLM");
        assertThat(r.criteria().requiredFibers()).isEmpty();
        assertThat(r.criteria().garmentTypes()).isEmpty();
        assertThat(r.criteria().baseColors()).containsExactly(ColorFamily.TEAL); // from the text, not "blurple"
        assertThat(r.criteria().explicitConstraints()).containsExactly(com.fabricassistant.query.Constraint.BASE_COLOR);
    }

    @Test
    void aBareSkuNeverReachesTheModel() {
        SearchService.Response r = search.search(new SearchService.Request("AUR-1013", 5, true, null)); // unscripted
        assertThat(r.meta().parser()).isEqualTo("RULES");
        assertThat(r.meta().parserFallbackReason()).isNull();
        assertThat(r.results().getFirst().skuCode()).isEqualTo("AUR-1013");
        assertThat(r.results().getFirst().matchType()).isEqualTo(MatchType.EXACT);
    }

    @Test
    void malformedOrFailingLlmFallsBackToRules() {
        String broken = "light blue linen for a jacket";
        CHAT.queries.put(broken, "Sure! Here are your criteria: light blue, linen.");

        SearchService.Response r = search.search(new SearchService.Request(broken, 5, true, null));
        assertThat(r.meta().parser()).isEqualTo("RULES");
        assertThat(r.meta().parserFallbackReason()).isNotBlank();
        assertThat(r.results()).isNotEmpty();

        SearchService.Response down = search.search(new SearchService.Request("navy cotton for trousers", 5, true, null));
        assertThat(down.meta().parser()).isEqualTo("RULES");
        assertThat(down.meta().parserFallbackReason()).contains("provider error");
        assertThat(down.results()).extracting(SearchResultItem::skuCode).contains("AUR-1010");
    }
}
