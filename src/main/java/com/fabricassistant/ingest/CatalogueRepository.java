package com.fabricassistant.ingest;

import com.fabricassistant.config.FabricProperties;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;
import org.springframework.transaction.annotation.Transactional;

@Repository
public class CatalogueRepository {

    private final JdbcClient jdbc;

    public CatalogueRepository(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    /** Upserts the mill and catalogue for a configured source; returns the catalogue id. */
    @Transactional
    public long upsert(FabricProperties.Source s) {
        long millId = jdbc.sql("""
                        INSERT INTO mills (code, name, country) VALUES (:code, :name, :country)
                        ON CONFLICT (code) DO UPDATE SET name = EXCLUDED.name, country = EXCLUDED.country
                        RETURNING id""")
                .param("code", s.millCode())
                .param("name", s.millName() == null ? s.millCode() : s.millName())
                .param("country", s.millCountry())
                .query(Long.class).single();
        return jdbc.sql("""
                        INSERT INTO catalogues (mill_id, code, name, season, source_type, source_url)
                        VALUES (:mill, :code, :name, :season, :type, :url)
                        ON CONFLICT (mill_id, code) DO UPDATE SET name = EXCLUDED.name, season = EXCLUDED.season,
                            source_type = EXCLUDED.source_type, source_url = EXCLUDED.source_url
                        RETURNING id""")
                .param("mill", millId)
                .param("code", s.catalogueCode())
                .param("name", s.catalogueName() == null ? s.catalogueCode() : s.catalogueName())
                .param("season", s.season())
                .param("type", "JSON")
                .param("url", s.sourceUrl())
                .query(Long.class).single();
    }
}
