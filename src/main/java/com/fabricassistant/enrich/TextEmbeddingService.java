package com.fabricassistant.enrich;

import com.fabricassistant.ai.AiCallGuard;
import com.fabricassistant.config.FabricProperties;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.ai.embedding.EmbeddingModel;
import org.springframework.ai.embedding.EmbeddingResponse;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.stereotype.Component;

import java.util.List;
import java.util.Objects;
import java.util.Optional;

/** Text embeddings via the configured Spring AI {@link EmbeddingModel} (FR-2.3). */
@Component
public class TextEmbeddingService {

    private static final Logger log = LoggerFactory.getLogger(TextEmbeddingService.class);

    private final EmbeddingModel model;
    private final AiCallGuard guard;
    private final int dimensions;
    private final String version;
    private final String documentPrefix;
    private final String queryPrefix;

    public TextEmbeddingService(ObjectProvider<EmbeddingModel> model, AiCallGuard guard, FabricProperties props) {
        this.model = model.getIfAvailable();
        this.guard = guard;
        this.dimensions = props.embedding().textDimensions();
        this.documentPrefix = Objects.requireNonNullElse(props.embedding().documentPrefix(), "");
        this.queryPrefix = Objects.requireNonNullElse(props.embedding().queryPrefix(), "");
        // Prefixes change every vector, so they are part of the version: changing them re-embeds on the next sync.
        String prefixes = documentPrefix + "|" + queryPrefix;
        this.version = props.embedding().version()
                + (prefixes.equals("|") ? "" : "+p" + Integer.toHexString(prefixes.hashCode()));
        if (this.model == null) log.info("No text embedding model configured: vector search disabled, lexical + attribute search only");
    }

    public boolean isEnabled() {
        return model != null;
    }

    /** Model/version tag stored next to every vector so stale vectors can be found and re-embedded. */
    public String version() {
        return model == null ? "none" : version;
    }

    /** Embeds catalogue text (a fabric's canonical description). */
    public Optional<float[]> embedDocument(String text) {
        return embed(documentPrefix, text);
    }

    /**
     * Embeds a search query. Asymmetric models such as nomic-embed-text expect different task prefixes on
     * queries and documents ({@code fabric.embedding.query-prefix} / {@code document-prefix}).
     */
    public Optional<float[]> embedQuery(String text) {
        return embed(queryPrefix, text);
    }

    private Optional<float[]> embed(String prefix, String text) {
        if (model == null || text == null || text.isBlank()) return Optional.empty();
        EmbeddingResponse response = guard.call("text-embedding", () -> model.embedForResponse(List.of(prefix + text)));
        float[] vector = response.getResult().getOutput();
        if (vector.length != dimensions) {
            throw new IllegalStateException("Embedding model returned " + vector.length + " dimensions but schema expects "
                    + dimensions + " (fabric.embedding.text-dimensions)");
        }
        if (response.getMetadata() != null && response.getMetadata().getUsage() != null) {
            log.debug("Embedding used {} tokens", response.getMetadata().getUsage().getTotalTokens());
        }
        return Optional.of(vector);
    }
}
