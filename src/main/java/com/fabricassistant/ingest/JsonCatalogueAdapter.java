package com.fabricassistant.ingest;

import com.fabricassistant.config.FabricProperties;
import org.springframework.core.io.Resource;
import org.springframework.stereotype.Component;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

import java.io.IOException;
import java.io.InputStream;
import java.io.UncheckedIOException;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.stream.Stream;
import java.util.stream.StreamSupport;

/**
 * Step 1 of ingestion: reads a mill's JSON export, either an array of swatch objects or
 * {"items": [...]}. Field names in camelCase or snake_case: sku, sourceUrl, image, composition,
 * weight, width, color, accentColors, pattern, weave, garment, description, extra. Strings are
 * passed through untouched ("98% cotone 2% EA", "420 gr/ml"); the normalisers interpret them.
 * Only {@code sku} is required.
 */
@Component
public class JsonCatalogueAdapter {

    private final ObjectMapper mapper;

    public JsonCatalogueAdapter(ObjectMapper mapper) {
        this.mapper = mapper;
    }

    /** Reads the whole file; throws if it cannot be read, so a broken export never deactivates a catalogue. */
    public Stream<RawSwatch> fetch(FabricProperties.Source source) {
        Resource resource = ResourceLoading.resolve(source.location());
        try (InputStream in = resource.getInputStream()) {
            JsonNode root = mapper.readTree(in);
            JsonNode items = root.isArray() ? root : root.path("items");
            return StreamSupport.stream(items.spliterator(), false).map(n -> toSwatch(n, resource));
        } catch (JacksonException e) {
            throw new IllegalArgumentException("Invalid JSON in " + source.location() + ": " + e.getOriginalMessage(), e);
        } catch (IOException e) {
            throw new UncheckedIOException("Cannot read JSON " + source.location(), e);
        }
    }

    private RawSwatch toSwatch(JsonNode n, Resource base) {
        String image = text(n, "image", "imageUrl", "image_url");
        List<String> accents = new ArrayList<>();
        JsonNode acc = first(n, "accentColors", "accent_colors");
        if (acc != null && acc.isArray()) acc.forEach(a -> accents.add(a.asString()));
        else if (acc != null && acc.isString()) accents.addAll(List.of(acc.asString().split("[|;,]")));
        Map<String, String> extra = new HashMap<>();
        JsonNode ex = n.path("extra");
        ex.properties().forEach(e -> extra.put(e.getKey(), e.getValue().asString()));
        return new RawSwatch(
                text(n, "sku", "skuCode", "sku_code"), text(n, "sourceUrl", "source_url"),
                ResourceLoading.image(base, image),
                text(n, "composition"), text(n, "weight"), text(n, "width"),
                text(n, "color", "colour"), accents.stream().map(String::trim).filter(s -> !s.isEmpty()).toList(),
                text(n, "pattern"), text(n, "weave"), text(n, "garment", "garments"), text(n, "description"),
                extra);
    }

    private static JsonNode first(JsonNode n, String... names) {
        for (String name : names) {
            JsonNode v = n.get(name);
            if (v != null && !v.isNull()) return v;
        }
        return null;
    }

    private static String text(JsonNode n, String... names) {
        JsonNode v = first(n, names);
        return v == null || v.asString().isBlank() ? null : v.asString();
    }
}
