package com.fabricassistant.ingest;

/** Mutable per-run counters. */
public final class IngestionCounters {
    private int processed, inserted, updated, skipped, enrichmentErrors;

    public int processed() { return processed; }
    public int inserted() { return inserted; }
    public int updated() { return updated; }
    public int skipped() { return skipped; }
    public int enrichmentErrors() { return enrichmentErrors; }

    void countProcessed() { processed++; }
    void countInserted() { inserted++; }
    void countUpdated() { updated++; }
    void countSkipped() { skipped++; }
    void countEnrichmentError() { enrichmentErrors++; }

    @Override
    public String toString() {
        return "processed=" + processed + " inserted=" + inserted + " updated=" + updated
                + " skipped=" + skipped + " enrichmentErrors=" + enrichmentErrors;
    }
}
