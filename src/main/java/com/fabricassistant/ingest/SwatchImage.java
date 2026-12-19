package com.fabricassistant.ingest;

import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;
import java.util.function.Supplier;

/**
 * A swatch image referenced by a JSON record. {@link #fingerprint()} (the SHA-256 of the bytes) goes
 * into the content hash, so a changed image re-processes the swatch.
 */
public final class SwatchImage {

    private final String fingerprint;
    private final String extension;
    private final Supplier<byte[]> loader;
    private byte[] bytes;

    private SwatchImage(String fingerprint, String extension, Supplier<byte[]> loader) {
        if (fingerprint == null || fingerprint.isBlank()) throw new IllegalArgumentException("image fingerprint required");
        this.fingerprint = fingerprint;
        this.extension = extension == null || extension.isBlank() ? "png" : extension.toLowerCase();
        this.loader = loader;
    }

    /** Fingerprinted by its SHA-256. */
    public static SwatchImage ofBytes(byte[] bytes, String extension) {
        SwatchImage image = new SwatchImage("sha256:" + sha256(bytes), extension, () -> bytes);
        image.bytes = bytes;
        return image;
    }


    public String fingerprint() {
        return fingerprint;
    }

    public String extension() {
        return extension;
    }

    public synchronized byte[] load() {
        if (bytes == null) bytes = loader.get();
        return bytes;
    }

    static String sha256(byte[] data) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(data));
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }
}
