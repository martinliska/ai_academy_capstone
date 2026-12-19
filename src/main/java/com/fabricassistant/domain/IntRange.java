package com.fabricassistant.domain;

/** Inclusive integer range; either bound may be null (open). */
public record IntRange(Integer min, Integer max) {

    public boolean contains(int value) {
        return (min == null || value >= min) && (max == null || value <= max);
    }

    /** Widens both bounds by the given fraction (e.g. 0.2 = ±20%). */
    public IntRange widen(double fraction) {
        return new IntRange(
                min == null ? null : (int) Math.floor(min * (1 - fraction)),
                max == null ? null : (int) Math.ceil(max * (1 + fraction)));
    }

    public IntRange union(IntRange other) {
        if (other == null) return this;
        Integer lo = (min == null || other.min == null) ? null : Math.min(min, other.min);
        Integer hi = (max == null || other.max == null) ? null : Math.max(max, other.max);
        return new IntRange(lo, hi);
    }

    @Override
    public String toString() {
        return (min == null ? "" : min) + "–" + (max == null ? "" : max);
    }
}
