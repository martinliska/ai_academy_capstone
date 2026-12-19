package com.fabricassistant.api;

import com.fabricassistant.ingest.IngestionJob;
import com.fabricassistant.ingest.IngestionJobService;
import jakarta.validation.Valid;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;

/** Admin ingestion API (5.2). Protect /api/v1/admin/** at the gateway or with Spring Security in deployment. */
@RestController
@RequestMapping("/api/v1/admin/ingestion/jobs")
public class AdminIngestionController {

    private final IngestionJobService jobs;

    public AdminIngestionController(IngestionJobService jobs) {
        this.jobs = jobs;
    }

    @PostMapping
    public ResponseEntity<IngestionJob> create(@Valid @RequestBody IngestionJobRequest request) {
        IngestionJob job = jobs.submit(request.millCode(), request.catalogueCode(),
                Boolean.TRUE.equals(request.dryRun()), Boolean.TRUE.equals(request.forceReembed()));
        return ResponseEntity.status(HttpStatus.ACCEPTED).body(job);
    }

    @GetMapping("/{id}")
    public ResponseEntity<IngestionJob> get(@PathVariable long id) {
        return ResponseEntity.of(jobs.find(id));
    }

    @GetMapping
    public List<IngestionJob> recent() {
        return jobs.recent();
    }
}
