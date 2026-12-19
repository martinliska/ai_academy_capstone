package com.fabricassistant.domain;

/** Normalised colour families used for {@code base_color} and {@code accent_colors}. */
public enum ColorFamily {
    WHITE, CREAM, BEIGE, TAN, BROWN, LIGHT_GREY, GREY, CHARCOAL, BLACK,
    LIGHT_BLUE, BLUE, NAVY, TEAL, GREEN, OLIVE, YELLOW, ORANGE, RED, BURGUNDY, PINK, PURPLE;

    public String label() {
        return name().replace('_', ' ').toLowerCase();
    }
}
