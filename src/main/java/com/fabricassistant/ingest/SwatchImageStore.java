package com.fabricassistant.ingest;

import com.fabricassistant.config.FabricProperties;
import org.springframework.stereotype.Component;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Locale;

/**
 * Local-filesystem image storage. Paths in the database are relative to {@code fabric.storage.root}
 * so the root can be moved or swapped for an S3-compatible implementation.
 */
@Component
public class SwatchImageStore {

    private final Path root;
    private final String publicPrefix;

    public SwatchImageStore(FabricProperties props) {
        this.root = Path.of(props.storage().root()).toAbsolutePath().normalize();
        this.publicPrefix = props.storage().publicPrefix();
    }

    public String store(String kind, String mill, String catalogue, String sku, String extension, byte[] bytes) {
        String relative = kind + "/" + slug(mill) + "/" + slug(catalogue) + "/" + slug(sku) + "." + extension;
        Path target = root.resolve(relative).normalize();
        if (!target.startsWith(root)) throw new IllegalArgumentException("Illegal image path " + relative);
        try {
            Files.createDirectories(target.getParent());
            Files.write(target, bytes);
        } catch (IOException e) {
            throw new UncheckedIOException("Cannot write " + target, e);
        }
        return relative;
    }

    public Path resolve(String relative) {
        return root.resolve(relative).normalize();
    }

    public Path root() {
        return root;
    }

    public String publicUrl(String relative) {
        return relative == null ? null : publicPrefix + "/" + relative;
    }

    static String slug(String s) {
        return s.toLowerCase(Locale.ROOT).replaceAll("[^a-z0-9]+", "-").replaceAll("(^-|-$)", "");
    }
}
