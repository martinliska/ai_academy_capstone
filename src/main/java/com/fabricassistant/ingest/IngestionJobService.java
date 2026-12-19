package com.fabricassistant.ingest;

import com.fabricassistant.config.FabricProperties;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.stereotype.Service;

import java.util.List;
import java.util.concurrent.Executor;

/** Creates ingestion jobs and runs them asynchronously with persisted progress (API 5.2). */
@Service
public class IngestionJobService {

    private static final Logger log = LoggerFactory.getLogger(IngestionJobService.class);

    private final IngestionService ingestion;
    private final IngestionJobRepository jobs;
    private final FabricProperties props;
    private final Executor executor;

    public IngestionJobService(IngestionService ingestion, IngestionJobRepository jobs, FabricProperties props,
                               @Qualifier("ingestionExecutor") Executor executor) {
        this.ingestion = ingestion;
        this.jobs = jobs;
        this.props = props;
        this.executor = executor;
    }

    public IngestionJob submit(String millCode, String catalogueCode, boolean dryRun, boolean forceReembed) {
        List<FabricProperties.Source> sources = sources(millCode, catalogueCode);
        if (sources.isEmpty()) {
            throw new IllegalArgumentException("No configured source for mill " + millCode
                    + (catalogueCode == null ? "" : " / catalogue " + catalogueCode));
        }
        long id = jobs.create(millCode, catalogueCode, dryRun, forceReembed);
        executor.execute(() -> run(id, sources, new IngestionService.Options(dryRun, forceReembed)));
        return jobs.find(id).orElseThrow();
    }

    /** Runs synchronously; used at startup / from tests. */
    public IngestionJob runNow(String millCode, String catalogueCode, boolean dryRun, boolean forceReembed) {
        List<FabricProperties.Source> sources = sources(millCode, catalogueCode);
        long id = jobs.create(millCode, catalogueCode, dryRun, forceReembed);
        run(id, sources, new IngestionService.Options(dryRun, forceReembed));
        return jobs.find(id).orElseThrow();
    }

    public List<FabricProperties.Source> sources(String millCode, String catalogueCode) {
        return props.ingestion().sources().stream()
                .filter(s -> s.millCode().equalsIgnoreCase(millCode))
                .filter(s -> catalogueCode == null || s.catalogueCode().equalsIgnoreCase(catalogueCode))
                .toList();
    }

    private void run(long id, List<FabricProperties.Source> sources, IngestionService.Options options) {
        jobs.markRunning(id);
        try {
            IngestionCounters total = new IngestionCounters();
            for (FabricProperties.Source source : sources) {
                ingestion.ingest(source, options, total, new IngestionService.Listener() {
                    @Override
                    public void onProgress(IngestionCounters counters) {
                        jobs.progress(id, counters);
                    }

                    @Override
                    public void onError(String message) {
                        jobs.addError(id, message);
                    }
                });
            }
            jobs.progress(id, total);
            jobs.finish(id, IngestionJob.Status.COMPLETED);
        } catch (RuntimeException e) {
            log.error("Ingestion job {} failed", id, e);
            jobs.addError(id, "Job failed: " + e.getMessage());
            jobs.finish(id, IngestionJob.Status.FAILED);
        }
    }

    public java.util.Optional<IngestionJob> find(long id) {
        return jobs.find(id);
    }

    public List<IngestionJob> recent() {
        return jobs.recent(50);
    }
}
