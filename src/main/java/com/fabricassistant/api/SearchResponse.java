package com.fabricassistant.api;

import com.fabricassistant.domain.IntRange;
import com.fabricassistant.query.Constraint;
import com.fabricassistant.query.FabricQueryCriteria;
import com.fabricassistant.search.SearchResultItem;
import com.fabricassistant.search.SearchService;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

public record SearchResponse(ParsedCriteria parsedCriteria, List<SearchResultItem> results, String summary,
                             SearchService.Meta meta) {

    public record ParsedCriteria(
            Map<String, Integer> requiredFibers,
            List<String> baseColors,
            List<String> accentColors,
            List<String> patternTypes,
            Boolean isPatterned,
            List<String> garmentTypes,
            List<String> weaves,
            IntRange weightGsmRange,
            IntRange inferredGsmRange,
            Set<Constraint> explicitConstraints,
            String semanticTextQuery,
            String visualQuery) {

        static ParsedCriteria of(FabricQueryCriteria c) {
            Map<String, Integer> fibers = new LinkedHashMap<>();
            c.requiredFibers().forEach(f -> fibers.put(f.fiber().name(), f.minPercentage()));
            boolean explicitWeight = c.isExplicit(Constraint.WEIGHT);
            return new ParsedCriteria(fibers, names(c.baseColors()), names(c.accentColors()), names(c.patternTypes()),
                    c.isPatterned(), names(c.garmentTypes()), names(c.weaves()),
                    explicitWeight ? c.weightGsmRange() : null, explicitWeight ? null : c.weightGsmRange(),
                    c.explicitConstraints(), c.semanticTextQuery(), c.visualQuery());
        }

        private static List<String> names(List<? extends Enum<?>> values) {
            return values.stream().map(Enum::name).toList();
        }
    }

    static SearchResponse of(SearchService.Response r) {
        return new SearchResponse(ParsedCriteria.of(r.criteria()), r.results(), r.summary(), r.meta());
    }
}
