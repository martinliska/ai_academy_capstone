package com.fabricassistant.ingest;

import com.fabricassistant.domain.ColorFamily;
import com.fabricassistant.domain.Composition;
import com.fabricassistant.domain.GarmentType;
import com.fabricassistant.domain.PatternType;
import com.fabricassistant.domain.WeaveTexture;

import java.util.List;
import java.util.Set;

/** A fully normalised fabric ready to be written to {@code fabrics} + {@code fabric_compositions}. */
public record FabricRecord(
        String skuCode,
        String sourceUrl,
        String rawImagePath,
        String croppedImagePath,
        String contentHash,
        Composition composition,
        String compositionText,
        Integer weightGsm,
        Integer weightGlm,
        Integer widthCm,
        Set<GarmentType> garmentTypes,
        ColorFamily baseColor,
        String baseColorLabel,
        List<ColorFamily> accentColors,
        PatternType patternType,
        Boolean isPatterned,
        WeaveTexture weaveTexture,
        String rawDescription,
        String visualSummary,
        float[] textEmbedding,
        float[] imageEmbedding,
        String embeddingVersion,
        String imageEmbeddingVersion) {
}
