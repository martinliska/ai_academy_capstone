package com.fabricassistant.ingest;

import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.OffsetDateTime;
import java.util.Arrays;
import java.util.List;
import java.util.Optional;

@Repository
public class IngestionJobRepository {

    private static final int MAX_LOGGED_ERRORS = 200;

    private final JdbcClient jdbc;

    public IngestionJobRepository(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    public long create(String mill, String catalogue, boolean dryRun, boolean forceReembed) {
        return jdbc.sql("""
                        INSERT INTO ingestion_jobs (mill_code, catalogue_code, dry_run, force_reembed, status)
                        VALUES (:mill, :catalogue, :dry, :force, 'PENDING') RETURNING id""")
                .param("mill", mill).param("catalogue", catalogue).param("dry", dryRun).param("force", forceReembed)
                .query(Long.class).single();
    }

    public void markRunning(long id) {
        jdbc.sql("UPDATE ingestion_jobs SET status = 'RUNNING', started_at = NOW() WHERE id = :id").param("id", id).update();
    }

    public void progress(long id, IngestionCounters c) {
        jdbc.sql("""
                        UPDATE ingestion_jobs SET items_processed = :p, items_inserted = :i, items_updated = :u,
                            items_skipped = :s, enrichment_errors = :e WHERE id = :id""")
                .param("p", c.processed()).param("i", c.inserted()).param("u", c.updated())
                .param("s", c.skipped()).param("e", c.enrichmentErrors()).param("id", id)
                .update();
    }

    public void addError(long id, String message) {
        jdbc.sql("""
                        UPDATE ingestion_jobs SET error_log = array_append(error_log, :msg)
                        WHERE id = :id AND cardinality(error_log) < :max""")
                .param("msg", message.length() > 1000 ? message.substring(0, 1000) : message)
                .param("id", id).param("max", MAX_LOGGED_ERRORS)
                .update();
    }

    public void finish(long id, IngestionJob.Status status) {
        jdbc.sql("UPDATE ingestion_jobs SET status = :s, finished_at = NOW() WHERE id = :id")
                .param("s", status.name()).param("id", id).update();
    }

    public Optional<IngestionJob> find(long id) {
        return jdbc.sql("SELECT * FROM ingestion_jobs WHERE id = :id").param("id", id).query(this::map).optional();
    }

    public List<IngestionJob> recent(int limit) {
        return jdbc.sql("SELECT * FROM ingestion_jobs ORDER BY id DESC LIMIT :l").param("l", limit).query(this::map).list();
    }

    private IngestionJob map(ResultSet rs, int i) throws SQLException {
        String[] errors = (String[]) rs.getArray("error_log").getArray();
        return new IngestionJob(rs.getLong("id"), rs.getString("mill_code"), rs.getString("catalogue_code"),
                rs.getBoolean("dry_run"), rs.getBoolean("force_reembed"),
                IngestionJob.Status.valueOf(rs.getString("status")),
                rs.getInt("items_processed"), rs.getInt("items_inserted"), rs.getInt("items_updated"),
                rs.getInt("items_skipped"), rs.getInt("enrichment_errors"), Arrays.asList(errors),
                rs.getObject("created_at", OffsetDateTime.class), rs.getObject("started_at", OffsetDateTime.class),
                rs.getObject("finished_at", OffsetDateTime.class));
    }
}
