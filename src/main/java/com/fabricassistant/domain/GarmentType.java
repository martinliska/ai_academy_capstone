package com.fabricassistant.domain;

/**
 * Garment categories with the typical cloth weight range (g/m²) used both to infer
 * suitability at ingestion time and to infer a soft weight range from a query.
 */
public enum GarmentType {
    SHIRTING(80, 160),
    LINING(50, 120),
    SUITING(220, 330),
    JACKET(220, 380),
    TROUSERS(240, 400),
    OVERCOAT(380, 750);

    private final int minGsm;
    private final int maxGsm;

    GarmentType(int minGsm, int maxGsm) {
        this.minGsm = minGsm;
        this.maxGsm = maxGsm;
    }

    public IntRange gsmRange() {
        return new IntRange(minGsm, maxGsm);
    }

    public boolean suits(int gsm) {
        return gsm >= minGsm && gsm <= maxGsm;
    }
}
