package com.fabricassistant.normalize;

import com.fabricassistant.domain.Composition;
import com.fabricassistant.domain.Fiber;
import com.fabricassistant.domain.GarmentType;
import com.fabricassistant.domain.WeaveTexture;

import java.math.BigDecimal;
import java.util.EnumSet;
import java.util.Locale;
import java.util.Set;

/** Suggests garment categories from weight, composition, weave and mill hints (FR-2.1). */
public final class GarmentInference {

    private GarmentInference() {
    }

    public static Set<GarmentType> infer(Integer gsm, Composition composition, WeaveTexture weave, String millHints) {
        Set<GarmentType> out = EnumSet.noneOf(GarmentType.class);
        String hints = millHints == null ? "" : millHints.toLowerCase(Locale.ROOT);
        if (hints.contains("shirt")) out.add(GarmentType.SHIRTING);
        if (hints.contains("jacket") || hints.contains("blazer")) out.add(GarmentType.JACKET);
        if (hints.contains("suit")) out.add(GarmentType.SUITING);
        if (hints.contains("trouser") || hints.contains("pant")) out.add(GarmentType.TROUSERS);
        if (hints.contains("coat")) out.add(GarmentType.OVERCOAT);
        if (hints.contains("lining")) out.add(GarmentType.LINING);

        if (gsm != null) {
            boolean liningFibre = composition != null && (composition.percentageOf(Fiber.CUPRO)
                    .add(composition.percentageOf(Fiber.VISCOSE)).compareTo(BigDecimal.valueOf(50)) >= 0);
            for (GarmentType g : GarmentType.values()) {
                if (!g.suits(gsm)) continue;
                if (g == GarmentType.LINING && !liningFibre) continue;
                if (g == GarmentType.SHIRTING && liningFibre) continue;
                out.add(g);
            }
            // Heavy tweeds/flannels make good jackets even above the suiting range.
            if (weave == WeaveTexture.TWEED && gsm >= 300) out.add(GarmentType.JACKET);
        }
        return out;
    }
}
