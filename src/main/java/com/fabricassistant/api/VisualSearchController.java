package com.fabricassistant.api;

import com.fabricassistant.enrich.ImageEmbeddingClient;
import com.fabricassistant.ingest.SwatchImageProcessor;
import com.fabricassistant.search.HybridSearchRepository;
import com.fabricassistant.search.SearchService;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RequestPart;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.multipart.MultipartFile;
import org.springframework.web.server.ResponseStatusException;

import java.io.IOException;
import java.util.List;
import java.util.Set;

/**
 * Visual search: find fabrics like a photo (e.g. cloth a customer brought in), or like a
 * fabric already in the catalogue. An optional text query adds filters such as "100% cotton".
 */
@RestController
@RequestMapping("/api/v1/fabrics")
public class VisualSearchController {

    private static final long MAX_UPLOAD_BYTES = 10L * 1024 * 1024;

    private final SearchService search;
    private final ImageEmbeddingClient images;
    private final HybridSearchRepository repository;

    public VisualSearchController(SearchService search, ImageEmbeddingClient images, HybridSearchRepository repository) {
        this.search = search;
        this.images = images;
        this.repository = repository;
    }

    @PostMapping(path = "/search/by-image", consumes = MediaType.MULTIPART_FORM_DATA_VALUE)
    public SearchResponse byImage(@RequestPart("image") MultipartFile image,
                                  @RequestParam(value = "query", required = false) String query,
                                  @RequestParam(value = "limit", defaultValue = "20") int limit,
                                  @RequestParam(value = "includeNearMatches", defaultValue = "true") boolean includeNearMatches,
                                  @RequestParam(value = "millFilter", required = false) List<String> millFilter) {
        if (!images.isEnabled()) {
            throw new ResponseStatusException(HttpStatus.SERVICE_UNAVAILABLE,
                    "Image search needs an image embedding service (fabric.embedding.image-service-url)");
        }
        if (image.isEmpty() || image.getSize() > MAX_UPLOAD_BYTES) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Upload one image of at most 10 MB");
        }
        byte[] png;
        try {
            // Same preprocessing as catalogue swatches: trim plain borders, keep the centre of the cloth.
            png = SwatchImageProcessor.encode(SwatchImageProcessor.crop(SwatchImageProcessor.decode(image.getBytes())), "png");
        } catch (IOException | RuntimeException e) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Not a readable image (JPEG or PNG)");
        }
        float[] vector = images.embedImage(png).orElseThrow();
        return SearchResponse.of(search.search(request(query, limit, includeNearMatches, millFilter),
                new SearchService.VisualReference("the uploaded photo", vector, null, Set.of())));
    }

    @GetMapping("/{id}/similar")
    public SearchResponse similar(@PathVariable long id,
                                  @RequestParam(value = "query", required = false) String query,
                                  @RequestParam(value = "limit", defaultValue = "10") int limit,
                                  @RequestParam(value = "millFilter", required = false) List<String> millFilter) {
        HybridSearchRepository.StoredVectors v = repository.vectors(id).orElseThrow(() ->
                new ResponseStatusException(HttpStatus.NOT_FOUND, "No active fabric " + id));
        if (v.image() == null && v.text() == null) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "Fabric " + id + " has no embeddings yet");
        }
        String sku = repository.load(List.of(id)).get(id).skuCode();
        return SearchResponse.of(search.search(request(query, limit, true, millFilter),
                new SearchService.VisualReference(sku, v.image(), v.text(), Set.of(id))));
    }

    private static SearchService.Request request(String query, int limit, boolean near, List<String> mills) {
        if (limit < 1 || limit > 100) throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "limit must be 1-100");
        return new SearchService.Request(query == null ? "" : query.trim(), limit, near, mills);
    }
}
