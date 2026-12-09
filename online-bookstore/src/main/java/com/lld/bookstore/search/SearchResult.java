package com.lld.bookstore.search;

import java.util.List;
import java.util.Map;

/**
 * A page of results.
 *
 * @param total      results across all pages
 * @param nextCursor pass to {@link SearchQuery#after} for the next page; null on the last page
 * @param relaxed    no work had every word, so these have most of them
 * @param didYouMean the query with misspelt words replaced, when typo tolerance changed any; otherwise null
 * @param snapshot   the index version the page was read from; later pages use the same one while it is kept
 */
public record SearchResult(List<Hit> hits, int total, Map<Facet, List<FacetCount>> facets, String nextCursor,
                           boolean relaxed, String didYouMean, long snapshot) {

    public List<String> titles() {
        return hits.stream().map(Hit::title).toList();
    }

    public int count(Facet facet, String value) {
        return facets.getOrDefault(facet, List.of()).stream().filter(c -> c.value().equals(value))
                .mapToInt(FacetCount::count).findFirst().orElse(0);
    }
}
