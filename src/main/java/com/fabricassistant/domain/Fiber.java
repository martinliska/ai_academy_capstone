package com.fabricassistant.domain;

/** Canonical fibre codes stored in {@code fabric_compositions.fiber_code}. */
public enum Fiber {
    COTTON, WOOL, LINEN, SILK, CASHMERE, MOHAIR, ALPACA, ELASTANE, POLYESTER, POLYAMIDE, VISCOSE, CUPRO, MODAL, OTHER;

    public String label() {
        return name().charAt(0) + name().substring(1).toLowerCase();
    }
}
