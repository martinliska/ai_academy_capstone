package com.fabricassistant.domain;

public enum PatternType {
    SOLID, STRIPE, CHECK, WINDOWPANE, HERRINGBONE, HOUNDSTOOTH, MICRO_PATTERN, FLORAL, OTHER;

    public boolean isPatterned() {
        return this != SOLID;
    }

    public String label() {
        return name().replace('_', ' ').toLowerCase();
    }
}
