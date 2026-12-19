package com.fabricassistant.api;

import com.fabricassistant.search.SearchService;
import jakarta.validation.Valid;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/v1/fabrics")
public class SearchController {

    private final SearchService search;

    public SearchController(SearchService search) {
        this.search = search;
    }

    @PostMapping("/search")
    public SearchResponse search(@Valid @RequestBody SearchRequest request) {
        return SearchResponse.of(search.search(new SearchService.Request(
                request.query().trim(),
                request.limit() == null ? 20 : request.limit(),
                request.includeNearMatches() == null || request.includeNearMatches(),
                request.millFilter())));
    }
}
