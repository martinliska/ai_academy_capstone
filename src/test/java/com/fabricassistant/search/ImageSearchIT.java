package com.fabricassistant.search;

import com.fabricassistant.IntegrationTestBase;
import com.fabricassistant.domain.ColorFamily;
import com.fabricassistant.domain.PatternType;
import com.fabricassistant.enrich.FakeImageEmbeddingService;
import com.fabricassistant.ingest.IngestionJob;
import com.fabricassistant.ingest.PlaceholderSwatchRenderer;
import com.fabricassistant.ingest.SwatchImageProcessor;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.MethodOrderer;
import org.junit.jupiter.api.Order;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestInstance;
import org.junit.jupiter.api.TestMethodOrder;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.resttestclient.TestRestTemplate;
import org.springframework.boot.resttestclient.autoconfigure.AutoConfigureTestRestTemplate;
import org.springframework.core.io.ByteArrayResource;
import org.springframework.http.HttpEntity;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.util.LinkedMultiValueMap;
import org.springframework.util.MultiValueMap;
import tools.jackson.databind.JsonNode;

import java.awt.Color;
import java.awt.Graphics2D;
import java.awt.image.BufferedImage;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.util.ArrayList;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Image vectors end to end (Phase 2) against {@link FakeImageEmbeddingService}: re-embedding when the
 * image model appears or changes, text queries using the image signal, search by photo, and
 * "more like this fabric".
 */
@AutoConfigureTestRestTemplate
@TestMethodOrder(MethodOrderer.OrderAnnotation.class)
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
class ImageSearchIT extends IntegrationTestBase {

    static final FakeImageEmbeddingService CLIP;

    static {
        try {
            CLIP = new FakeImageEmbeddingService();
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    @DynamicPropertySource
    static void imageService(DynamicPropertyRegistry r) {
        r.add("fabric.embedding.image-service-url", CLIP::url);
        r.add("fabric.embedding.image-dimensions", () -> FakeImageEmbeddingService.DIMENSIONS);
    }

    @Autowired
    SearchService search;

    @Autowired
    TestRestTemplate http;

    IngestionJob firstAurora;

    @Override
    protected boolean loadSampleCatalogues() {
        return false;
    }

    @BeforeAll
    void ingestWithImageModel() {
        // Rows may already exist from other test classes without image vectors: the new image model must
        // make them all count as changed.
        firstAurora = jobs.runNow("AURORA", null, false, false);
        jobs.runNow("HARROW_FINCH", null, false, false);
    }

    @AfterAll
    void stop() {
        CLIP.close();
    }

    private long idOf(String sku) {
        return jdbc.sql("SELECT id FROM fabrics WHERE sku_code = :s").param("s", sku).query(Long.class).single();
    }

    private long withImageModel(String model) {
        return jdbc.sql("SELECT count(*) FROM fabrics WHERE image_embedding IS NOT NULL AND image_embedding_version = :m "
                + "AND sku_code ~ '^(AUR|HF)-'").param("m", model).query(Long.class).single();
    }

    @Test
    @Order(1)
    void everySwatchGetsAnImageVectorTaggedWithTheModel() {
        assertThat(firstAurora.itemsInserted() + firstAurora.itemsUpdated()).isEqualTo(22);
        assertThat(withImageModel("fake-color-clip-v1")).isEqualTo(38);
        IngestionJob again = jobs.runNow("AURORA", null, false, false);
        assertThat(again.itemsSkipped()).isEqualTo(22);
    }

    @Test
    @Order(2)
    void textQueryUsesTheImageSignal() {
        SearchService.Response r = search.search(new SearchService.Request(
                "light blue with red pattern 100% cotton for a jacket", 10, true, List.of()));
        assertThat(r.meta().imageVectorUsed()).isTrue();
        assertThat(r.results().stream().filter(i -> i.matchType() == com.fabricassistant.domain.MatchType.EXACT)
                .map(SearchResultItem::skuCode)).containsExactlyInAnyOrder("AUR-1001", "AUR-1002", "AUR-1012");
        assertThat(r.results().getFirst().scoreBreakdown().imageVectorRank()).isNotNull();
    }

    @Test
    @Order(3)
    void photoSearchFindsTheSwatchThatLooksTheSame() {
        JsonNode body = upload(photo(ColorFamily.LIGHT_BLUE, ColorFamily.RED, PatternType.WINDOWPANE), null);

        assertThat(body.at("/results/0/skuCode").asString()).isEqualTo("AUR-1001");
        assertThat(body.at("/results/0/scoreBreakdown/imageVectorRank").asInt()).isEqualTo(1);
        assertThat(body.at("/meta/imageVectorUsed").asBoolean()).isTrue();
        assertThat(body.get("summary").asString()).startsWith("Showing 20 fabrics most similar to the uploaded photo");
    }

    @Test
    @Order(4)
    void photoPlusTextKeepsOnlyMatchingFabrics() {
        JsonNode body = upload(photo(ColorFamily.LIGHT_BLUE, ColorFamily.RED, PatternType.WINDOWPANE), "100% wool");

        List<String> compositions = new ArrayList<>();
        body.get("results").forEach(n -> {
            if (n.get("matchType").asString().equals("EXACT")) compositions.add(n.get("composition").asString());
        });
        assertThat(compositions).isNotEmpty().allMatch(c -> c.equals("100% Wool"));
        assertThat(body.at("/results/0/baseColor").asString()).isEqualTo("LIGHT_BLUE");
        assertThat(body.get("summary").asString()).startsWith("Similar to the uploaded photo: Found");
    }

    @Test
    @Order(5)
    void similarToAFabricExcludesItselfAndPrefersTheSameLook() {
        long id = idOf("AUR-1004"); // light blue solid poplin
        JsonNode body = http.getForObject("/api/v1/fabrics/" + id + "/similar?limit=5", JsonNode.class);

        List<String> skus = new ArrayList<>();
        body.get("results").forEach(n -> skus.add(n.get("skuCode").asString()));
        assertThat(skus).hasSize(5).doesNotContain("AUR-1004");
        assertThat(body.at("/results/0/baseColor").asString()).isEqualTo("LIGHT_BLUE");
        assertThat(body.at("/results/0/patternType").asString()).isEqualTo("SOLID");
    }

    @Test
    @Order(6)
    void unknownFabricIs404() {
        assertThat(http.getForEntity("/api/v1/fabrics/999999/similar", String.class).getStatusCode())
                .isEqualTo(HttpStatus.NOT_FOUND);
    }

    @Test
    @Order(7)
    void switchingTheImageModelReEmbedsEverySwatch() {
        CLIP.model = "fake-color-clip-v2";
        IngestionJob job = jobs.runNow("AURORA", null, false, false);

        assertThat(job.itemsUpdated()).isEqualTo(22);
        assertThat(job.errors()).isEmpty();
        assertThat(jdbc.sql("SELECT count(*) FROM fabrics WHERE sku_code LIKE 'AUR-%' AND image_embedding_version = 'fake-color-clip-v2'")
                .query(Long.class).single()).isEqualTo(22);
    }

    private JsonNode upload(byte[] png, String query) {
        MultiValueMap<String, Object> form = new LinkedMultiValueMap<>();
        form.add("image", new ByteArrayResource(png) {
            @Override
            public String getFilename() {
                return "customer-cloth.png";
            }
        });
        if (query != null) form.add("query", query);
        HttpHeaders headers = new HttpHeaders();
        headers.setContentType(MediaType.MULTIPART_FORM_DATA);
        ResponseEntity<JsonNode> res = http.postForEntity("/api/v1/fabrics/search/by-image",
                new HttpEntity<>(form, headers), JsonNode.class);
        assertThat(res.getStatusCode()).isEqualTo(HttpStatus.OK);
        return res.getBody();
    }

    /** A "photo" of cloth: the swatch on a white background with a border, like a picture taken on a table. */
    private static byte[] photo(ColorFamily base, ColorFamily accent, PatternType pattern) {
        BufferedImage cloth = PlaceholderSwatchRenderer.render(base, List.of(accent), pattern);
        BufferedImage photo = new BufferedImage(cloth.getWidth() + 120, cloth.getHeight() + 120, BufferedImage.TYPE_INT_RGB);
        Graphics2D g = photo.createGraphics();
        g.setColor(Color.WHITE);
        g.fillRect(0, 0, photo.getWidth(), photo.getHeight());
        g.drawImage(cloth, 60, 60, null);
        g.dispose();
        return SwatchImageProcessor.encode(photo, "png");
    }
}
