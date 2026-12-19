package com.fabricassistant.normalize;

import java.util.Locale;
import java.util.Optional;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Normalises raw weight strings to g/m² and g per linear metre (FR-2.1).
 * Supports "280 gsm", "280 g/m2", "280 gr/ml" (per linear metre), "9 oz" (oz/yd²) and "290 g/mt".
 */
public final class WeightParser {

    /** Standard tailoring cloth width used when a mill quotes g/lm without a width. */
    public static final int DEFAULT_WIDTH_CM = 150;
    private static final double OZ_PER_SQ_YARD_TO_GSM = 33.906;
    private static final double OZ_PER_LINEAR_YARD_TO_GLM = 31.0;

    private static final Pattern NUMBER_UNIT = Pattern.compile(
            "(\\d{1,4}(?:[.,]\\d+)?)\\s*(gsm|g\\s*/\\s*m\\s*[2²q]|g\\s*/\\s*sqm|gr?\\s*/\\s*m\\s*l|gr?\\s*/\\s*lm|gr?\\s*/\\s*mt?l?|gr?\\s*/\\s*metre|gr?\\s*/\\s*meter|gr?|g|oz(?:\\s*/\\s*yd\\s*[2²])?|oz\\s*/\\s*yd|ozs?)(?![a-z0-9])",
            Pattern.CASE_INSENSITIVE);

    public record Weight(Integer gsm, Integer glm) {
    }

    private WeightParser() {
    }

    public static Weight parse(String raw, Integer widthCm) {
        if (raw == null || raw.isBlank()) return new Weight(null, null);
        Matcher m = NUMBER_UNIT.matcher(raw.toLowerCase(Locale.ROOT));
        if (!m.find()) {
            try {
                // Bare number: assume g/m² (most portals).
                int v = (int) Math.round(Double.parseDouble(raw.trim().replace(',', '.')));
                return new Weight(v, toGlm(v, widthCm));
            } catch (NumberFormatException e) {
                return new Weight(null, null);
            }
        }
        double value = Double.parseDouble(m.group(1).replace(',', '.'));
        String unit = m.group(2).replaceAll("\\s+", "");
        int width = widthCm == null || widthCm <= 0 ? DEFAULT_WIDTH_CM : widthCm;

        if (unit.startsWith("oz")) {
            if (unit.equals("oz/yd")) {
                int glm = (int) Math.round(value * OZ_PER_LINEAR_YARD_TO_GLM);
                return new Weight((int) Math.round(glm * 100.0 / width), glm);
            }
            int gsm = (int) Math.round(value * OZ_PER_SQ_YARD_TO_GSM);
            return new Weight(gsm, toGlm(gsm, widthCm));
        }
        boolean perLinear = unit.matches("gr?/(ml|lm|mt|mtl|m|metre|meter)");
        if (perLinear) {
            int glm = (int) Math.round(value);
            return new Weight((int) Math.round(glm * 100.0 / width), glm);
        }
        int gsm = (int) Math.round(value);
        return new Weight(gsm, toGlm(gsm, widthCm));
    }

    private static Integer toGlm(int gsm, Integer widthCm) {
        return widthCm == null || widthCm <= 0 ? null : (int) Math.round(gsm * widthCm / 100.0);
    }

    public static Optional<Integer> parseWidthCm(String raw) {
        if (raw == null || raw.isBlank()) return Optional.empty();
        Matcher m = Pattern.compile("(\\d{2,3})").matcher(raw);
        return m.find() ? Optional.of(Integer.parseInt(m.group(1))) : Optional.empty();
    }
}
