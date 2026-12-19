package com.fabricassistant.ingest;

import java.util.List;
import java.util.Map;

/**
 * One swatch exactly as the JSON export delivered it, before normalisation.
 * Only {@code skuCode} is mandatory; everything else is best-effort. Mill strings are passed
 * through untouched ("98% cotone 2% EA", "420 gr/ml"); the shared normalisers interpret them.
 *
 * <p>{@code extra} is part of the content hash, so only put stable values there (no timestamps of
 * the request, session ids or view counters), or every sync will reprocess every swatch.
 */
public record RawSwatch(
        String skuCode,
        String sourceUrl,
        SwatchImage image,
        String compositionRaw,
        String weightRaw,
        String widthRaw,
        String colorRaw,
        List<String> accentColorsRaw,
        String patternRaw,
        String weaveRaw,
        String garmentHints,
        String description,
        Map<String, String> extra) {

    public RawSwatch {
        accentColorsRaw = accentColorsRaw == null ? List.of() : List.copyOf(accentColorsRaw);
        extra = extra == null ? Map.of() : Map.copyOf(extra);
    }
}
