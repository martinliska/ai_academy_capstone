package com.fabricassistant.search;

/** pgvector text literal helpers; vectors are bound as text and cast with {@code CAST(? AS vector)}. */
public final class VectorSql {

    private VectorSql() {
    }

    public static String literal(float[] v) {
        if (v == null) return null;
        StringBuilder sb = new StringBuilder(v.length * 10).append('[');
        for (int i = 0; i < v.length; i++) {
            if (i > 0) sb.append(',');
            sb.append(v[i]);
        }
        return sb.append(']').toString();
    }

    /** Parses pgvector's text form "[0.1,0.2,...]"; null stays null. */
    public static float[] parse(String text) {
        if (text == null) return null;
        String body = text.trim();
        body = body.substring(1, body.length() - 1);
        if (body.isBlank()) return new float[0];
        String[] parts = body.split(",");
        float[] v = new float[parts.length];
        for (int i = 0; i < parts.length; i++) v[i] = Float.parseFloat(parts[i].trim());
        return v;
    }
}
