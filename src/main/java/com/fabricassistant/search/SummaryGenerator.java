package com.fabricassistant.search;

import com.fabricassistant.ai.AiCallGuard;
import com.fabricassistant.config.FabricProperties;
import com.fabricassistant.domain.ColorFamily;
import com.fabricassistant.domain.GarmentType;
import com.fabricassistant.domain.MatchType;
import com.fabricassistant.domain.PatternType;
import com.fabricassistant.query.FabricQueryCriteria;
import com.fabricassistant.query.FiberRequirement;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.ai.chat.client.ChatClient;
import org.springframework.ai.chat.model.ChatModel;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.stereotype.Component;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Collectors;

/**
 * Builds the result summary strictly from returned rows (FR-5.2). The deterministic template is
 * always available; an optional LLM narrative is accepted only if every SKU and percentage it
 * mentions appears in the results, otherwise the template is used.
 */
@Component
public class SummaryGenerator {

    private static final Logger log = LoggerFactory.getLogger(SummaryGenerator.class);
    private static final Pattern SKU_LIKE = Pattern.compile("\\b[A-Z]{2,}[A-Z0-9]*-[A-Z0-9-]+\\b");
    private static final Pattern PERCENT = Pattern.compile("(\\d{1,3})\\s*%");

    private final ChatClient chat;
    private final AiCallGuard guard;

    public SummaryGenerator(ObjectProvider<ChatModel> chatModel, AiCallGuard guard, FabricProperties props) {
        ChatModel m = props.search().llmSummary() ? chatModel.getIfAvailable() : null;
        ChatClient.Builder b = m == null ? null : ChatClient.builder(m);
        this.chat = b == null ? null : b.build();
        this.guard = guard;
    }

    /**
     * Where a summary came from: the LLM, the template because no LLM is configured (or nothing was found),
     * or the template because the LLM's text failed the grounding check or the call failed.
     */
    public enum Source { LLM, TEMPLATE, TEMPLATE_UNGROUNDED, TEMPLATE_LLM_FAILED }

    public record Summary(String text, Source source) {
    }

    public String summarise(FabricQueryCriteria c, List<SearchResultItem> results) {
        return summarize(c, results).text();
    }

    /** Generation step of the RAG flow: the LLM writes from the retrieved, verified rows only. */
    public Summary summarize(FabricQueryCriteria c, List<SearchResultItem> results) {
        String template = template(c, results);
        if (chat == null || results.isEmpty()) return new Summary(template, Source.TEMPLATE);
        try {
            String rows = results.stream().limit(10).map(r -> "- " + r.skuCode() + " | " + r.mill() + " | " + r.composition()
                    + " | " + (r.weightGsm() == null ? "weight n/a" : r.weightGsm() + " GSM") + " | " + r.badge()
                    + " | " + r.matchType()
                    + (r.caveats().isEmpty() ? "" : " | caveats: " + String.join("; ", r.caveats())))
                    .collect(Collectors.joining("\n"));
            String text = guard.call("summary", () -> chat.prompt()
                    .system("Summarise fabric search results for a tailor in at most 3 sentences. Use ONLY the facts in "
                            + "the rows given. Say how many are exact and what the near matches miss. Do not mention "
                            + "prices, availability or any SKU, mill, fibre or weight not in the rows.")
                    .user("Request criteria: " + template + "\nRows:\n" + rows)
                    .call().content());
            if (text != null && grounded(text, results)) return new Summary(text.trim(), Source.LLM);
            log.warn("Discarded ungrounded LLM summary: {}", text);
            return new Summary(template, Source.TEMPLATE_UNGROUNDED);
        } catch (RuntimeException e) {
            log.warn("LLM summary failed, using template: {}", e.getMessage());
            return new Summary(template, Source.TEMPLATE_LLM_FAILED);
        }
    }

    static boolean grounded(String text, List<SearchResultItem> results) {
        Set<String> skus = results.stream().map(SearchResultItem::skuCode).collect(Collectors.toSet());
        Matcher m = SKU_LIKE.matcher(text);
        while (m.find()) if (!skus.contains(m.group())) return false;
        String compositions = results.stream().map(SearchResultItem::composition).collect(Collectors.joining(" "));
        Matcher p = PERCENT.matcher(text);
        while (p.find()) if (!compositions.contains(p.group(1) + "%")) return false;
        return true;
    }

    static String template(FabricQueryCriteria c, List<SearchResultItem> results) {
        long exact = results.stream().filter(r -> r.matchType() == MatchType.EXACT).count();
        long near = results.size() - exact;
        String what = describe(c);
        if (results.isEmpty()) return "No fabrics found" + (what.isEmpty() ? "." : " " + what + ".");
        StringBuilder sb = new StringBuilder("Found ");
        if (exact > 0) {
            sb.append(exact).append(exact == 1 ? " exact match" : " exact matches");
            if (!what.isEmpty()) sb.append(' ').append(what);
            if (near > 0) sb.append(", plus ").append(near).append(near == 1 ? " near match" : " near matches");
        } else {
            sb.append("no exact matches");
            if (!what.isEmpty()) sb.append(' ').append(what);
            sb.append("; showing ").append(near).append(near == 1 ? " near match" : " near matches")
                    .append(" (see caveats on each)");
        }
        return sb.append('.').toString();
    }

    static String describe(FabricQueryCriteria c) {
        List<String> parts = new ArrayList<>();
        if (!c.requiredFibers().isEmpty()) {
            parts.add("in " + c.requiredFibers().stream().map(SummaryGenerator::fiber).collect(Collectors.joining(" and ")));
        }
        if (!c.baseColors().isEmpty() || !c.accentColors().isEmpty() || !c.patternTypes().isEmpty() || c.isPatterned() != null) {
            StringBuilder v = new StringBuilder("with ");
            if (!c.baseColors().isEmpty()) {
                v.append(article(c.baseColors().getFirst().label())).append(' ')
                        .append(c.baseColors().stream().map(ColorFamily::label).collect(Collectors.joining(" or "))).append(" base");
            }
            boolean patterned = !c.accentColors().isEmpty() || !c.patternTypes().isEmpty() || Boolean.TRUE.equals(c.isPatterned());
            if (patterned) {
                if (!c.baseColors().isEmpty()) v.append(" and ");
                if (!c.accentColors().isEmpty()) v.append(c.accentColors().stream().map(ColorFamily::label).collect(Collectors.joining(" and "))).append(' ');
                v.append(c.patternTypes().isEmpty() ? "pattern"
                        : c.patternTypes().stream().map(PatternType::label).collect(Collectors.joining(" or ")));
            } else if (Boolean.FALSE.equals(c.isPatterned())) {
                v.append(c.baseColors().isEmpty() ? "a solid finish" : ", solid");
            }
            parts.add(v.toString());
        }
        if (!c.garmentTypes().isEmpty()) {
            parts.add("suited for " + c.garmentTypes().stream().map(SummaryGenerator::garment).collect(Collectors.joining(" or ")));
        }
        return String.join(" ", parts);
    }

    private static String fiber(FiberRequirement f) {
        String name = f.fiber().label().toLowerCase(Locale.ROOT);
        if (f.minPercentage() >= 100) return "100% " + name;
        if (f.minPercentage() <= 1) return "some " + name;
        if (f.minPercentage() == 50) return "mostly " + name;
        return "at least " + f.minPercentage() + "% " + name;
    }

    private static String garment(GarmentType g) {
        return switch (g) {
            case JACKET -> "jackets";
            case SUITING -> "suits";
            case SHIRTING -> "shirts";
            case TROUSERS -> "trousers";
            case OVERCOAT -> "overcoats";
            case LINING -> "linings";
        };
    }

    private static String article(String word) {
        return "aeiou".indexOf(word.charAt(0)) >= 0 ? "an" : "a";
    }
}
