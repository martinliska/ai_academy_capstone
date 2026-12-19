package com.fabricassistant.config;

import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;

import java.time.Duration;
import java.util.List;

@ConfigurationProperties(prefix = "fabric")
public record FabricProperties(
        Embedding embedding,
        Storage storage,
        Ai ai,
        Enrichment enrichment,
        Search search,
        @DefaultValue Agent agent,
        Ingestion ingestion) {

    public record Embedding(
            @DefaultValue("1536") int textDimensions,
            @DefaultValue("768") int imageDimensions,
            @DefaultValue("none-v1") String version,
            String imageServiceUrl,
            String documentPrefix,
            String queryPrefix) {
    }

    public record Storage(
            @DefaultValue("./data/swatches") String root,
            @DefaultValue("/assets/swatches") String publicPrefix) {
    }

    public record Ai(
            @DefaultValue("20s") Duration timeout,
            @DefaultValue("3") int maxAttempts,
            @DefaultValue("500ms") Duration initialBackoff,
            @DefaultValue CircuitBreaker circuitBreaker) {
        public record CircuitBreaker(
                @DefaultValue("50") float failureRateThreshold,
                @DefaultValue("20") int slidingWindowSize,
                @DefaultValue("30s") Duration openStateDuration) {
        }
    }

    public record Enrichment(@DefaultValue("false") boolean vlmEnabled) {
    }

    public record Search(
            @DefaultValue("5") int minResultsBeforeRelaxation,
            @DefaultValue("200") int candidatePool,
            @DefaultValue("60") int rrfK,
            @DefaultValue("false") boolean llmSummary) {
    }

    /** The search agent's reflection loop (see {@code SearchAgent}). */
    public record Agent(
            @DefaultValue("true") boolean enabled,
            @DefaultValue("5") int maxSteps) {
    }

    public record Ingestion(
            @DefaultValue("true") boolean renderPlaceholderImages,
            @DefaultValue("false") boolean bootstrapOnStartup,
            @DefaultValue("0.5") double deactivationGuardRatio,
            @DefaultValue List<Source> sources) {
    }

    /**
     * A configured catalogue source: one JSON export per mill catalogue.
     *
     * @param location file path or classpath resource of the JSON file (an array of swatches, or {"items": [...]})
     */
    public record Source(
            String millCode,
            String millName,
            String millCountry,
            String catalogueCode,
            String catalogueName,
            String season,
            String location,
            String sourceUrl) {

        public String key() {
            return millCode + "/" + catalogueCode;
        }
    }
}
