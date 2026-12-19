package com.fabricassistant.eval;

import com.fabricassistant.domain.MatchType;
import com.fabricassistant.search.SearchResultItem;
import com.fabricassistant.search.SearchService;
import com.fabricassistant.search.SummaryGenerator;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.core.io.ClassPathResource;
import org.springframework.stereotype.Service;
import tools.jackson.core.type.TypeReference;
import tools.jackson.databind.ObjectMapper;

import java.io.IOException;
import java.io.InputStream;
import java.io.UncheckedIOException;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.function.Function;
import java.util.stream.Collectors;

/**
 * Evaluation: runs the golden set ({@code eval/golden-queries.json}, tailoring prompts mapped to the
 * SKUs a tailor would expect) through the real search and scores it.
 * <ul>
 *   <li><b>Accuracy</b>: Hit@1 and the share of relevant SKUs returned as EXACT matches. A relevant SKU
 *       may be PARTIAL only where the entry's {@code partialOk} says why its caveat is right.</li>
 *   <li><b>Relevance</b>: Recall@10 and Precision@5 (with the maximum P@5 the set allows).</li>
 *   <li><b>Clarity</b>: the share of LLM summaries that passed the grounding check (no SKU or
 *       percentage that is not in the results), and how often the agent explained a relaxation.</li>
 * </ul>
 * It also reports which parser and relaxation mode answered each query, and the latency. Run it from
 * {@code POST /api/v1/eval/run} against the configured models, or offline in {@code GoldenEvalIT}.
 */
@Service
public class EvaluationService {

    private static final Logger log = LoggerFactory.getLogger(EvaluationService.class);

    private final SearchService search;
    private final ObjectMapper mapper;

    public EvaluationService(SearchService search, ObjectMapper mapper) {
        this.search = search;
        this.mapper = mapper;
    }

    /** {@code partialOk}: relevant SKU -> why it is correctly PARTIAL for this query. */
    public record Case(String query, List<String> relevant, Map<String, String> partialOk) {
        public Map<String, String> allowedPartial() {
            return partialOk == null ? Map.of() : partialOk;
        }
    }

    public record CaseResult(String query, List<String> expected, List<String> top5, double recallAt10,
                             double precisionAt5, boolean hitAt1, int relevantExact, List<String> matchTypeIssues,
                             String parser, String relaxation, List<String> agentRelaxations,
                             SummaryGenerator.Source summarySource, long millis) {
    }

    public record Report(int queries, double recallAt10, double precisionAt5, double maxPrecisionAt5, double hitAt1,
                         int relevantExact, int relevantTotal, List<String> matchTypeIssues,
                         Double groundedSummaryRate, Map<String, Long> parsers, Map<String, Long> relaxationModes,
                         Map<String, Long> summarySources, long medianMillis, long totalMillis,
                         List<String> misses, List<CaseResult> cases) {
    }

    public List<Case> goldenSet() {
        try (InputStream in = new ClassPathResource("eval/golden-queries.json").getInputStream()) {
            return mapper.readValue(in, new TypeReference<>() {
            });
        } catch (IOException e) {
            throw new UncheckedIOException("Cannot read eval/golden-queries.json", e);
        }
    }

    /** @param maxQueries run only the first n cases (null = all); handy with slow local models */
    public Report run(Integer maxQueries) {
        List<Case> golden = goldenSet();
        if (maxQueries != null && maxQueries > 0 && maxQueries < golden.size()) golden = golden.subList(0, maxQueries);

        List<CaseResult> cases = new ArrayList<>();
        List<String> issues = new ArrayList<>();
        List<String> misses = new ArrayList<>();
        long started = System.nanoTime();
        for (Case g : golden) {
            long t0 = System.nanoTime();
            SearchService.Response r = search.search(new SearchService.Request(g.query(), 10, true, List.of()));
            long millis = (System.nanoTime() - t0) / 1_000_000;
            List<SearchResultItem> results = r.results();
            List<String> ranked = results.stream().map(SearchResultItem::skuCode).toList();

            int exact = 0;
            List<String> caseIssues = new ArrayList<>();
            for (String sku : g.relevant()) {
                SearchResultItem item = results.stream().filter(i -> i.skuCode().equals(sku)).findFirst().orElse(null);
                boolean isExact = item != null && item.matchType() == MatchType.EXACT;
                if (isExact) exact++;
                boolean allowed = g.allowedPartial().containsKey(sku);
                if (isExact == allowed) { // unexpectedly PARTIAL, or listed as PARTIAL but now EXACT (stale entry)
                    caseIssues.add("'" + g.query() + "' " + sku + ": " + (item == null ? "not returned"
                            : item.matchType() + " " + item.caveats()) + (allowed ? " (listed in partialOk)" : ""));
                }
            }
            issues.addAll(caseIssues);
            long inTop10 = g.relevant().stream().filter(ranked::contains).count();
            long inTop5 = ranked.stream().limit(5).filter(g.relevant()::contains).count();
            double recall = (double) inTop10 / g.relevant().size();
            boolean hit = !ranked.isEmpty() && g.relevant().contains(ranked.getFirst());
            if (recall < 1 || !hit) misses.add(g.query() + " -> " + ranked.stream().limit(5).toList() + " expected " + g.relevant());

            SearchService.Meta m = r.meta();
            cases.add(new CaseResult(g.query(), g.relevant(), ranked.stream().limit(5).toList(), recall, inTop5 / 5.0, hit,
                    exact, caseIssues, m.parser(), m.relaxation(), m.agent() == null ? List.of() : m.agent().relaxations(),
                    m.summarySource(), millis));
        }

        int n = cases.size();
        double recall10 = cases.stream().mapToDouble(CaseResult::recallAt10).sum() / n;
        double precision5 = cases.stream().mapToDouble(CaseResult::precisionAt5).sum() / n;
        double hit1 = cases.stream().filter(CaseResult::hitAt1).count() / (double) n;
        double maxP5 = golden.stream().mapToDouble(g -> Math.min(5, g.relevant().size()) / 5.0).sum() / n;
        int relevantTotal = golden.stream().mapToInt(g -> g.relevant().size()).sum();
        int relevantExact = cases.stream().mapToInt(CaseResult::relevantExact).sum();
        long llm = cases.stream().filter(c -> c.summarySource() == SummaryGenerator.Source.LLM).count();
        long ungrounded = cases.stream().filter(c -> c.summarySource() == SummaryGenerator.Source.TEMPLATE_UNGROUNDED).count();
        Double grounded = llm + ungrounded == 0 ? null : llm / (double) (llm + ungrounded);
        List<Long> times = cases.stream().map(CaseResult::millis).sorted().toList();

        Report report = new Report(n, round(recall10), round(precision5), round(maxP5), round(hit1), relevantExact,
                relevantTotal, issues, grounded == null ? null : round(grounded), count(cases, CaseResult::parser),
                count(cases, CaseResult::relaxation), count(cases, c -> String.valueOf(c.summarySource())),
                times.isEmpty() ? 0 : times.get(times.size() / 2), (System.nanoTime() - started) / 1_000_000, misses, cases);
        log.info("Golden eval over {} prompts: Recall@10={} Precision@5={} (max {}) Hit@1={} EXACT {}/{} grounded summaries={} "
                        + "parsers={} relaxation={} median={}ms", n, report.recallAt10(), report.precisionAt5(),
                report.maxPrecisionAt5(), report.hitAt1(), relevantExact, relevantTotal, grounded, report.parsers(),
                report.relaxationModes(), report.medianMillis());
        misses.forEach(x -> log.info("  miss: {}", x));
        issues.forEach(x -> log.info("  match type: {}", x));
        return report;
    }

    private static Map<String, Long> count(List<CaseResult> cases, Function<CaseResult, String> key) {
        return cases.stream().collect(Collectors.groupingBy(key, TreeMap::new, Collectors.counting()));
    }

    private static double round(double d) {
        return Math.round(d * 1000) / 1000.0;
    }
}
