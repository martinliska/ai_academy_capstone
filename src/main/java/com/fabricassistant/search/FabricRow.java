package com.fabricassistant.search;

import com.fabricassistant.domain.FiberShare;

import java.util.List;

/** A fabric as read back for results and verification. */
public record FabricRow(
        long id,
        String millCode,
        String millName,
        String catalogueName,
        String skuCode,
        String sourceUrl,
        String croppedImagePath,
        String compositionText,
        List<FiberShare> composition,
        Integer weightGsm,
        Integer widthCm,
        List<String> garmentTypes,
        String baseColor,
        String baseColorLabel,
        List<String> accentColors,
        String patternType,
        Boolean isPatterned,
        String weaveTexture,
        String visualSummary) {
}
