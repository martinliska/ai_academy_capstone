package com.fabricassistant.search;

import com.fabricassistant.domain.Fiber;
import com.fabricassistant.domain.FiberShare;
import com.fabricassistant.domain.MatchType;
import com.fabricassistant.query.FabricQueryCriteria;
import com.fabricassistant.query.RuleBasedQueryParser;
import org.junit.jupiter.api.Test;

import java.math.BigDecimal;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

class ConstraintVerifierTest {

    private final FabricQueryCriteria spec = RuleBasedQueryParser.parse("light blue with red pattern 100% cotton for a jacket");

    private static FabricRow row(List<FiberShare> comp, String compText, Integer gsm, String base, List<String> accents,
                                 String pattern) {
        return new FabricRow(1, "M", "Mill", "Cat", "SKU-1", null, "cropped/x.png", compText, comp, gsm, 150,
                List.of("JACKET"), base, null, accents, pattern, pattern == null ? null : !pattern.equals("SOLID"), null, null);
    }

    private static List<FiberShare> cotton(int pct) {
        return pct == 100 ? List.of(new FiberShare(Fiber.COTTON, BigDecimal.valueOf(100)))
                : List.of(new FiberShare(Fiber.COTTON, BigDecimal.valueOf(pct)), new FiberShare(Fiber.ELASTANE, BigDecimal.valueOf(100 - pct)));
    }

    @Test
    void exactMatch() {
        Verification v = ConstraintVerifier.verify(row(cotton(100), "100% Cotton", 265, "LIGHT_BLUE", List.of("RED"), "WINDOWPANE"), spec);
        assertThat(v.matchType()).isEqualTo(MatchType.EXACT);
        assertThat(v.badge()).isEqualTo("Exact match: 100% Cotton, 265 GSM, Light blue / Red Windowpane");
        assertThat(v.matchReasons()).contains("100% Cotton", "265 GSM suitable for a jacket", "Light blue ground", "Red accents", "Windowpane");
        assertThat(v.caveats()).isEmpty();
    }

    @Test
    void nearMatchExplainsEveryDeviation() {
        Verification v = ConstraintVerifier.verify(row(cotton(98), "98% Cotton / 2% Elastane", 210, "LIGHT_BLUE", List.of("RED"), "STRIPE"), spec);
        assertThat(v.matchType()).isEqualTo(MatchType.PARTIAL);
        assertThat(v.badge()).startsWith("Near match: 98% Cotton / 2% Elastane, 210 GSM");
        assertThat(v.caveats()).containsExactly(
                "98% Cotton / 2% Elastane (asked for 100% cotton)",
                "Weight 210 GSM (lighter than typical weight for a jacket, 220–380 GSM)");
    }

    @Test
    void missingWeightIsACaveatNotAFailure() {
        Verification v = ConstraintVerifier.verify(row(cotton(100), "100% Cotton", null, "LIGHT_BLUE", List.of("RED", "WHITE"), "CHECK"), spec);
        assertThat(v.matchType()).isEqualTo(MatchType.EXACT);
        assertThat(v.caveats()).containsExactly("Weight not published by the mill");
    }

    @Test
    void wrongAccentIsPartial() {
        Verification v = ConstraintVerifier.verify(row(cotton(100), "100% Cotton", 250, "LIGHT_BLUE", List.of("NAVY"), "CHECK"), spec);
        assertThat(v.matchType()).isEqualTo(MatchType.PARTIAL);
        assertThat(v.caveats()).containsExactly("No red in the pattern (has navy)");
    }
}
