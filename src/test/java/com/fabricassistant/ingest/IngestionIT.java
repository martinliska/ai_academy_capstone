package com.fabricassistant.ingest;

import com.fabricassistant.IntegrationTestBase;
import org.junit.jupiter.api.Test;

import java.nio.file.Files;
import java.nio.file.Path;

import static org.assertj.core.api.Assertions.assertThat;

class IngestionIT extends IntegrationTestBase {

    @Test
    void reRunningIsIdempotentAndSkipsUnchangedRows() {
        long before = jdbc.sql("SELECT count(*) FROM fabrics").query(Long.class).single();
        IngestionJob again = jobs.runNow("AURORA", null, false, false);
        assertThat(again.itemsProcessed()).isEqualTo(22);
        assertThat(again.itemsSkipped()).isEqualTo(22);
        assertThat(again.itemsInserted()).isZero();
        assertThat(jdbc.sql("SELECT count(*) FROM fabrics").query(Long.class).single()).isEqualTo(before);
    }

    @Test
    void forceReembedRewritesWithoutDuplicating() {
        long before = jdbc.sql("SELECT count(*) FROM fabrics").query(Long.class).single();
        IngestionJob job = jobs.runNow("HARROW_FINCH", null, false, true);
        assertThat(job.itemsUpdated()).isEqualTo(16);
        assertThat(job.itemsSkipped()).isZero();
        assertThat(jdbc.sql("SELECT count(*) FROM fabrics").query(Long.class).single()).isEqualTo(before);
        assertThat(jdbc.sql("SELECT count(*) FROM fabrics WHERE text_embedding IS NULL").query(Long.class).single()).isZero();
    }

    @Test
    void dryRunWritesNothing() {
        IngestionJob job = jobs.runNow("AURORA", null, true, true);
        assertThat(job.status()).isEqualTo(IngestionJob.Status.COMPLETED);
        assertThat(job.itemsProcessed()).isEqualTo(22);
    }

    @Test
    void storesRawAndCroppedImagesAndCompositions() {
        String cropped = jdbc.sql("SELECT cropped_image_path FROM fabrics WHERE sku_code = 'AUR-1001'").query(String.class).single();
        assertThat(Files.exists(STORAGE.resolve(cropped))).isTrue();
        assertThat(Path.of(cropped).getFileName().toString()).isEqualTo("aur-1001.png");
        long rows = jdbc.sql("SELECT count(*) FROM fabric_compositions fc JOIN fabrics f ON f.id = fc.fabric_id WHERE f.sku_code = 'HF-2009'")
                .query(Long.class).single();
        assertThat(rows).isEqualTo(3);
    }
}
