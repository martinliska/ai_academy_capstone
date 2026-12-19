package com.fabricassistant.search;

import com.fabricassistant.domain.Fiber;
import com.fabricassistant.domain.FiberShare;
import com.fabricassistant.query.FiberRequirement;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.namedparam.MapSqlParameterSource;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.stereotype.Repository;
import org.springframework.transaction.annotation.Transactional;

import java.sql.Array;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collection;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * Multi-signal retrieval in one PostgreSQL round trip (FR-4.1): every signal (lexical, text vector,
 * image vector, attribute match) is computed over the same filtered candidate set, each capped at
 * the candidate pool, and returned with its rank for fusion in {@link SearchService}.
 */
@Repository
public class HybridSearchRepository {

    private final NamedParameterJdbcTemplate jdbc;
    private final JdbcTemplate plain;

    public HybridSearchRepository(NamedParameterJdbcTemplate jdbc, JdbcTemplate plain) {
        this.jdbc = jdbc;
        this.plain = plain;
    }

    public record Query(SearchFilter filter, String tsQuery, float[] textVector, float[] imageVector,
                        List<String> skuTokens, int pool) {
    }

    @Transactional(readOnly = true)
    public List<RankedCandidate> rank(Query q) {
        // Keep HNSW scans going until enough rows pass the WHERE filters (pgvector >= 0.8).
        plain.execute("SET LOCAL hnsw.iterative_scan = relaxed_order");
        plain.execute("SET LOCAL hnsw.ef_search = " + Math.max(40, Math.min(1000, q.pool())));

        MapSqlParameterSource p = new MapSqlParameterSource();
        String where = where(q.filter(), p);
        String attr = attributeScoreExpr(q.filter().boosts(), p);
        p.addValue("pool", q.pool());

        List<String> ctes = new ArrayList<>();
        List<String> unions = new ArrayList<>();
        String from = "FROM fabrics f JOIN catalogues c ON c.id = f.catalogue_id JOIN mills m ON m.id = c.mill_id ";

        if (q.tsQuery() != null) {
            p.addValue("tsq", q.tsQuery());
            ctes.add("lex AS (SELECT f.id, ts_rank_cd(f.search_tsv, tq.q, 32) AS score " + from
                    + ", (SELECT to_tsquery('english', :tsq) || to_tsquery('simple', :tsq) AS q) tq "
                    + "WHERE " + where + " AND f.search_tsv @@ tq.q ORDER BY score DESC, f.id LIMIT :pool)");
            unions.add("SELECT id FROM lex");
        }
        if (q.textVector() != null) {
            p.addValue("tvec", VectorSql.literal(q.textVector()));
            ctes.add("tvec AS (SELECT f.id, f.text_embedding <=> CAST(:tvec AS vector) AS dist " + from
                    + "WHERE " + where + " AND f.text_embedding IS NOT NULL ORDER BY dist LIMIT :pool)");
            unions.add("SELECT id FROM tvec");
        }
        if (q.imageVector() != null) {
            p.addValue("ivec", VectorSql.literal(q.imageVector()));
            ctes.add("ivec AS (SELECT f.id, f.image_embedding <=> CAST(:ivec AS vector) AS dist " + from
                    + "WHERE " + where + " AND f.image_embedding IS NOT NULL ORDER BY dist LIMIT :pool)");
            unions.add("SELECT id FROM ivec");
        }
        // Attribute signal: also guarantees that filtered-only queries return something.
        ctes.add("attr AS (SELECT f.id FROM fabrics f JOIN catalogues c ON c.id = f.catalogue_id JOIN mills m ON m.id = c.mill_id "
                + "WHERE " + where + " ORDER BY " + attr + " DESC, f.id LIMIT :pool)");
        unions.add("SELECT id FROM attr");
        boolean skus = q.skuTokens() != null && !q.skuTokens().isEmpty();
        if (skus) {
            // Exact SKU lookups bypass the tier filters: a typed code is the strongest possible signal.
            p.addValue("skus", q.skuTokens().toArray(String[]::new));
            ctes.add("sku AS (SELECT f.id FROM fabrics f WHERE f.active AND lower(f.sku_code) = ANY(:skus))");
            unions.add("SELECT id FROM sku");
        }
        ctes.add("ids AS (" + String.join(" UNION ", unions) + ")");

        StringBuilder sql = new StringBuilder("WITH ").append(String.join(",\n", ctes)).append("\nSELECT ids.id, ")
                .append(q.tsQuery() != null ? "l.rnk AS lex_rank, l.score AS lex_score, " : "NULL::int AS lex_rank, NULL::float8 AS lex_score, ")
                .append(q.textVector() != null ? "t.rnk AS t_rank, 1 - t.dist AS t_score, " : "NULL::int AS t_rank, NULL::float8 AS t_score, ")
                .append(q.imageVector() != null ? "i.rnk AS i_rank, 1 - i.dist AS i_score, " : "NULL::int AS i_rank, NULL::float8 AS i_score, ")
                .append(attr).append(" AS attr_score, ")
                .append(skus ? "lower(f.sku_code) = ANY(:skus)" : "FALSE").append(" AS sku_hit\nFROM ids JOIN fabrics f ON f.id = ids.id\n");
        if (q.tsQuery() != null) sql.append("LEFT JOIN (SELECT id, score, row_number() OVER (ORDER BY score DESC, id) AS rnk FROM lex) l ON l.id = ids.id\n");
        if (q.textVector() != null) sql.append("LEFT JOIN (SELECT id, dist, row_number() OVER (ORDER BY dist, id) AS rnk FROM tvec) t ON t.id = ids.id\n");
        if (q.imageVector() != null) sql.append("LEFT JOIN (SELECT id, dist, row_number() OVER (ORDER BY dist, id) AS rnk FROM ivec) i ON i.id = ids.id\n");

        return jdbc.query(sql.toString(), p, (rs, i) -> new RankedCandidate(
                rs.getLong("id"),
                intOrNull(rs, "lex_rank"), doubleOrNull(rs, "lex_score"),
                intOrNull(rs, "t_rank"), doubleOrNull(rs, "t_score"),
                intOrNull(rs, "i_rank"), doubleOrNull(rs, "i_score"),
                rs.getDouble("attr_score"),
                rs.getBoolean("sku_hit")));
    }

    static String where(SearchFilter f, MapSqlParameterSource p) {
        List<String> w = new ArrayList<>();
        w.add("f.active");
        if (!f.millCodes().isEmpty()) {
            w.add("m.code = ANY(:mills)");
            p.addValue("mills", f.millCodes().toArray(String[]::new));
        }
        for (int i = 0; i < f.fibers().size(); i++) {
            FiberRequirement r = f.fibers().get(i);
            w.add("EXISTS (SELECT 1 FROM fabric_compositions fc WHERE fc.fabric_id = f.id AND fc.fiber_code = :fiber" + i
                    + " AND fc.percentage >= :fiberPct" + i + ")");
            p.addValue("fiber" + i, r.fiber().name());
            p.addValue("fiberPct" + i, r.minPercentage());
        }
        if (f.weightGsm() != null) {
            if (f.weightGsm().min() != null) {
                w.add("(f.weight_gsm IS NULL OR f.weight_gsm >= :gsmMin)");
                p.addValue("gsmMin", f.weightGsm().min());
            }
            if (f.weightGsm().max() != null) {
                w.add("(f.weight_gsm IS NULL OR f.weight_gsm <= :gsmMax)");
                p.addValue("gsmMax", f.weightGsm().max());
            }
        }
        if (!f.baseColors().isEmpty()) {
            w.add("f.base_color = ANY(:baseColors)");
            p.addValue("baseColors", names(f.baseColors()));
        }
        if (!f.accentColorsAll().isEmpty()) {
            w.add("f.accent_colors @> CAST(:accentAll AS text[])");
            p.addValue("accentAll", names(f.accentColorsAll()));
        }
        if (!f.patternTypes().isEmpty()) {
            w.add("f.pattern_type = ANY(:patterns)");
            p.addValue("patterns", names(f.patternTypes()));
        } else if (f.patterned() != null) {
            w.add(f.patterned() ? "f.is_patterned IS TRUE" : "f.is_patterned IS FALSE");
        }
        if (!f.weaves().isEmpty()) {
            w.add("f.weave_texture = ANY(:weaves)");
            p.addValue("weaves", names(f.weaves()));
        }
        return String.join(" AND ", w);
    }

    /** Weighted share of matched attribute preferences, in [0, 1]. */
    static String attributeScoreExpr(SearchFilter.Boosts b, MapSqlParameterSource p) {
        List<String> terms = new ArrayList<>();
        double total = 0;
        if (!b.baseColors().isEmpty()) {
            terms.add("0.35 * (f.base_color = ANY(:bBase))::int");
            p.addValue("bBase", names(b.baseColors()));
            total += 0.35;
        }
        if (!b.accentColors().isEmpty()) {
            terms.add("0.30 * (SELECT count(*) FROM unnest(f.accent_colors) a WHERE a = ANY(:bAccent))::float8 / " + b.accentColors().size());
            p.addValue("bAccent", names(b.accentColors()));
            total += 0.30;
        }
        if (!b.patternTypes().isEmpty()) {
            terms.add("0.20 * (f.pattern_type = ANY(:bPattern))::int");
            p.addValue("bPattern", names(b.patternTypes()));
            total += 0.20;
        } else if (b.patterned() != null) {
            terms.add("0.20 * (f.is_patterned IS " + (b.patterned() ? "TRUE" : "FALSE") + ")::int");
            total += 0.20;
        }
        if (!b.garments().isEmpty()) {
            terms.add("0.10 * (f.garment_types && CAST(:bGarments AS text[]))::int");
            p.addValue("bGarments", names(b.garments()));
            total += 0.10;
        }
        if (!b.weaves().isEmpty()) {
            terms.add("0.05 * (f.weave_texture = ANY(:bWeaves))::int");
            p.addValue("bWeaves", names(b.weaves()));
            total += 0.05;
        }
        if (terms.isEmpty()) return "0.0::float8";
        return "(coalesce(" + String.join(", 0) + coalesce(", terms) + ", 0)) / " + total;
    }

    public record StoredVectors(float[] text, float[] image) {
    }

    /** The stored embeddings of an active fabric, for "more like this" searches. */
    public java.util.Optional<StoredVectors> vectors(long fabricId) {
        return jdbc.query("SELECT text_embedding::text, image_embedding::text FROM fabrics WHERE id = :id AND active",
                new MapSqlParameterSource("id", fabricId),
                (rs, i) -> new StoredVectors(VectorSql.parse(rs.getString(1)), VectorSql.parse(rs.getString(2))))
                .stream().findFirst();
    }

    @Transactional(readOnly = true)
    public Map<Long, FabricRow> load(Collection<Long> ids) {
        if (ids.isEmpty()) return Map.of();
        MapSqlParameterSource p = new MapSqlParameterSource("ids", ids.toArray(Long[]::new));
        Map<Long, List<FiberShare>> compositions = new HashMap<>();
        jdbc.query("SELECT fabric_id, fiber_code, percentage FROM fabric_compositions WHERE fabric_id = ANY(:ids) "
                + "ORDER BY fabric_id, percentage DESC", p, rs -> {
            compositions.computeIfAbsent(rs.getLong(1), k -> new ArrayList<>())
                    .add(new FiberShare(Fiber.valueOf(rs.getString(2)), rs.getBigDecimal(3)));
        });
        Map<Long, FabricRow> out = new HashMap<>();
        jdbc.query("""
                SELECT f.*, m.code AS mill_code, m.name AS mill_name, c.name AS catalogue_name
                FROM fabrics f JOIN catalogues c ON c.id = f.catalogue_id JOIN mills m ON m.id = c.mill_id
                WHERE f.id = ANY(:ids)""", p, rs -> {
            long id = rs.getLong("id");
            out.put(id, new FabricRow(id, rs.getString("mill_code"), rs.getString("mill_name"),
                    rs.getString("catalogue_name"), rs.getString("sku_code"), rs.getString("source_url"),
                    rs.getString("cropped_image_path"), rs.getString("composition_text"),
                    compositions.getOrDefault(id, List.of()),
                    intOrNull(rs, "weight_gsm"), intOrNull(rs, "width_cm"),
                    strings(rs.getArray("garment_types")), rs.getString("base_color"), rs.getString("base_color_label"),
                    strings(rs.getArray("accent_colors")), rs.getString("pattern_type"),
                    (Boolean) rs.getObject("is_patterned"), rs.getString("weave_texture"), rs.getString("visual_summary")));
        });
        return out;
    }

    private static String[] names(Collection<? extends Enum<?>> values) {
        return values.stream().map(Enum::name).toArray(String[]::new);
    }

    private static List<String> strings(Array a) throws SQLException {
        return a == null ? List.of() : Arrays.asList((String[]) a.getArray());
    }

    private static Integer intOrNull(ResultSet rs, String col) throws SQLException {
        int v = rs.getInt(col);
        return rs.wasNull() ? null : v;
    }

    private static Double doubleOrNull(ResultSet rs, String col) throws SQLException {
        double v = rs.getDouble(col);
        return rs.wasNull() ? null : v;
    }
}
