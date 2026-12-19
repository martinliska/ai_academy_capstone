package com.fabricassistant.ingest;

import com.fabricassistant.domain.FiberShare;
import com.fabricassistant.search.VectorSql;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;
import org.springframework.transaction.annotation.Transactional;

import java.sql.Array;
import java.util.Collection;
import java.util.Optional;

@Repository
public class FabricWriteRepository {

    private final JdbcClient jdbc;
    private final org.springframework.jdbc.core.JdbcTemplate template;

    public FabricWriteRepository(JdbcClient jdbc, org.springframework.jdbc.core.JdbcTemplate template) {
        this.jdbc = jdbc;
        this.template = template;
    }

    public record ExistingState(long id, String contentHash, String embeddingVersion, String imageEmbeddingVersion,
                                String enrichmentVersion) {
    }

    public Optional<ExistingState> find(long catalogueId, String sku) {
        return jdbc.sql("SELECT id, content_hash, embedding_version, image_embedding_version, enrichment_version FROM fabrics "
                        + "WHERE catalogue_id = :c AND sku_code = :s")
                .param("c", catalogueId).param("s", sku)
                .query((rs, i) -> new ExistingState(rs.getLong(1), rs.getString(2), rs.getString(3), rs.getString(4), rs.getString(5)))
                .optional();
    }

    /** Idempotent upsert keyed on (catalogue_id, sku_code) (FR-1.2). Returns true when a row was inserted. */
    @Transactional
    public boolean upsert(long catalogueId, String millName, String catalogueName, FabricRecord f,
                          String enrichmentVersion) {
        record Result(long id, boolean inserted) {
        }
        Result r = jdbc.sql("""
                        INSERT INTO fabrics (catalogue_id, sku_code, source_url, raw_image_path, cropped_image_path, content_hash,
                            composition_text, weight_gsm, weight_glm, width_cm, garment_types,
                            base_color, base_color_label, accent_colors, pattern_type, is_patterned, weave_texture,
                            raw_description, visual_summary, search_tsv,
                            text_embedding, image_embedding, embedding_version, image_embedding_version, enrichment_version, active, updated_at)
                        VALUES (:catalogue, :sku, :sourceUrl, :rawImage, :croppedImage, :hash,
                            :compositionText, :gsm, :glm, :width, :garments,
                            :baseColor, :baseColorLabel, :accents, :pattern, :patterned, :weave,
                            :description, :summary,
                            setweight(to_tsvector('simple', :sku || ' ' || regexp_replace(:sku, '[^A-Za-z0-9]+', ' ', 'g') || ' '
                                || regexp_replace(:sku, '[^A-Za-z0-9]+', '', 'g') || ' ' || :millName || ' ' || :catalogueName), 'A')
                              || setweight(to_tsvector('english', :attributes), 'B')
                              || setweight(to_tsvector('english', coalesce(:description, '') || ' ' || coalesce(:summary, '')), 'C'),
                            CAST(:textEmbedding AS vector), CAST(:imageEmbedding AS vector), :embeddingVersion, :imageEmbeddingVersion,
                            :enrichmentVersion, TRUE, NOW())
                        ON CONFLICT (catalogue_id, sku_code) DO UPDATE SET
                            source_url = EXCLUDED.source_url, raw_image_path = EXCLUDED.raw_image_path,
                            cropped_image_path = EXCLUDED.cropped_image_path, content_hash = EXCLUDED.content_hash,
                            composition_text = EXCLUDED.composition_text, weight_gsm = EXCLUDED.weight_gsm,
                            weight_glm = EXCLUDED.weight_glm, width_cm = EXCLUDED.width_cm, garment_types = EXCLUDED.garment_types,
                            base_color = EXCLUDED.base_color, base_color_label = EXCLUDED.base_color_label,
                            accent_colors = EXCLUDED.accent_colors, pattern_type = EXCLUDED.pattern_type,
                            is_patterned = EXCLUDED.is_patterned, weave_texture = EXCLUDED.weave_texture,
                            raw_description = EXCLUDED.raw_description, visual_summary = EXCLUDED.visual_summary,
                            search_tsv = EXCLUDED.search_tsv, text_embedding = EXCLUDED.text_embedding,
                            image_embedding = EXCLUDED.image_embedding, embedding_version = EXCLUDED.embedding_version,
                            image_embedding_version = EXCLUDED.image_embedding_version,
                            enrichment_version = EXCLUDED.enrichment_version, active = TRUE, updated_at = NOW()
                        RETURNING id, (xmax = 0) AS inserted""")
                .param("catalogue", catalogueId)
                .param("sku", f.skuCode())
                .param("sourceUrl", f.sourceUrl())
                .param("rawImage", f.rawImagePath())
                .param("croppedImage", f.croppedImagePath())
                .param("hash", f.contentHash())
                .param("compositionText", f.compositionText())
                .param("gsm", f.weightGsm())
                .param("glm", f.weightGlm())
                .param("width", f.widthCm())
                .param("garments", textArray(CanonicalText.sorted(f.garmentTypes()).stream().map(Enum::name).toList()))
                .param("baseColor", f.baseColor() == null ? null : f.baseColor().name())
                .param("baseColorLabel", f.baseColorLabel())
                .param("accents", textArray(f.accentColors().stream().map(Enum::name).toList()))
                .param("pattern", f.patternType() == null ? null : f.patternType().name())
                .param("patterned", f.isPatterned())
                .param("weave", f.weaveTexture() == null ? null : f.weaveTexture().name())
                .param("description", f.rawDescription())
                .param("summary", f.visualSummary())
                .param("millName", millName)
                .param("catalogueName", catalogueName)
                .param("attributes", CanonicalText.tsAttributes(f))
                .param("textEmbedding", VectorSql.literal(f.textEmbedding()))
                .param("imageEmbedding", VectorSql.literal(f.imageEmbedding()))
                .param("embeddingVersion", f.embeddingVersion())
                .param("imageEmbeddingVersion", f.imageEmbeddingVersion())
                .param("enrichmentVersion", enrichmentVersion)
                .query((rs, i) -> new Result(rs.getLong(1), rs.getBoolean(2)))
                .single();

        jdbc.sql("DELETE FROM fabric_compositions WHERE fabric_id = :id").param("id", r.id()).update();
        for (FiberShare share : f.composition().shares()) {
            jdbc.sql("INSERT INTO fabric_compositions (fabric_id, fiber_code, percentage) VALUES (:id, :fiber, :pct)")
                    .param("id", r.id()).param("fiber", share.fiber().name()).param("pct", share.percentage())
                    .update();
        }
        return r.inserted();
    }

    public long countActive(long catalogueId) {
        return jdbc.sql("SELECT count(*) FROM fabrics WHERE catalogue_id = :c AND active").param("c", catalogueId)
                .query(Long.class).single();
    }

    /** Marks fabrics that a full catalogue sync did not see as inactive (soft delete). */
    public int deactivateMissing(long catalogueId, Collection<String> seenSkus) {
        return jdbc.sql("UPDATE fabrics SET active = FALSE, updated_at = NOW() "
                        + "WHERE catalogue_id = :c AND active AND NOT (sku_code = ANY(:skus))")
                .param("c", catalogueId).param("skus", textArray(seenSkus))
                .update();
    }

    private Array textArray(Collection<String> values) {
        return template.execute((java.sql.Connection c) -> c.createArrayOf("text", values.toArray()));
    }
}
