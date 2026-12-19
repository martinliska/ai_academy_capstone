package com.fabricassistant.normalize;

import com.fabricassistant.domain.Composition;
import com.fabricassistant.domain.Fiber;
import com.fabricassistant.domain.FiberShare;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Parses raw mill composition strings ("100% CO", "98% cotone 2% EA", "Super 130s Wool",
 * "WO 70 / SE 30") into a normalised breakdown that sums to 100 (FR-2.1).
 */
public final class CompositionParser {

    private static final Map<String, Fiber> ALIASES = new LinkedHashMap<>();

    static {
        alias(Fiber.COTTON, "cotton", "co", "cot", "cotone", "coton", "baumwolle", "bw", "algodon", "algodón");
        alias(Fiber.WOOL, "wool", "wo", "wv", "lana", "laine", "wolle", "virgin wool", "merino", "merino wool", "new wool", "lana vergine");
        alias(Fiber.LINEN, "linen", "li", "lino", "lin", "leinen", "flax");
        alias(Fiber.SILK, "silk", "se", "sk", "seta", "soie", "seide");
        alias(Fiber.CASHMERE, "cashmere", "ws", "cs", "kashmir", "cachemire", "kaschmir");
        alias(Fiber.MOHAIR, "mohair", "wm", "mo");
        alias(Fiber.ALPACA, "alpaca", "wp");
        alias(Fiber.ELASTANE, "elastane", "ea", "el", "spandex", "lycra", "elastan", "elastam");
        alias(Fiber.POLYESTER, "polyester", "pes", "pl", "pe", "poliestere");
        alias(Fiber.POLYAMIDE, "polyamide", "pa", "nylon", "poliammide");
        alias(Fiber.VISCOSE, "viscose", "cv", "vi", "rayon", "viscosa");
        alias(Fiber.CUPRO, "cupro", "cup", "bemberg");
        alias(Fiber.MODAL, "modal", "cmd", "md");
    }

    private static void alias(Fiber fiber, String... names) {
        for (String n : names) ALIASES.put(n, fiber);
    }

    // Longest aliases first so "virgin wool" wins over "wool".
    private static final String FIBER_ALT = ALIASES.keySet().stream()
            .sorted((a, b) -> b.length() - a.length())
            .map(Pattern::quote)
            .reduce((a, b) -> a + "|" + b).orElseThrow();

    private static final Pattern PCT_THEN_FIBER = Pattern.compile(
            "(\\d{1,3}(?:[.,]\\d+)?)\\s*%?\\s*(" + FIBER_ALT + ")\\b", Pattern.CASE_INSENSITIVE);
    private static final Pattern FIBER_THEN_PCT = Pattern.compile(
            "\\b(" + FIBER_ALT + ")\\s*:?\\s*(\\d{1,3}(?:[.,]\\d+)?)\\s*%?", Pattern.CASE_INSENSITIVE);
    private static final Pattern BARE_FIBER = Pattern.compile("\\b(" + FIBER_ALT + ")\\b", Pattern.CASE_INSENSITIVE);
    private static final Pattern SUPER_S = Pattern.compile("super\\s*(\\d{2,3})\\s*'?s", Pattern.CASE_INSENSITIVE);

    private CompositionParser() {
    }

    public static Composition parse(String raw) {
        if (raw == null || raw.isBlank()) return new Composition(List.of());
        String text = raw.toLowerCase(Locale.ROOT).replace('–', '-');

        Map<Fiber, BigDecimal> shares = collect(PCT_THEN_FIBER, text, 1, 2);
        if (shares.isEmpty()) shares = collect(FIBER_THEN_PCT, text, 2, 1);

        if (shares.isEmpty()) {
            // No percentages: a single named fibre (or a "Super 1xx's" grade, which implies wool) is 100%.
            List<Fiber> named = new ArrayList<>();
            Matcher m = BARE_FIBER.matcher(text);
            while (m.find()) {
                Fiber f = ALIASES.get(m.group(1).toLowerCase(Locale.ROOT));
                if (!named.contains(f)) named.add(f);
            }
            if (named.isEmpty() && SUPER_S.matcher(text).find()) named.add(Fiber.WOOL);
            if (named.size() == 1) shares.put(named.getFirst(), BigDecimal.valueOf(100));
        }
        return new Composition(normalise(shares));
    }

    /** The "Super 1xx's" wool grade, if present. */
    public static Optional<Integer> superNumber(String raw) {
        if (raw == null) return Optional.empty();
        Matcher m = SUPER_S.matcher(raw);
        return m.find() ? Optional.of(Integer.parseInt(m.group(1))) : Optional.empty();
    }

    private static Map<Fiber, BigDecimal> collect(Pattern p, String text, int pctGroup, int fiberGroup) {
        Map<Fiber, BigDecimal> out = new LinkedHashMap<>();
        Matcher m = p.matcher(text);
        while (m.find()) {
            Fiber f = ALIASES.get(m.group(fiberGroup).toLowerCase(Locale.ROOT));
            BigDecimal pct = new BigDecimal(m.group(pctGroup).replace(',', '.'));
            if (f == null || pct.signum() <= 0 || pct.compareTo(BigDecimal.valueOf(100)) > 0) continue;
            out.merge(f, pct, BigDecimal::add);
        }
        return out;
    }

    /** Rescales so shares sum to exactly 100 (mill data is sometimes off by rounding). */
    private static List<FiberShare> normalise(Map<Fiber, BigDecimal> shares) {
        BigDecimal total = shares.values().stream().reduce(BigDecimal.ZERO, BigDecimal::add);
        if (total.signum() == 0) return List.of();
        List<FiberShare> out = new ArrayList<>();
        BigDecimal hundred = BigDecimal.valueOf(100);
        BigDecimal running = BigDecimal.ZERO;
        List<Map.Entry<Fiber, BigDecimal>> entries = shares.entrySet().stream()
                .sorted((a, b) -> b.getValue().compareTo(a.getValue())).toList();
        for (int i = 0; i < entries.size(); i++) {
            var e = entries.get(i);
            BigDecimal pct = i == entries.size() - 1
                    ? hundred.subtract(running)
                    : e.getValue().multiply(hundred).divide(total, 2, RoundingMode.HALF_UP);
            running = running.add(pct);
            out.add(new FiberShare(e.getKey(), pct.stripTrailingZeros()));
        }
        return out;
    }

    /** Resolves a single fibre word/code, e.g. for query parsing. */
    public static Optional<Fiber> fiberOf(String token) {
        return Optional.ofNullable(ALIASES.get(token.toLowerCase(Locale.ROOT).trim()));
    }

    public static Pattern fiberWordPattern() {
        return BARE_FIBER;
    }
}
