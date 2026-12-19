package com.fabricassistant.query;

import com.fabricassistant.domain.Fiber;

/** The fabric must contain at least {@code minPercentage}% of {@code fiber}. 100 means pure. */
public record FiberRequirement(Fiber fiber, int minPercentage) {
}
