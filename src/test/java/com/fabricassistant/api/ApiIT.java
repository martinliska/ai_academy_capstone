package com.fabricassistant.api;

import com.fabricassistant.IntegrationTestBase;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.resttestclient.TestRestTemplate;
import org.springframework.boot.resttestclient.autoconfigure.AutoConfigureTestRestTemplate;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import tools.jackson.databind.JsonNode;

import java.time.Duration;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;

@AutoConfigureTestRestTemplate
class ApiIT extends IntegrationTestBase {

    @Autowired
    TestRestTemplate http;

    @Test
    void searchEndpointMatchesContract() {
        ResponseEntity<JsonNode> res = http.postForEntity("/api/v1/fabrics/search", Map.of(
                "query", "light blue with red pattern 100% cotton for a jacket",
                "limit", 5, "includeNearMatches", true, "millFilter", List.of("AURORA")), JsonNode.class);
        assertThat(res.getStatusCode()).isEqualTo(HttpStatus.OK);
        JsonNode body = res.getBody();
        assertThat(body.at("/parsedCriteria/requiredFibers/COTTON").asInt()).isEqualTo(100);
        assertThat(body.at("/parsedCriteria/baseColors/0").asString()).isEqualTo("LIGHT_BLUE");
        assertThat(body.at("/parsedCriteria/accentColors/0").asString()).isEqualTo("RED");
        assertThat(body.at("/parsedCriteria/inferredGsmRange/min").asInt()).isEqualTo(220);
        assertThat(body.at("/results").size()).isEqualTo(5);
        JsonNode first = body.at("/results/0");
        assertThat(first.get("matchType").asString()).isEqualTo("EXACT");
        for (String field : new String[]{"fabricId", "mill", "catalogue", "skuCode", "composition", "weightGsm", "baseColor",
                "accentColors", "patternType", "imageUrl", "sourceUrl", "score", "matchReasons", "matchExplanation"}) {
            assertThat(first.has(field)).as(field).isTrue();
        }
        assertThat(body.get("summary").asString()).startsWith("Found 3 exact matches");

        ResponseEntity<byte[]> img = http.getForEntity(first.get("imageUrl").asString(), byte[].class);
        assertThat(img.getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(img.getBody()).isNotEmpty();
    }

    @Test
    void photoSearchWithoutImageServiceIs503() {
        org.springframework.util.LinkedMultiValueMap<String, Object> form = new org.springframework.util.LinkedMultiValueMap<>();
        form.add("image", new org.springframework.core.io.ByteArrayResource(new byte[]{1, 2, 3}) {
            @Override
            public String getFilename() {
                return "x.png";
            }
        });
        org.springframework.http.HttpHeaders headers = new org.springframework.http.HttpHeaders();
        headers.setContentType(org.springframework.http.MediaType.MULTIPART_FORM_DATA);
        ResponseEntity<String> res = http.postForEntity("/api/v1/fabrics/search/by-image",
                new org.springframework.http.HttpEntity<>(form, headers), String.class);
        assertThat(res.getStatusCode()).isEqualTo(HttpStatus.SERVICE_UNAVAILABLE);
    }

    @Test
    void validationRejectsEmptyQuery() {
        ResponseEntity<String> res = http.postForEntity("/api/v1/fabrics/search", Map.of("query", " "), String.class);
        assertThat(res.getStatusCode()).isEqualTo(HttpStatus.BAD_REQUEST);
    }

    @Test
    void ingestionJobRunsAsynchronously() throws InterruptedException {
        ResponseEntity<JsonNode> created = http.postForEntity("/api/v1/admin/ingestion/jobs",
                Map.of("millCode", "AURORA", "dryRun", true), JsonNode.class);
        assertThat(created.getStatusCode()).isEqualTo(HttpStatus.ACCEPTED);
        long id = created.getBody().get("id").asLong();
        String status = null;
        long deadline = System.nanoTime() + Duration.ofSeconds(30).toNanos();
        while (System.nanoTime() < deadline) {
            status = http.getForObject("/api/v1/admin/ingestion/jobs/" + id, JsonNode.class).get("status").asString();
            if (status.equals("COMPLETED") || status.equals("FAILED")) break;
            Thread.sleep(200);
        }
        assertThat(status).isEqualTo("COMPLETED");

        ResponseEntity<String> unknown = http.postForEntity("/api/v1/admin/ingestion/jobs", Map.of("millCode", "NOPE"), String.class);
        assertThat(unknown.getStatusCode()).isEqualTo(HttpStatus.BAD_REQUEST);
    }
}
