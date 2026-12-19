package com.fabricassistant.api;

import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;

import java.util.List;

public record SearchRequest(
        @NotBlank @Size(max = 500) String query,
        @Min(1) @Max(100) Integer limit,
        Boolean includeNearMatches,
        List<String> millFilter) {
}
