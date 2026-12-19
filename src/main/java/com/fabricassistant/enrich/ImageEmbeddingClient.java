package com.fabricassistant.enrich;

import com.fabricassistant.ai.AiCallGuard;
import com.fabricassistant.config.FabricProperties;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.context.event.ApplicationReadyEvent;
import org.springframework.context.event.EventListener;
import org.springframework.http.MediaType;
import org.springframework.stereotype.Component;
import org.springframework.web.client.RestClient;

import java.util.Base64;
import java.util.List;
import java.util.Map;
import java.util.Optional;

/**
 * Client for the multimodal (CLIP/SigLIP) embedding service in {@code embedding-service/}
 * (FR-2.3 / FR-4.1.4). Disabled when {@code fabric.embedding.image-service-url} is empty.
 *
 * <pre>
 * GET  {url}/health       -> {"status": "ok", "model": "...", "dimensions": 768}
 * POST {url}/embed/image  {"image_base64": "..."} -> {"embedding": [..], "model": "..."}
 * POST {url}/embed/text   {"text": "..."}         -> {"embedding": [..], "model": "..."}
 * </pre>
 * Image and text vectors share one space, so a text query or a photo can be matched against swatches.
 * The model the service reports becomes {@code image_embedding_version}; switching models therefore
 * re-embeds every swatch on the next sync, and a dimension mismatch with the schema fails loudly.
 */
@Component
public class ImageEmbeddingClient {

    private static final Logger log = LoggerFactory.getLogger(ImageEmbeddingClient.class);

    private final RestClient client;
    private final AiCallGuard guard;
    private final int dimensions;
    private volatile ServiceInfo info;

    public ImageEmbeddingClient(FabricProperties props, AiCallGuard guard, RestClient.Builder builder) {
        String url = props.embedding().imageServiceUrl();
        this.client = url == null || url.isBlank() ? null : builder.baseUrl(url).build();
        this.guard = guard;
        this.dimensions = props.embedding().imageDimensions();
    }

    record ServiceInfo(String status, String model, Integer dimensions) {
    }

    record EmbeddingPayload(List<Float> embedding, String model) {
    }

    public boolean isEnabled() {
        return client != null;
    }

    /** Model identity stored with each image vector, e.g. "hf-hub:Marqo/marqo-fashionSigLIP"; empty when unreachable. */
    public Optional<String> version() {
        if (client == null) return Optional.empty();
        try {
            return Optional.of(info().model());
        } catch (RuntimeException e) {
            log.warn("Image embedding service unavailable: {}", e.getMessage());
            return Optional.empty();
        }
    }

    /** Re-reads the model from {@code /health}; ingestion calls this once per run to notice a model swap. */
    public Optional<String> refreshVersion() {
        info = null;
        return version();
    }

    @EventListener(ApplicationReadyEvent.class)
    public void checkOnStartup() {
        if (client == null) return;
        version().ifPresent(v -> log.info("Image embeddings enabled: model {} ({} dims)", v, dimensions));
    }

    public Optional<float[]> embedImage(byte[] png) {
        if (client == null) return Optional.empty();
        return Optional.of(post("/embed/image", Map.of("image_base64", Base64.getEncoder().encodeToString(png))));
    }

    public Optional<float[]> embedText(String text) {
        if (client == null || text == null || text.isBlank()) return Optional.empty();
        return Optional.of(post("/embed/text", Map.of("text", text)));
    }

    private ServiceInfo info() {
        ServiceInfo current = info;
        if (current != null) return current;
        ServiceInfo fetched = guard.call("image-embedding-health",
                () -> client.get().uri("/health").retrieve().body(ServiceInfo.class));
        if (fetched == null || fetched.model() == null || fetched.dimensions() == null) {
            throw new IllegalStateException("Image embedding service returned an invalid /health response");
        }
        if (fetched.dimensions() != dimensions) {
            throw new IllegalStateException("Image embedding model " + fetched.model() + " produces " + fetched.dimensions()
                    + "-dimensional vectors but the schema expects " + dimensions + " (fabric.embedding.image-dimensions)");
        }
        info = fetched;
        return fetched;
    }

    private float[] post(String path, Map<String, String> body) {
        ServiceInfo expected = info();
        EmbeddingPayload payload = guard.call("image-embedding", () -> client.post().uri(path)
                .contentType(MediaType.APPLICATION_JSON).body(body).retrieve().body(EmbeddingPayload.class));
        if (payload == null || payload.embedding() == null || payload.embedding().size() != dimensions) {
            throw new IllegalStateException("Image embedding service returned an unexpected vector (expected "
                    + dimensions + " dims)");
        }
        if (payload.model() != null && !payload.model().equals(expected.model())) {
            info = null; // the service was redeployed with another model: re-check before trusting any vector
            throw new IllegalStateException("Image embedding model changed from " + expected.model() + " to " + payload.model());
        }
        float[] v = new float[payload.embedding().size()];
        for (int i = 0; i < v.length; i++) v[i] = payload.embedding().get(i);
        return v;
    }
}
