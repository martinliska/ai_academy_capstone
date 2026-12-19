package com.fabricassistant.ingest;

import java.time.OffsetDateTime;
import java.util.List;

public record IngestionJob(
        long id,
        String millCode,
        String catalogueCode,
        boolean dryRun,
        boolean forceReembed,
        Status status,
        int itemsProcessed,
        int itemsInserted,
        int itemsUpdated,
        int itemsSkipped,
        int enrichmentErrors,
        List<String> errors,
        OffsetDateTime createdAt,
        OffsetDateTime startedAt,
        OffsetDateTime finishedAt) {

    public enum Status { PENDING, RUNNING, COMPLETED, FAILED }
}
