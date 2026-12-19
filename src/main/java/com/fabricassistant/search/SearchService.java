package com.fabricassistant.search;

import com.fabricassistant.agent.SearchAgent;
import com.fabricassistant.agent.SearchAgentTools;
import com.fabricassistant.config.FabricProperties;
import com.fabricassistant.domain.MatchType;
import com.fabricassistant.enrich.ImageEmbeddingClient;
import com.fabricassistant.enrich.TextEmbeddingService;
import com.fabricassistant.ingest.SwatchImageStore;
import com.fabricassistant.query.Constraint;
import com.fabricassistant.query.FabricQueryCriteria;
import com.fabricassistant.query.FiberRequirement;
import com.fabricassistant.query.QueryUnderstandingService;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.ObjectMapper;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * The search workflow:
 * <ol>
 *   <li><b>Parse</b> the request into criteria (Ollama LLM, rule-based fallback).</li>
 *   <li><b>Retrieve</b> (RAG): embed the query and run one hybrid SQL query over PostgreSQL + pgvector
 *       (lexical, text vector, image vector, attributes), fused with weighted RRF.</li>
 *   <li><b>Verify</b> every result in code against the request: EXACT, or PARTIAL with caveats.</li>
 *   <li><b>Reflect</b>: if the strict search found too few exact matches, the {@link SearchAgent} decides
 *       which constraints to loosen, using tools; without an LLM (or if it fails) fixed tiers run instead.</li>
 *   <li><b>Summarise</b> from the returned rows only (grounded LLM summary, template fallback).</li>
 * </ol>
 */
@Service
public class SearchService {

    private static final Logger log = LoggerFactory.getLogger(SearchService.class);
    private static final Set<String> STOPWORDS = Set.of("a", "an", "the", "for", "with", "and", "or", "of", "in", "on",
            "to", "some", "something", "i", "me", "my", "want", "need", "looking", "like", "would", "please", "show",
            "find", "fabric", "fabrics", "cloth", "material", "that", "is", "it", "be", "suitable", "good");
    private static final Pattern TOKEN = Pattern.compile("[\\p{L}\\p{N}]+(?:-[\\p{L}\\p{N}]+)*");
    private static final Pattern SKU_TOKEN = Pattern.compile("\\b(?=[\\w-]*\\d)(?=[\\w-]*[A-Za-z])[A-Za-z0-9]+(?:[-_.][A-Za-z0-9]+)+\\b");

    private final QueryUnderstandingService understanding;
    private final HybridSearchRepository repository;
    private final TextEmbeddingService textEmbeddings;
    private final ImageEmbeddingClient imageEmbeddings;
    private final SummaryGenerator summaries;
    private final SearchAgent agent;
    private final SwatchImageStore images;
    private final FabricProperties.Search config;
    private final ObjectMapper mapper;

    public SearchService(QueryUnderstandingService understanding, HybridSearchRepository repository,
                         TextEmbeddingService textEmbeddings, ImageEmbeddingClient imageEmbeddings,
                         SummaryGenerator summaries, SearchAgent agent, SwatchImageStore images, FabricProperties props,
                         ObjectMapper mapper) {
        this.understanding = understanding;
        this.repository = repository;
        this.textEmbeddings = textEmbeddings;
        this.imageEmbeddings = imageEmbeddings;
        this.summaries = summaries;
        this.agent = agent;
        this.images = images;
        this.config = props.search();
        this.mapper = mapper;
    }

    public record Request(String query, int limit, boolean includeNearMatches, List<String> millFilter) {
    }

    public record Response(FabricQueryCriteria criteria, List<SearchResultItem> results, String summary, Meta meta) {
    }

    /**
     * @param relaxation   NONE (the strict search was enough), AGENT (the search agent decided), RULES (fixed tiers),
     *                     or AGENT+RULES (the agent ended with no results, so the fixed tiers ran after it)
     * @param agent        the agent's trace when it ran, else null
     * @param summarySource where the summary came from (LLM, or which template fallback)
     */
    public record Meta(String parser, String parserFallbackReason, List<String> tiersRun, boolean textVectorUsed,
                       boolean imageVectorUsed, long parseMillis, long retrievalMillis, Long llmTokens,
                       String relaxation, AgentTrace agent, SummaryGenerator.Source summarySource) {
    }

    /** What the search agent did: each tool call, why it stopped, and its explanation for the tailor. */
    public record AgentTrace(String stopReason, List<String> relaxations, String conclusion,
                             List<SearchAgent.Step> steps, Long tokens, String fallbackReason) {
    }

    /**
     * A visual reference for "find fabrics like this": a photo's image vector, or a stored fabric's vectors.
     * Its image signal is weighted above the other signals; {@code excludeIds} drops the reference fabric itself.
     */
    public record VisualReference(String label, float[] imageVector, float[] textVector, Set<Long> excludeIds) {
    }

    public Response search(Request request) {
        return search(request, null);
    }

    /** @param visual optional visual reference; the text query (may be blank) then only adds filters and boosts */
    public Response search(Request request, VisualReference visual) {
        long t0 = System.nanoTime();
        boolean hasText = request.query() != null && !request.query().isBlank();
        QueryUnderstandingService.ParsedQuery parsed = hasText ? understanding.parse(request.query())
                : new QueryUnderstandingService.ParsedQuery(FabricQueryCriteria.rawOnly(null),
                QueryUnderstandingService.Parser.RULES, null, null);
        FabricQueryCriteria c = parsed.criteria();
        long t1 = System.nanoTime();
        if (hasText) logCriteria(request.query(), parsed);

        // Embed the query once; reused by every tier. Embedding failures degrade to lexical + attributes.
        float[] textVec = visual != null ? visual.textVector() : null;
        if (textVec == null && hasText) {
            try {
                textVec = textEmbeddings.embedQuery(c.semanticTextQuery()).orElse(null);
            } catch (RuntimeException e) {
                log.warn("Query embedding failed, continuing without text vectors: {}", e.getMessage());
            }
        }
        float[] imageVec = visual != null ? visual.imageVector() : null;
        if (imageVec == null && c.hasVisualIntent() && c.visualQuery() != null) {
            try {
                imageVec = imageEmbeddings.embedText(c.visualQuery()).orElse(null);
            } catch (RuntimeException e) {
                log.warn("Visual query embedding failed, continuing without image vectors: {}", e.getMessage());
            }
        }
        String tsQuery = tsQuery(c.semanticTextQuery());
        List<String> skuTokens = hasText ? skuTokens(request.query()) : List.of();
        Set<Long> excluded = visual == null || visual.excludeIds() == null ? Set.of() : visual.excludeIds();
        double imageWeight = visual != null && visual.imageVector() != null ? 3.0 : 1.0;
        List<String> mills = request.millFilter() == null ? List.of()
                : request.millFilter().stream().map(s -> s.toUpperCase(Locale.ROOT)).toList();

        List<SearchFilter> tiers = tiers(c, mills);
        Retrieval run = new Retrieval(c, tsQuery, textVec, imageVec, skuTokens, imageWeight, request.limit(),
                request.includeNearMatches(), excluded);
        run.tier(tiers.getFirst());

        // Reflection: too few exact matches -> loosen constraints, chosen by the agent or by fixed tiers.
        String relaxation = "NONE";
        AgentTrace trace = null;
        if (request.includeNearMatches() && run.needsMore()) {
            boolean agentDone = false;
            if (visual == null && hasText && agent.isEnabled()) {
                SearchAgent.Outcome o = agent.run(new SearchAgentTools(request.query(), c, tiers.getFirst(), run::tier,
                        run::preview, run::sorted, request.limit(), config.minResultsBeforeRelaxation()));
                trace = new AgentTrace(o.stopReason(), o.relaxations(), o.conclusion(), o.steps(), o.tokens(), o.failure());
                agentDone = o.completed();
            }
            // Safety net: the agent may stop with nothing to show; then the fixed tiers still get a chance.
            boolean safetyNet = agentDone && run.results.isEmpty();
            relaxation = !agentDone ? "RULES" : safetyNet ? "AGENT+RULES" : "AGENT";
            for (SearchFilter tier : agentDone && !safetyNet ? List.<SearchFilter>of() : tiers.subList(1, tiers.size())) {
                if (!run.needsMore()) break;
                log.info("Filter relaxation: {} results ({} exact) < {}, running tier {}", run.results.size(),
                        run.exactCount(), config.minResultsBeforeRelaxation(), tier.tier());
                run.tier(tier);
            }
        }
        List<SearchResultItem> results = run.sorted();
        long t2 = System.nanoTime();

        SummaryGenerator.Summary summary;
        if (visual != null && c.explicitConstraints().isEmpty()) {
            summary = new SummaryGenerator.Summary("Showing " + results.size() + (results.size() == 1 ? " fabric" : " fabrics")
                    + " most similar to " + visual.label() + ".", SummaryGenerator.Source.TEMPLATE);
        } else {
            summary = summaries.summarize(c, results);
            if (visual != null) summary = new SummaryGenerator.Summary("Similar to " + visual.label() + ": " + summary.text(),
                    summary.source());
        }
        Meta meta = new Meta(parsed.parser().name(), parsed.fallbackReason(), run.tiersRun, textVec != null, imageVec != null,
                (t1 - t0) / 1_000_000, (t2 - t1) / 1_000_000, parsed.llmTokens(), relaxation, trace, summary.source());
        log.info("Search '{}'{} -> {} results ({} exact), tiers={}, relaxation={}, parse={}ms retrieval={}ms tokens={}",
                request.query(), visual == null ? "" : " + " + visual.label(), results.size(), run.exactCount(),
                run.tiersRun, relaxation, meta.parseMillis(), meta.retrievalMillis(), parsed.llmTokens());
        return new Response(c, results, summary.text(), meta);
    }

    /** State of one search: the signals reused by every tier, and the results collected so far. */
    private final class Retrieval {
        final FabricQueryCriteria criteria;
        final String tsQuery;
        final float[] textVec;
        final float[] imageVec;
        final List<String> skuTokens;
        final double imageWeight;
        final int limit;
        final boolean includeNearMatches;
        final Set<Long> seen;
        final List<SearchResultItem> results = new ArrayList<>();
        final List<String> tiersRun = new ArrayList<>();

        Retrieval(FabricQueryCriteria criteria, String tsQuery, float[] textVec, float[] imageVec, List<String> skuTokens,
                  double imageWeight, int limit, boolean includeNearMatches, Set<Long> excluded) {
            this.criteria = criteria;
            this.tsQuery = tsQuery;
            this.textVec = textVec;
            this.imageVec = imageVec;
            this.skuTokens = skuTokens;
            this.imageWeight = imageWeight;
            this.limit = limit;
            this.includeNearMatches = includeNearMatches;
            this.seen = new LinkedHashSet<>(excluded);
        }

        boolean needsMore() {
            return results.size() < limit && exactCount() < config.minResultsBeforeRelaxation();
        }

        long exactCount() {
            return results.stream().filter(r -> r.matchType() == MatchType.EXACT).count();
        }

        List<SearchResultItem> sorted() {
            List<SearchResultItem> out = new ArrayList<>(results);
            out.sort(Comparator.comparing((SearchResultItem r) -> r.matchType() == MatchType.EXACT ? 0 : 1)
                    .thenComparing(Comparator.comparingDouble(SearchResultItem::score).reversed()));
            return out;
        }

        /** Runs one filter, verifies each new fabric against the original criteria, and returns what it added. */
        List<SearchResultItem> tier(SearchFilter tier) {
            tiersRun.add(tier.tier());
            if (results.size() >= limit) return List.of();
            List<SearchResultItem> added = candidates(tier);
            for (SearchResultItem item : added) {
                seen.add(item.fabricId());
                results.add(item);
            }
            return added;
        }

        /** What {@link #tier} would add, without adding it: the agent's what-if analysis. */
        List<SearchResultItem> preview(SearchFilter tier) {
            return results.size() >= limit ? List.of() : candidates(tier);
        }

        private List<SearchResultItem> candidates(SearchFilter tier) {
            List<RankedCandidate> ranked = repository.rank(new HybridSearchRepository.Query(
                    tier, tsQuery, textVec, imageVec, skuTokens, config.candidatePool()));
            List<Scored> fused = fuse(ranked, tsQuery != null, textVec != null, imageVec != null, imageWeight).stream()
                    .filter(s -> !seen.contains(s.candidate().fabricId()))
                    .limit(limit - results.size())
                    .toList();
            Map<Long, FabricRow> rows = repository.load(fused.stream().map(s -> s.candidate().fabricId()).toList());
            List<SearchResultItem> out = new ArrayList<>();
            for (Scored s : fused) {
                FabricRow row = rows.get(s.candidate().fabricId());
                if (row == null) continue;
                Verification v = ConstraintVerifier.verify(row, criteria);
                if (!includeNearMatches && v.matchType() != MatchType.EXACT) continue;
                out.add(toItem(row, v, s, tier.tier()));
                log.debug("{} {} score={} lex={} tvec={} ivec={} attr={}", tier.tier(), row.skuCode(),
                        String.format("%.3f", s.score()), s.candidate().lexicalRank(), s.candidate().textVectorRank(),
                        s.candidate().imageVectorRank(), String.format("%.2f", s.candidate().attributeScore()));
            }
            return out;
        }
    }

    /** Progressive relaxation tiers (FR-4.3). */
    static List<SearchFilter> tiers(FabricQueryCriteria c, List<String> mills) {
        SearchFilter.Boosts boosts = new SearchFilter.Boosts(c.baseColors(), c.accentColors(), c.patternTypes(),
                c.isPatterned(), c.garmentTypes(), c.weaves());
        List<FiberRequirement> relaxedFibers = c.requiredFibers().stream()
                .map(f -> f.minPercentage() >= 50 ? new FiberRequirement(f.fiber(), f.minPercentage() - 15) : f).toList();
        Boolean patterned = c.isPatterned() != null ? c.isPatterned()
                : c.patternTypes().isEmpty() ? null : Boolean.valueOf(c.patternTypes().stream().anyMatch(p -> p.isPatterned()));

        SearchFilter strict = new SearchFilter("STRICT", mills, c.requiredFibers(), c.weightGsmRange(),
                c.baseColors(), c.accentColors(), c.patternTypes(), c.isPatterned(),
                c.isExplicit(Constraint.WEAVE) ? c.weaves() : List.of(), boosts);
        SearchFilter relaxed = new SearchFilter("RELAXED", mills, relaxedFibers,
                c.weightGsmRange() == null ? null : c.weightGsmRange().widen(0.2),
                c.baseColors(), List.of(), List.of(), patterned, List.of(), boosts);
        List<FiberRequirement> presentFibers = c.requiredFibers().stream()
                .map(f -> new FiberRequirement(f.fiber(), 1)).toList();
        SearchFilter broad = new SearchFilter("BROAD", mills, presentFibers, null,
                List.of(), List.of(), List.of(), null, List.of(), boosts);
        return List.of(strict, relaxed, broad);
    }

    record Scored(RankedCandidate candidate, double score) {
    }

    /** Weighted Reciprocal Rank Fusion plus attribute boost, normalised to [0, 1] (FR-4.2). */
    List<Scored> fuse(List<RankedCandidate> ranked, boolean lexical, boolean textVector, boolean imageVector) {
        return fuse(ranked, lexical, textVector, imageVector, 1.0);
    }

    List<Scored> fuse(List<RankedCandidate> ranked, boolean lexical, boolean textVector, boolean imageVector,
                      double wImage) {
        double k = config.rrfK();
        double wLex = 1.0, wText = 1.0, wAttr = 2.0 / (k + 1);
        double max = wAttr + (lexical ? wLex / (k + 1) : 0) + (textVector ? wText / (k + 1) : 0)
                + (imageVector ? wImage / (k + 1) : 0);
        return ranked.stream().map(r -> {
            if (r.skuHit()) return new Scored(r, 1.0); // the user typed this SKU
            double s = wAttr * r.attributeScore();
            if (r.lexicalRank() != null) s += wLex / (k + r.lexicalRank());
            if (r.textVectorRank() != null) s += wText / (k + r.textVectorRank());
            if (r.imageVectorRank() != null) s += wImage / (k + r.imageVectorRank());
            return new Scored(r, Math.round(s / max * 1000) / 1000.0);
        }).sorted(Comparator.comparingDouble(Scored::score).reversed()
                .thenComparingLong(s -> s.candidate().fabricId())).toList();
    }

    /** Tokens that look like SKU codes (letters and digits joined by - _ or .), lower-cased. */
    static List<String> skuTokens(String query) {
        List<String> out = new ArrayList<>();
        Matcher m = SKU_TOKEN.matcher(query);
        while (m.find()) out.add(m.group().toLowerCase(Locale.ROOT));
        return out;
    }

    /** OR-query of content words for {@code to_tsquery}; null when nothing is left. */
    static String tsQuery(String text) {
        if (text == null) return null;
        Set<String> tokens = new LinkedHashSet<>();
        Matcher m = TOKEN.matcher(text.toLowerCase(Locale.ROOT));
        while (m.find()) {
            for (String t : m.group().split("-")) {
                if (t.length() >= 2 && !STOPWORDS.contains(t)) tokens.add(t);
            }
            // SKUs are also indexed without separators ("aur1013"), which Postgres' parser keeps intact.
            if (m.group().contains("-")) tokens.add(m.group().replace("-", ""));
        }
        return tokens.isEmpty() ? null : String.join(" | ", tokens);
    }

    private SearchResultItem toItem(FabricRow row, Verification v, Scored s, String tier) {
        RankedCandidate r = s.candidate();
        List<String> explanation = new ArrayList<>(v.matchReasons());
        v.caveats().forEach(cv -> explanation.add("⚠ " + cv));
        return new SearchResultItem(row.id(), row.millName(), row.catalogueName(), row.skuCode(), row.compositionText(),
                row.weightGsm(), row.baseColor(), row.accentColors(), row.patternType(), row.weaveTexture(),
                images.publicUrl(row.croppedImagePath()), row.sourceUrl(), v.matchType(), s.score(), v.badge(),
                v.matchReasons(), v.caveats(), String.join("; ", explanation), tier,
                new SearchResultItem.ScoreBreakdown(r.lexicalRank(), round(r.lexicalScore()), r.textVectorRank(),
                        round(r.textVectorScore()), r.imageVectorRank(), round(r.imageVectorScore()),
                        Math.round(r.attributeScore() * 1000) / 1000.0));
    }

    private static Double round(Double d) {
        return d == null ? null : Math.round(d * 1000) / 1000.0;
    }

    private void logCriteria(String query, QueryUnderstandingService.ParsedQuery parsed) {
        if (!log.isInfoEnabled()) return;
        try {
            log.info("Parsed query '{}' via {}: {}", query, parsed.parser(), mapper.writeValueAsString(parsed.criteria()));
        } catch (JacksonException e) {
            log.info("Parsed query '{}' via {}: {}", query, parsed.parser(), parsed.criteria());
        }
    }
}
