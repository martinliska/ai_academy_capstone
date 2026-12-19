package com.fabricassistant.ingest;

import com.fabricassistant.config.FabricProperties;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.context.event.ApplicationReadyEvent;
import org.springframework.context.event.EventListener;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Component;

/** Loads configured sources on first start so a fresh database is immediately searchable. */
@Component
public class StartupIngestion {

    private static final Logger log = LoggerFactory.getLogger(StartupIngestion.class);

    private final FabricProperties props;
    private final IngestionJobService jobs;
    private final JdbcClient jdbc;

    public StartupIngestion(FabricProperties props, IngestionJobService jobs, JdbcClient jdbc) {
        this.props = props;
        this.jobs = jobs;
        this.jdbc = jdbc;
    }

    @EventListener(ApplicationReadyEvent.class)
    public void bootstrap() {
        if (!props.ingestion().bootstrapOnStartup()) return;
        long count = jdbc.sql("SELECT count(*) FROM fabrics").query(Long.class).single();
        if (count > 0) return;
        for (FabricProperties.Source s : props.ingestion().sources()) {
            log.info("Bootstrapping catalogue {}/{}", s.millCode(), s.catalogueCode());
            jobs.submit(s.millCode(), s.catalogueCode(), false, false);
        }
    }
}
