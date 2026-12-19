package com.fabricassistant.agent;

import com.fabricassistant.domain.MatchType;
import com.fabricassistant.query.Constraint;
import com.fabricassistant.query.FabricQueryCriteria;
import com.fabricassistant.search.Relaxation;
import com.fabricassistant.search.SearchFilter;
import com.fabricassistant.search.SearchResultItem;
import org.springframework.ai.tool.annotation.Tool;
import org.springframework.ai.tool.annotation.ToolParam;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.function.Function;
import java.util.function.Supplier;
import java.util.stream.Collectors;

/**
 * The tools the {@link SearchAgent} may call, bound to one search request. Tool results are plain
 * text reports, written for the model to reason over.
 */
public final class SearchAgentTools {

    private final String query;
    private final FabricQueryCriteria criteria;
    private final Function<SearchFilter, List<SearchResultItem>> search;
    private final Function<SearchFilter, List<SearchResultItem>> preview;
    private final Supplier<List<SearchResultItem>> results;
    private final int limit;
    private final int enoughExact;
    private final List<String> applied = new ArrayList<>();
    private SearchFilter current;

    /**
     * @param start   the strict filter that was already run
     * @param search  runs a filter and returns the fabrics it added to the result list
     * @param preview returns what a filter would add, without adding it
     * @param results the result list so far
     */
    public SearchAgentTools(String query, FabricQueryCriteria criteria, SearchFilter start,
                            Function<SearchFilter, List<SearchResultItem>> search,
                            Function<SearchFilter, List<SearchResultItem>> preview,
                            Supplier<List<SearchResultItem>> results, int limit, int enoughExact) {
        this.query = query;
        this.criteria = criteria;
        this.current = start;
        this.search = search;
        this.preview = preview;
        this.results = results;
        this.limit = limit;
        this.enoughExact = enoughExact;
    }

    @Tool(name = "review_results", description = "Report on the results collected so far: how many are exact, "
            + "what each near match misses, the hard filters now applied and the constraints that can still be loosened.")
    public String reviewResults() {
        return report();
    }

    @Tool(name = "preview_relaxations", description = "What-if analysis that changes nothing: for each constraint "
            + "you could loosen next, how many new fabrics a search would add and what the best of them would miss. "
            + "Use it to pick the step that helps most while giving up least.")
    public String previewRelaxations() {
        StringBuilder sb = new StringBuilder("If you loosened one more constraint now (nothing has been changed):\n");
        boolean any = false;
        for (Relaxation r : Relaxation.values()) {
            SearchFilter next = r.apply(current).orElse(null);
            if (next == null) continue;
            any = true;
            List<SearchResultItem> would = preview.apply(next);
            sb.append("- ").append(r).append(" (").append(criteria.isExplicit(r.constraint()) ? "explicit" : "inferred")
                    .append("): would add ").append(would.size()).append(would.size() == 1 ? " fabric" : " fabrics");
            if (!would.isEmpty()) {
                SearchResultItem best = would.getFirst();
                sb.append("; best ").append(best.skuCode()).append(best.caveats().isEmpty() ? " (exact)"
                        : " misses: " + String.join("; ", best.caveats()));
            }
            sb.append('\n');
        }
        return any ? sb.toString() : "Every filter is already loosened.";
    }

    @Tool(name = "relax_constraint", description = "Loosen one hard filter and search again. The new matches are added "
            + "to the results and the updated report is returned. Fabrics that still match the loosened criterion keep "
            + "ranking first. Call once per constraint.")
    public String relaxConstraint(
            @ToolParam(description = "One of: FIBER_PERCENTAGE, FIBER_PRESENCE, WEIGHT_WIDEN, WEIGHT_REMOVE, ACCENT_COLOR, "
                    + "PATTERN_TYPE, PATTERNED, BASE_COLOR, WEAVE") String constraint,
            @ToolParam(description = "Why this is the least important constraint to loosen now") String reason) {
        Relaxation r = Relaxation.parse(constraint).orElse(null);
        if (r == null) return "Unknown constraint '" + constraint + "'. Options: " + options();
        SearchFilter next = r.apply(current).orElse(null);
        if (next == null) return r + " changes nothing: that filter is not applied or already loosened. Options: " + options();
        applied.add(r.name());
        current = next.withTier("AGENT+" + String.join("+", applied));
        List<SearchResultItem> added = search.apply(current);
        long addedExact = added.stream().filter(i -> i.matchType() == MatchType.EXACT).count();
        return "Loosened " + r + " (" + r.description() + "). The search added " + added.size() + " fabrics ("
                + addedExact + " exact).\n\n" + report();
    }

    /** First user message: the request, the parsed constraints and the strict search's outcome. */
    String openingReport() {
        return "Tailor's request: \"" + query + "\"\n\nConstraints the parser extracted:\n" + constraints()
                + "\nThe strict search found too few exact matches.\n\n" + report();
    }

    boolean isFull() {
        List<SearchResultItem> r = results.get();
        return r.size() >= limit || r.stream().filter(i -> i.matchType() == MatchType.EXACT).count() >= enoughExact;
    }

    List<String> applied() {
        return List.copyOf(applied);
    }

    /** Used when the loop ends without a closing message from the model. */
    String defaultConclusion() {
        if (applied.isEmpty()) return "No constraint was loosened.";
        return "Loosened: " + applied.stream().map(a -> Relaxation.valueOf(a).description())
                .collect(Collectors.joining("; ")) + ".";
    }

    private String report() {
        List<SearchResultItem> r = results.get();
        long exact = r.stream().filter(i -> i.matchType() == MatchType.EXACT).count();
        StringBuilder sb = new StringBuilder();
        sb.append("Results so far: ").append(r.size()).append(" (").append(exact).append(" exact, ")
                .append(r.size() - exact).append(" near). The list is full at ").append(limit).append(" results or ")
                .append(enoughExact).append(" exact matches").append(isFull() ? ": IT IS FULL, stop now." : ".").append('\n');
        r.stream().limit(10).forEach(i -> sb.append("- ").append(i.skuCode()).append(' ').append(i.matchType())
                .append(": ").append(i.composition()).append(i.weightGsm() == null ? "" : ", " + i.weightGsm() + " GSM")
                .append(i.caveats().isEmpty() ? "" : " | misses: " + String.join("; ", i.caveats())).append('\n'));
        sb.append("\nHard filters now applied:\n").append(describe(current));
        sb.append("\nConstraints you can still loosen: ").append(options());
        return sb.toString();
    }

    private String options() {
        String opts = Arrays.stream(Relaxation.values()).filter(x -> x.apply(current).isPresent())
                .map(x -> x + " (" + (criteria.isExplicit(x.constraint()) ? "explicit" : "inferred") + ": "
                        + x.description() + ")")
                .collect(Collectors.joining("; "));
        return opts.isEmpty() ? "none, every filter is already loosened" : opts;
    }

    private String constraints() {
        StringBuilder sb = new StringBuilder();
        FabricQueryCriteria c = criteria;
        if (!c.requiredFibers().isEmpty()) line(sb, Constraint.FIBERS, c.requiredFibers().stream()
                .map(f -> f.fiber().name() + " >= " + f.minPercentage() + "%").collect(Collectors.joining(", ")));
        if (c.weightGsmRange() != null) {
            sb.append("- WEIGHT (").append(c.isExplicit(Constraint.WEIGHT) ? "explicit" : "inferred from the garment "
                    + c.garmentTypes()).append("): ").append(c.weightGsmRange()).append(" GSM\n");
        }
        if (!c.baseColors().isEmpty()) line(sb, Constraint.BASE_COLOR, names(c.baseColors()));
        if (!c.accentColors().isEmpty()) line(sb, Constraint.ACCENT_COLOR, names(c.accentColors()));
        if (!c.patternTypes().isEmpty()) line(sb, Constraint.PATTERN, names(c.patternTypes()));
        else if (c.isPatterned() != null) line(sb, Constraint.PATTERN, c.isPatterned() ? "any pattern" : "solid");
        if (!c.weaves().isEmpty() && c.isExplicit(Constraint.WEAVE)) line(sb, Constraint.WEAVE, names(c.weaves()));
        if (!c.garmentTypes().isEmpty()) sb.append("- GARMENT (not a filter): ").append(names(c.garmentTypes())).append('\n');
        return sb.isEmpty() ? "- none\n" : sb.toString();
    }

    private void line(StringBuilder sb, Constraint k, String value) {
        sb.append("- ").append(k).append(" (").append(criteria.isExplicit(k) ? "explicit" : "inferred").append("): ")
                .append(value).append('\n');
    }

    private static String describe(SearchFilter f) {
        List<String> lines = new ArrayList<>();
        if (!f.fibers().isEmpty()) lines.add("fibres " + f.fibers().stream()
                .map(r -> r.fiber().name() + " >= " + r.minPercentage() + "%").collect(Collectors.joining(", ")));
        if (f.weightGsm() != null) lines.add("weight " + f.weightGsm() + " GSM");
        if (!f.baseColors().isEmpty()) lines.add("ground colour " + names(f.baseColors()));
        if (!f.accentColorsAll().isEmpty()) lines.add("accent colours " + names(f.accentColorsAll()));
        if (!f.patternTypes().isEmpty()) lines.add("pattern " + names(f.patternTypes()));
        else if (f.patterned() != null) lines.add(f.patterned() ? "patterned only" : "solid only");
        if (!f.weaves().isEmpty()) lines.add("weave " + names(f.weaves()));
        return lines.isEmpty() ? "- none\n" : lines.stream().map(l -> "- " + l + "\n").collect(Collectors.joining());
    }

    private static String names(List<? extends Enum<?>> values) {
        return values.stream().map(Enum::name).collect(Collectors.joining(", "));
    }
}
