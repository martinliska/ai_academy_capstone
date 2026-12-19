package com.fabricassistant.ingest;

import com.fabricassistant.config.FabricProperties;
import com.fabricassistant.domain.GarmentType;
import com.fabricassistant.domain.PatternType;
import com.fabricassistant.enrich.ImageEmbeddingClient;
import com.fabricassistant.enrich.SwatchVisionAnalyzer;
import com.fabricassistant.enrich.SwatchVisualAttributes;
import com.fabricassistant.enrich.TextEmbeddingService;
import com.fabricassistant.normalize.GarmentInference;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;

import java.awt.image.BufferedImage;
import java.util.HashSet;
import java.util.Optional;
import java.util.Set;
import java.util.function.Consumer;
import java.util.stream.Stream;

/**
 * The ingestion pipeline (Data Preparation &amp; Contextualisation) for one JSON catalogue:
 * <ol>
 *   <li>read the JSON export ({@link JsonCatalogueAdapter});</li>
 *   <li>normalise mill strings into structured specs ({@link FabricNormalizer});</li>
 *   <li>crop the swatch image ({@link SwatchImageProcessor});</li>
 *   <li>LLM parsing: the Ollama vision model reads the swatch plus the mill metadata and returns
 *       structured visual attributes ({@link SwatchVisionAnalyzer}), merged with the mill's data;</li>
 *   <li>build a canonical text and embed it (Ollama text embeddings) and the image (embedding service);</li>
 *   <li>upsert everything into PostgreSQL + pgvector.</li>
 * </ol>
 * Unchanged swatches (same content hash and model versions) are skipped without any model calls.
 */
@Service
public class IngestionService {

    private static final Logger log = LoggerFactory.getLogger(IngestionService.class);

    private final JsonCatalogueAdapter reader;
    private final CatalogueRepository catalogues;
    private final FabricWriteRepository fabrics;
    private final SwatchImageStore images;
    private final SwatchVisionAnalyzer vision;
    private final TextEmbeddingService textEmbeddings;
    private final ImageEmbeddingClient imageEmbeddings;
    private final FabricProperties props;

    public IngestionService(JsonCatalogueAdapter reader, CatalogueRepository catalogues,
                            FabricWriteRepository fabrics, SwatchImageStore images, SwatchVisionAnalyzer vision,
                            TextEmbeddingService textEmbeddings, ImageEmbeddingClient imageEmbeddings,
                            FabricProperties props) {
        this.reader = reader;
        this.catalogues = catalogues;
        this.fabrics = fabrics;
        this.images = images;
        this.vision = vision;
        this.textEmbeddings = textEmbeddings;
        this.imageEmbeddings = imageEmbeddings;
        this.props = props;
    }

    public record Options(boolean dryRun, boolean forceReembed) {
    }

    public interface Listener {
        void onProgress(IngestionCounters counters);

        void onError(String message);
    }

    public IngestionCounters ingest(FabricProperties.Source source, Options options, Listener listener) {
        return ingest(source, options, new IngestionCounters(), listener);
    }

    public IngestionCounters ingest(FabricProperties.Source source, Options options, IngestionCounters counters,
                                    Listener listener) {
        long catalogueId = options.dryRun() ? -1 : catalogues.upsert(source);
        // Resolved once per run; empty when image embeddings are off or the service is unreachable.
        Optional<String> imageVersion = imageEmbeddings.refreshVersion();
        Set<String> seen = new HashSet<>();
        String millName = source.millName() == null ? source.millCode() : source.millName();
        String catalogueName = source.catalogueName() == null ? source.catalogueCode() : source.catalogueName();

        try (Stream<RawSwatch> stream = reader.fetch(source)) {
            stream.forEach(raw -> {
                counters.countProcessed();
                try {
                    if (raw.skuCode() == null) throw new IllegalArgumentException("row without SKU");
                    if (!seen.add(raw.skuCode())) throw new IllegalArgumentException("duplicate SKU " + raw.skuCode());
                    processOne(source, catalogueId, millName, catalogueName, raw, options, imageVersion, counters,
                            listener::onError);
                } catch (RuntimeException e) {
                    counters.countEnrichmentError();
                    String msg = "SKU " + raw.skuCode() + ": " + e.getMessage();
                    log.warn("Ingestion error {}", msg, e);
                    listener.onError(msg);
                }
                if (counters.processed() % 10 == 0) listener.onProgress(counters);
            });
        }
        if (!options.dryRun()) deactivateMissing(source, catalogueId, seen, listener);
        listener.onProgress(counters);
        log.info("Ingestion of {}/{} finished: {}", source.millCode(), source.catalogueCode(), counters);
        return counters;
    }

    /**
     * Deactivates fabrics the export no longer lists, unless it lists suspiciously few of them:
     * a truncated export must not wipe the catalogue from search.
     */
    private void deactivateMissing(FabricProperties.Source source, long catalogueId, Set<String> seen, Listener listener) {
        long active = fabrics.countActive(catalogueId);
        double ratio = props.ingestion().deactivationGuardRatio();
        if (active > 0 && seen.size() < active * ratio) {
            String msg = "Deactivation skipped: the source listed " + seen.size() + " swatches but " + active
                    + " are active (guard ratio " + ratio + "). Check the export for " + source.key() + ".";
            log.error(msg);
            listener.onError(msg);
            return;
        }
        if (seen.isEmpty()) return;
        int gone = fabrics.deactivateMissing(catalogueId, seen);
        if (gone > 0) log.info("Deactivated {} fabrics no longer present in {}", gone, source.key());
    }

    private void processOne(FabricProperties.Source source, long catalogueId, String millName, String catalogueName,
                            RawSwatch raw, Options options, Optional<String> imageVersion, IngestionCounters counters,
                            Consumer<String> onError) {
        String hash = FabricNormalizer.contentHash(raw);
        Optional<FabricWriteRepository.ExistingState> existing =
                options.dryRun() ? Optional.empty() : fabrics.find(catalogueId, raw.skuCode());
        // Unchanged = same source data, analysed and embedded by the current models. Enabling or switching the
        // VLM or the image model reprocesses every swatch; turning one off (or its service being down) does not.
        Optional<String> visionVersion = vision.version();
        boolean unchanged = existing.map(e -> e.contentHash().equals(hash)
                && e.embeddingVersion().equals(textEmbeddings.version())
                && imageVersion.map(v -> v.equals(e.imageEmbeddingVersion())).orElse(true)
                && visionVersion.map(v -> v.equals(e.enrichmentVersion())).orElse(true)).orElse(false);
        if (unchanged && !options.forceReembed()) {
            counters.countSkipped();
            return;
        }
        if (options.dryRun()) {
            counters.countUpdated(); // would be written; dry runs do not touch storage or models
            return;
        }

        FabricNormalizer.Specs specs = FabricNormalizer.specs(raw);
        FabricNormalizer.Visual millVisual = FabricNormalizer.millVisual(raw);

        // Images: original + cropped variant (FR-1.3)
        byte[] rawBytes = raw.image() == null ? null : raw.image().load();
        String rawExt = raw.image() == null ? "png" : raw.image().extension();
        String rawPrefix = "raw";
        if (rawBytes == null) {
            if (!props.ingestion().renderPlaceholderImages()) throw new IllegalArgumentException("no image supplied");
            rawBytes = SwatchImageProcessor.encode(PlaceholderSwatchRenderer.render(
                    millVisual.baseColor(), millVisual.accentColors(), millVisual.patternType()), "png");
            rawExt = "png";
            rawPrefix = "raw/placeholder";
        }
        BufferedImage cropped = SwatchImageProcessor.crop(SwatchImageProcessor.decode(rawBytes));
        byte[] croppedPng = SwatchImageProcessor.encode(cropped, "png");
        String rawPath = images.store(rawPrefix, source.millCode(), source.catalogueCode(), raw.skuCode(), rawExt, rawBytes);
        String croppedPath = images.store("cropped", source.millCode(), source.catalogueCode(), raw.skuCode(), "png", croppedPng);

        // VLM visual analysis (FR-2.2); failures degrade to mill metadata.
        SwatchVisualAttributes vlm = null;
        if (visionVersion.isPresent()) {
            try {
                vlm = vision.analyze(croppedPng, millContext(raw, specs)).orElse(null);
            } catch (RuntimeException e) {
                counters.countEnrichmentError();
                onError.accept("SKU " + raw.skuCode() + ": VLM analysis failed: " + e.getMessage());
            }
        }
        FabricNormalizer.Visual visual = FabricNormalizer.merge(millVisual, vlm);
        Set<GarmentType> garments = GarmentInference.infer(specs.weightGsm(), specs.composition(), visual.weave(),
                raw.garmentHints());
        String summary = visual.vlmSummary() != null ? visual.vlmSummary()
                : CanonicalText.visualSummary(visual.baseColor(), visual.baseColorLabel(), visual.accentColors(),
                visual.patternType(), visual.weave());

        FabricRecord record = new FabricRecord(raw.skuCode(), raw.sourceUrl(), rawPath, croppedPath, hash,
                specs.composition(), specs.compositionText(), specs.weightGsm(), specs.weightGlm(), specs.widthCm(),
                garments, visual.baseColor(), visual.baseColorLabel(), visual.accentColors(), visual.patternType(),
                visual.patternType() == null ? null : visual.patternType() != PatternType.SOLID,
                visual.weave(), raw.description(), summary, null, null, textEmbeddings.version(), null);

        // Embeddings (FR-2.3); a failure stores the row without vectors and a version that forces a retry next run.
        float[] textVec = null;
        String embeddingVersion = textEmbeddings.version();
        try {
            textVec = textEmbeddings.embedDocument(CanonicalText.forFabric(millName, catalogueName, record)).orElse(null);
        } catch (RuntimeException e) {
            counters.countEnrichmentError();
            embeddingVersion = "failed";
            onError.accept("SKU " + raw.skuCode() + ": text embedding failed: " + e.getMessage());
        }
        float[] imageVec = null;
        if (imageVersion.isPresent()) {
            try {
                imageVec = imageEmbeddings.embedImage(croppedPng).orElse(null);
            } catch (RuntimeException e) {
                counters.countEnrichmentError();
                onError.accept("SKU " + raw.skuCode() + ": image embedding failed: " + e.getMessage());
            }
        }
        record = new FabricRecord(record.skuCode(), record.sourceUrl(), rawPath, croppedPath, hash,
                record.composition(), record.compositionText(), record.weightGsm(), record.weightGlm(), record.widthCm(),
                record.garmentTypes(), record.baseColor(), record.baseColorLabel(), record.accentColors(),
                record.patternType(), record.isPatterned(), record.weaveTexture(), record.rawDescription(),
                record.visualSummary(), textVec, imageVec, embeddingVersion,
                imageVec == null ? null : imageVersion.get());

        // A failed analysis stores no version, so the next sync retries it.
        boolean inserted = fabrics.upsert(catalogueId, millName, catalogueName, record,
                vlm == null ? null : visionVersion.orElse(null));
        if (inserted) counters.countInserted();
        else counters.countUpdated();
    }

    private static String millContext(RawSwatch raw, FabricNormalizer.Specs specs) {
        return "sku=" + raw.skuCode() + "; composition=" + specs.compositionText()
                + (raw.colorRaw() != null ? "; mill colour=" + raw.colorRaw() : "")
                + (raw.patternRaw() != null ? "; mill pattern=" + raw.patternRaw() : "")
                + (raw.description() != null ? "; description=" + raw.description() : "");
    }
}
