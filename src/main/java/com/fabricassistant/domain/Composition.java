package com.fabricassistant.domain;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.util.List;
import java.util.stream.Collectors;

/** Normalised fibre breakdown; shares sum to 100. */
public record Composition(List<FiberShare> shares) {

    public Composition {
        shares = List.copyOf(shares);
    }

    public BigDecimal percentageOf(Fiber fiber) {
        return shares.stream().filter(s -> s.fiber() == fiber)
                .map(FiberShare::percentage).reduce(BigDecimal.ZERO, BigDecimal::add);
    }

    public boolean isEmpty() {
        return shares.isEmpty();
    }

    /** Canonical text, e.g. "98% Cotton / 2% Elastane". */
    public String toText() {
        return shares.stream()
                .map(s -> s.percentage().setScale(0, RoundingMode.HALF_UP).toPlainString() + "% " + s.fiber().label())
                .collect(Collectors.joining(" / "));
    }
}
