package com.fabricassistant.ingest;

import org.springframework.core.io.DefaultResourceLoader;
import org.springframework.core.io.Resource;
import org.springframework.core.io.ResourceLoader;

import java.io.IOException;
import java.io.InputStream;
import java.io.UncheckedIOException;

final class ResourceLoading {

    private static final ResourceLoader LOADER = new DefaultResourceLoader();

    private ResourceLoading() {
    }

    static Resource resolve(String location) {
        if (location.startsWith("classpath:") || location.startsWith("file:") || location.contains("://")) {
            return LOADER.getResource(location);
        }
        return LOADER.getResource("file:" + location);
    }

    /** Resolves {@code ref} relative to the catalogue file; returns null when absent. */
    static SwatchImage image(Resource base, String ref) {
        byte[] bytes = readOptional(base, ref);
        return bytes == null ? null : SwatchImage.ofBytes(bytes, extension(ref));
    }

    static byte[] readOptional(Resource base, String ref) {
        if (ref == null || ref.isBlank()) return null;
        try {
            Resource r = ref.contains(":") ? resolve(ref) : base.createRelative(ref);
            if (!r.exists()) return null;
            try (InputStream in = r.getInputStream()) {
                return in.readAllBytes();
            }
        } catch (IOException e) {
            throw new UncheckedIOException("Cannot read image " + ref, e);
        }
    }

    static String extension(String ref) {
        if (ref == null) return null;
        int dot = ref.lastIndexOf('.');
        return dot < 0 ? null : ref.substring(dot + 1).toLowerCase();
    }
}
