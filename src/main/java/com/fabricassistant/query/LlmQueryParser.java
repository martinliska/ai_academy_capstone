package com.fabricassistant.query;

import com.fabricassistant.ai.AiCallGuard;
import com.fabricassistant.domain.ColorFamily;
import com.fabricassistant.domain.Fiber;
import com.fabricassistant.domain.GarmentType;
import com.fabricassistant.domain.IntRange;
import com.fabricassistant.domain.PatternType;
import com.fabricassistant.domain.WeaveTexture;
import com.fabricassistant.normalize.ColorNormalizer;
import com.fabricassistant.normalize.PatternNormalizer;
import org.springframework.ai.chat.client.ChatClient;
import org.springframework.ai.chat.messages.SystemMessage;
import org.springframework.ai.chat.messages.UserMessage;
import org.springframework.ai.converter.BeanOutputConverter;
import org.springframework.ai.chat.metadata.Usage;
import org.springframework.ai.chat.model.ChatResponse;

import java.util.ArrayList;
import java.util.EnumSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.function.Function;

/** Translates a prompt into {@link FabricQueryCriteria} with Spring AI structured output (FR-3.1). */
public class LlmQueryParser {

    static final String SYSTEM = """
            You turn a tailor's fabric request into search criteria for a cloth catalogue.
            Rules:
            - Only extract what the request says or clearly implies. Never invent colours, fibres or weights.
            - A colour that describes the ground of the cloth is a base colour; colours of stripes, checks or
              other pattern elements are accent colours. "light blue with red pattern" -> base LIGHT_BLUE, accent RED.
              A lone bright colour with a windowpane or stripe describes the lines: "red windowpane" -> accent RED,
              no base colour. A lone dark or neutral one is the ground: "navy pinstripe" -> base NAVY.
            - Colour families: WHITE, CREAM, BEIGE, TAN, BROWN, LIGHT_GREY, GREY, CHARCOAL, BLACK, LIGHT_BLUE, BLUE,
              NAVY, TEAL, GREEN, OLIVE, YELLOW, ORANGE, RED, BURGUNDY, PINK, PURPLE.
            - Common names: camel/caramel/fawn -> TAN; khaki/sand/stone/oatmeal -> BEIGE; wine/claret/maroon -> BURGUNDY;
              powder/sky/pale blue -> LIGHT_BLUE; crimson/scarlet -> RED; bottle/forest green -> GREEN.
            - "100% cotton", "pure cotton" or "all cotton" -> COTTON minPercentage 100. "cotton" alone -> 50.
              "stretch" -> ELASTANE 1. Several fibres named without percentages ("wool, silk and linen") describe a
              blend: 1 each.
            - "Super 120s" (any Super number) is a wool grade -> WOOL 50.
            - requiredFibers stays empty unless the request names a fibre. Weaves and cloth names (hopsack, flannel,
              tweed, poplin, twill, seersucker) are not fibres.
            - Do not fill weightGsmMin/weightGsmMax from the garment; that is inferred later. Only from stated weights
              or words like "lightweight" (max 260) / "heavy" (min 300).
            - "pattern" or "patterned" without naming one means isPatterned true and patternTypes empty.
            - A garment ("for a jacket") is an inferred hint, not an explicit constraint, unless the user insists.
            - explicitConstraints lists only what the user literally asked for.
            """;

    // The schema goes in the system message, not after the query, so every request starts with the same
    // ~1,500 tokens: Ollama reuses them from its KV cache and hosted providers bill them as cached input.
    private static final BeanOutputConverter<LlmQueryCriteria> CONVERTER = new BeanOutputConverter<>(LlmQueryCriteria.class);
    private static final String SYSTEM_WITH_FORMAT = SYSTEM + "\n" + CONVERTER.getFormat();

    private final ChatClient chatClient;
    private final AiCallGuard guard;

    public LlmQueryParser(ChatClient chatClient, AiCallGuard guard) {
        this.chatClient = chatClient;
        this.guard = guard;
    }

    public record Result(FabricQueryCriteria criteria, Long totalTokens) {
    }

    public Result parse(String query) {
        record Answer(LlmQueryCriteria criteria, ChatResponse response) {
        }
        // Messages are passed as-is: a template renderer would choke on the braces in the JSON schema.
        Answer answer = guard.call("query-parser", () -> {
            ChatResponse response = chatClient.prompt()
                    .messages(new SystemMessage(SYSTEM_WITH_FORMAT), new UserMessage(query))
                    .call()
                    .chatResponse();
            String text = response == null || response.getResult() == null ? null : response.getResult().getOutput().getText();
            if (text == null || text.isBlank()) throw new IllegalStateException("LLM returned no criteria");
            return new Answer(CONVERTER.convert(text), response); // parse inside the guard so bad output is retried
        });
        if (answer.criteria() == null) throw new IllegalStateException("LLM returned no criteria");
        Long tokens = Optional.ofNullable(answer.response().getMetadata().getUsage())
                .map(Usage::getTotalTokens).map(Integer::longValue).orElse(null);
        return new Result(normalise(query, answer.criteria()), tokens);
    }

    /**
     * Validates and normalises model output; also applies garment-based weight inference.
     *
     * <p>The model may only constrain what the request states; code checks its answer against the text.
     * Small local models add constraints nobody asked for ("solid" on "white poplin shirt", a colour on a
     * bare SKU, cotton on "light blue hopsack"), and each of those turns correct results PARTIAL. What the
     * model adds is the interpretation the rules can't do: splitting several colours into ground and
     * pattern, garments ("sports coat"), weight hints ("survive a Scottish winter") and search phrasing.
     * <ul>
     *   <li>Colours: only colours named in the request. With one colour the rules decide ground vs lines.</li>
     *   <li>Patterns and weaves: only ones the request names; "solid" only if it says solid or plain.</li>
     *   <li>Fibres: only ones the request names, with the rule parser's percentages ("wool, silk and linen" is
     *       a blend; "all cotton" is pure).</li>
     *   <li>Weights: a stated weight is parsed in code; unit conversion is not the model's job.</li>
     * </ul>
     */
    static FabricQueryCriteria normalise(String query, LlmQueryCriteria raw) {
        FabricQueryCriteria rules = RuleBasedQueryParser.parse(query);
        String lower = query.toLowerCase(Locale.ROOT);
        Map<Fiber, Integer> fibers = new LinkedHashMap<>();
        if (raw.requiredFibers() != null) {
            for (LlmQueryCriteria.Fiber f : raw.requiredFibers()) {
                enumOf(Fiber.class, f.fiber())
                        .filter(fiber -> lower.contains(fiber.name().toLowerCase(Locale.ROOT))
                                || rules.requiredFibers().stream().anyMatch(r -> r.fiber() == fiber))
                        .ifPresent(fiber -> fibers.put(fiber,
                                f.minPercentage() == null ? 50 : Math.max(1, Math.min(100, f.minPercentage()))));
            }
        }
        for (FiberRequirement r : rules.requiredFibers()) fibers.put(r.fiber(), r.minPercentage());
        List<GarmentType> garments = enums(GarmentType.class, raw.garmentTypes(), s -> enumOf(GarmentType.class, s));

        // Colours: the model only splits the colours the request names into ground and pattern.
        Set<ColorFamily> named = new java.util.LinkedHashSet<>();
        ColorNormalizer.findAll(lower.replace('-', ' ')).forEach(m -> named.add(m.color()));
        List<ColorFamily> base;
        List<ColorFamily> accent;
        if (named.size() <= 1) {
            base = new ArrayList<>(rules.baseColors());
            accent = new ArrayList<>(rules.accentColors());
        } else {
            base = new ArrayList<>(enums(ColorFamily.class, raw.baseColors(), ColorNormalizer::normalize));
            base.retainAll(named);
            accent = new ArrayList<>(enums(ColorFamily.class, raw.accentColors(), ColorNormalizer::normalize));
            accent.retainAll(named);
            accent.removeAll(base);
            for (ColorFamily c : named) { // a named colour the model mapped differently: place it as the rules do
                if (base.contains(c) || accent.contains(c)) continue;
                if (rules.accentColors().contains(c)) accent.add(c);
                else base.add(c);
            }
        }

        List<PatternType> patterns = new ArrayList<>(enums(PatternType.class, raw.patternTypes(), PatternNormalizer::pattern));
        boolean saysSolid = Boolean.FALSE.equals(rules.isPatterned()) || rules.patternTypes().contains(PatternType.SOLID);
        patterns.removeIf(p -> p == PatternType.SOLID ? !saysSolid : p != PatternType.OTHER && !rules.patternTypes().contains(p));
        List<WeaveTexture> weaves = new ArrayList<>(enums(WeaveTexture.class, raw.weaves(), PatternNormalizer::weave));
        weaves.retainAll(rules.weaves());

        Set<Constraint> explicit = EnumSet.noneOf(Constraint.class);
        if (raw.explicitConstraints() != null) {
            raw.explicitConstraints().forEach(c -> enumOf(Constraint.class, c).ifPresent(explicit::add));
        }
        IntRange weight = null;
        if (rules.explicitConstraints().contains(Constraint.WEIGHT)) {
            weight = rules.weightGsmRange(); // "9 oz", "280-320 gsm": unit conversion is not the model's job
            explicit.add(Constraint.WEIGHT);
        } else if (raw.weightGsmMin() != null || raw.weightGsmMax() != null) {
            weight = new IntRange(raw.weightGsmMin(), raw.weightGsmMax());
        } else if (!garments.isEmpty()) {
            weight = garments.getFirst().gsmRange();
            for (GarmentType g : garments) weight = weight.union(g.gsmRange());
            explicit.remove(Constraint.WEIGHT);
        }
        Boolean patterned = raw.isPatterned();
        if (Boolean.FALSE.equals(patterned) && !saysSolid) patterned = null;
        // Nobody asks for "other": the model uses it for a generic "with a pattern", which means any pattern.
        if (patterns.remove(PatternType.OTHER)) patterned = true;
        if (patterned == null && (!accent.isEmpty() || patterns.stream().anyMatch(PatternType::isPatterned))) patterned = true;
        if (Boolean.TRUE.equals(patterned)) patterns.remove(PatternType.SOLID);

        // Keep explicit flags consistent with what was actually extracted. What survived the checks above is
        // stated in the request, so it is explicit.
        if (fibers.isEmpty()) explicit.remove(Constraint.FIBERS); else explicit.add(Constraint.FIBERS);
        if (base.isEmpty()) explicit.remove(Constraint.BASE_COLOR); else explicit.add(Constraint.BASE_COLOR);
        if (accent.isEmpty()) explicit.remove(Constraint.ACCENT_COLOR); else explicit.add(Constraint.ACCENT_COLOR);
        if (patterns.isEmpty() && patterned == null) explicit.remove(Constraint.PATTERN);
        if (weaves.isEmpty()) explicit.remove(Constraint.WEAVE); else explicit.add(Constraint.WEAVE);
        if (garments.isEmpty()) explicit.remove(Constraint.GARMENT);

        List<FiberRequirement> required = fibers.entrySet().stream()
                .map(e -> new FiberRequirement(e.getKey(), e.getValue())).toList();
        String semantic = raw.semanticTextQuery() == null || raw.semanticTextQuery().isBlank() ? query : raw.semanticTextQuery();
        String visual = raw.visualQuery() == null || raw.visualQuery().isBlank() ? null : raw.visualQuery();
        return new FabricQueryCriteria(required, weight, garments, base, accent, patterns, patterned, weaves,
                semantic, visual, explicit);
    }

    private static <E extends Enum<E>> List<E> enums(Class<E> type, List<String> values, Function<String, Optional<E>> mapper) {
        if (values == null) return List.of();
        return values.stream().map(mapper).flatMap(Optional::stream).distinct().toList();
    }

    private static <E extends Enum<E>> Optional<E> enumOf(Class<E> type, String value) {
        if (value == null) return Optional.empty();
        try {
            return Optional.of(Enum.valueOf(type, value.trim().toUpperCase(Locale.ROOT).replace(' ', '_').replace('-', '_')));
        } catch (IllegalArgumentException e) {
            return Optional.empty();
        }
    }
}
