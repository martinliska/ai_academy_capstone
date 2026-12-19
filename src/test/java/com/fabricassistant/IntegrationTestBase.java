package com.fabricassistant;

import static org.assertj.core.api.Assertions.assertThat;

import com.fabricassistant.ingest.IngestionJob;
import com.fabricassistant.ingest.IngestionJobService;
import org.junit.jupiter.api.BeforeEach;
import org.springframework.ai.embedding.EmbeddingModel;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.boot.testcontainers.service.connection.ServiceConnection;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.utility.DockerImageName;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;

/**
 * Real PostgreSQL 16 + pgvector in Docker, the sample catalogues ingested once, and an offline
 * hashing embedding model so the text-vector path runs without API keys.
 */
// Model features default to on for the Ollama PoC; tests switch on only what they exercise, with
// @DynamicPropertySource in the subclass (which takes precedence over these).
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT, properties = {
        "fabric.embedding.image-service-url=",
        "fabric.embedding.document-prefix=",
        "fabric.embedding.query-prefix=",
        "fabric.enrichment.vlm-enabled=false",
        "fabric.search.llm-summary=false",
        "fabric.agent.enabled=false"})
@Import(IntegrationTestBase.TestModels.class)
public abstract class IntegrationTestBase {

    static final int TEST_DIMENSIONS = 256;

    // Singleton container: started once per JVM and shared by every cached Spring context.
    @ServiceConnection
    static final PostgreSQLContainer<?> POSTGRES = new PostgreSQLContainer<>(
            DockerImageName.parse("pgvector/pgvector:pg16").asCompatibleSubstituteFor("postgres"));

    protected static final Path STORAGE;

    static {
        POSTGRES.start();
        try {
            STORAGE = Files.createTempDirectory("fabric-swatches");
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    @DynamicPropertySource
    static void props(DynamicPropertyRegistry r) {
        r.add("fabric.embedding.text-dimensions", () -> TEST_DIMENSIONS);
        r.add("fabric.embedding.version", () -> "hashing-test-v1");
        r.add("fabric.storage.root", STORAGE::toString);
        r.add("fabric.ingestion.bootstrap-on-startup", () -> false);
        r.add("spring.ai.model.chat", () -> "none");
        r.add("spring.ai.model.embedding", () -> "none");
    }

    @TestConfiguration
    static class TestModels {
        @Bean
        EmbeddingModel hashingEmbeddingModel() {
            return new HashingEmbeddingModel(TEST_DIMENSIONS);
        }
    }

    @Autowired
    protected IngestionJobService jobs;

    @Autowired
    protected JdbcClient jdbc;

    private static boolean loaded;

    /** Subclasses with their own sources return false. */
    protected boolean loadSampleCatalogues() {
        return true;
    }

    @BeforeEach
    void loadSampleCataloguesOnce() {
        if (loaded || !loadSampleCatalogues()) return;
        IngestionJob a = jobs.runNow("AURORA", null, false, false);
        IngestionJob h = jobs.runNow("HARROW_FINCH", null, false, false);
        assertThat(a.status()).isEqualTo(IngestionJob.Status.COMPLETED);
        assertThat(h.status()).isEqualTo(IngestionJob.Status.COMPLETED);
        assertThat(a.errors()).isEmpty();
        assertThat(h.errors()).isEmpty();
        loaded = true;
    }
}
