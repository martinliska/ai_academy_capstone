package com.fabricassistant.search;

import com.fabricassistant.domain.MatchType;

import java.util.List;

/** Outcome of checking one fabric against the parsed criteria in code (FR-5.1). */
public record Verification(MatchType matchType, String badge, List<String> matchReasons, List<String> caveats) {
}
