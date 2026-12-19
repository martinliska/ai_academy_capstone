package com.fabricassistant.api;

import jakarta.validation.constraints.NotBlank;

public record IngestionJobRequest(@NotBlank String millCode, String catalogueCode, Boolean dryRun, Boolean forceReembed) {
}
