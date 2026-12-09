package com.lld.bookstore.search;

import java.util.Collections;
import java.util.EnumMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;

/**
 * A search: words (or an ISBN), facet filters, an order, a page size and, for later pages, the cursor the previous
 * page returned. Immutable; the {@code filter}, {@code sortedBy}, {@code limit} and {@code after} methods return copies.
 */
public record SearchQuery(String text, Map<Facet, Set<String>> filters, Sort sort, int pageSize, String cursor) {

    public SearchQuery {
        text = text == null ? "" : text.strip();
        Map<Facet, Set<String>> copy = new EnumMap<>(Facet.class);
        if (filters != null) {
            filters.forEach((facet, values) -> {
                if (values != null && !values.isEmpty()) {
                    copy.put(facet, Collections.unmodifiableSet(new TreeSet<>(values)));
                }
            });
        }
        filters = Collections.unmodifiableMap(copy);
        sort = sort == null ? Sort.RELEVANCE : sort;
        if (pageSize < 1 || pageSize > 100) {
            throw new IllegalArgumentException("A page holds 1 to 100 results, not " + pageSize);
        }
    }

    public static SearchQuery of(String text) {
        return new SearchQuery(text, Map.of(), Sort.RELEVANCE, 10, null);
    }

    public SearchQuery filter(Facet facet, String... values) {
        Map<Facet, Set<String>> next = new EnumMap<>(Facet.class);
        next.putAll(filters);
        Set<String> merged = new TreeSet<>(next.getOrDefault(facet, Set.of()));
        merged.addAll(List.of(values));
        next.put(facet, merged);
        return new SearchQuery(text, next, sort, pageSize, null);
    }

    public SearchQuery sortedBy(Sort order) {
        return new SearchQuery(text, filters, order, pageSize, null);
    }

    public SearchQuery limit(int size) {
        return new SearchQuery(text, filters, sort, size, null);
    }

    public SearchQuery after(String pageCursor) {
        return new SearchQuery(text, filters, sort, pageSize, pageCursor);
    }

    /** Identifies the search a cursor belongs to, so a cursor cannot be replayed against a different one. */
    int fingerprint() {
        return (text + "|" + filters + "|" + sort + "|" + pageSize).hashCode();
    }
}
