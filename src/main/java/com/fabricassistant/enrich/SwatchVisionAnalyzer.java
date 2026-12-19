package com.fabricassistant.enrich;

import com.fabricassistant.ai.AiCallGuard;
import com.fabricassistant.config.FabricProperties;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.ai.chat.client.ChatClient;
import org.springframework.ai.chat.model.ChatModel;
import org.springframework.ai.chat.client.ResponseEntity;
import org.springframework.ai.chat.model.ChatResponse;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.core.io.ByteArrayResource;
import org.springframework.stereotype.Component;
import org.springframework.util.MimeTypeUtils;

import java.util.Optional;

/**
 * Sends the cropped swatch (plus mill metadata as context) to a vision-language model and gets
 * back structured visual attributes (FR-2.2). Disabled unless {@code fabric.enrichment.vlm-enabled}
 * is true and a chat model is configured.
 */
@Component
public class SwatchVisionAnalyzer {

    private static final Logger log = LoggerFactory.getLogger(SwatchVisionAnalyzer.class);

    private static final String SYSTEM = """
            You are a textile analyst for a bespoke tailoring business. Describe the fabric swatch in the image
            objectively. Report only what is visible: the ground colour, any secondary/pattern colours, the
            pattern type and, if discernible, the weave. Mill metadata is context and may be wrong about colour;
            trust the image for visual attributes. Ignore labels, borders, rulers and paper around the cloth.
            """;

    /** Bump when SYSTEM or the attribute schema changes in a way that should re-analyse every swatch. */
    static final String PROMPT_REVISION = "p1";

    private final ChatClient chatClient;
    private final AiCallGuard guard;
    private final boolean enabled;
    private final String version;

    public SwatchVisionAnalyzer(ObjectProvider<ChatModel> chatModel, AiCallGuard guard, FabricProperties props) {
        ChatModel m = chatModel.getIfAvailable();
        ChatClient.Builder b = m == null ? null : ChatClient.builder(m);
        this.chatClient = b == null ? null : b.defaultSystem(SYSTEM).build();
        this.guard = guard;
        this.enabled = props.enrichment().vlmEnabled() && chatClient != null;
        String model = m == null || m.getDefaultOptions() == null ? null : m.getDefaultOptions().getModel();
        this.version = "vlm:" + (model == null || model.isBlank() ? "default" : model) + ":" + PROMPT_REVISION;
    }

    public boolean isEnabled() {
        return enabled;
    }

    /** Stored as {@code enrichment_version}; empty when the VLM is off (then existing attributes are kept). */
    public Optional<String> version() {
        return enabled ? Optional.of(version) : Optional.empty();
    }

    public Optional<SwatchVisualAttributes> analyze(byte[] croppedPng, String millContext) {
        if (!enabled) return Optional.empty();
        ResponseEntity<ChatResponse, SwatchVisualAttributes> result = guard.call("vlm-swatch", () ->
                chatClient.prompt()
                        .user(u -> u.text("Mill metadata: {meta}\nAnalyse this swatch.")
                                .param("meta", millContext)
                                .media(MimeTypeUtils.IMAGE_PNG, new ByteArrayResource(croppedPng)))
                        .call()
                        .responseEntity(SwatchVisualAttributes.class));
        if (result.response() != null && result.response().getMetadata().getUsage() != null) {
            log.debug("VLM swatch analysis used {} tokens", result.response().getMetadata().getUsage().getTotalTokens());
        }
        return Optional.ofNullable(result.entity());
    }
}
