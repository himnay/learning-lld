package com.lld.bookstore.search;

import com.lld.bookstore.catalog.Edition;
import com.lld.bookstore.catalog.Work;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * One work as the index holds it, built from the catalog when the index refreshes. Immutable.
 *
 * @param terms   term to its count in each {@link Field}
 * @param lengths number of terms in each field, for BM25's length normalisation
 * @param phrases what autocomplete matches: the title and author names from each word onwards
 */
record WorkDoc(String workId, String title, List<String> authors, String category, String language,
               List<EditionDoc> editions, Map<String, int[]> terms, int[] lengths, long ratingSum, int ratingCount,
               List<String> phrases) {

    static WorkDoc of(Work work, List<Edition> editions, long ratingSum, int ratingCount) {
        Map<String, int[]> terms = new HashMap<>();
        int[] lengths = new int[Field.COUNT];
        index(terms, lengths, Field.TITLE, work.title());
        index(terms, lengths, Field.AUTHOR, String.join(" ", work.authors()));
        if (work.series() != null) {
            index(terms, lengths, Field.SERIES, work.series().name());
        }
        index(terms, lengths, Field.CATEGORY, work.category().replace('/', ' '));
        index(terms, lengths, Field.DESCRIPTION, work.description());
        Set<String> phrases = new LinkedHashSet<>();
        addSuffixes(phrases, work.title());
        work.authors().forEach(author -> addSuffixes(phrases, author));
        List<EditionDoc> docs = editions.stream()
                .map(e -> new EditionDoc(e.isbn(), e.format(), e.price(), e.releaseDate())).toList();
        return new WorkDoc(work.id(), work.title(), work.authors(), work.category(), work.language(), docs, terms,
                lengths, ratingSum, ratingCount, List.copyOf(phrases));
    }

    double average() {
        return ratingCount == 0 ? 0 : (double) ratingSum / ratingCount;
    }

    /** The average as shown, to one decimal; star filters use this so that what is shown is what is filtered. */
    double stars() {
        return Math.round(average() * 10) / 10.0;
    }

    private static void index(Map<String, int[]> terms, int[] lengths, Field field, String text) {
        for (String term : Analyzer.terms(text)) {
            terms.computeIfAbsent(term, t -> new int[Field.COUNT])[field.ordinal()]++;
            lengths[field.ordinal()]++;
        }
    }

    /** "the clockwork orchard", "clockwork orchard", "orchard": typing the start of any word finds the title. */
    private static void addSuffixes(Set<String> phrases, String text) {
        List<String> words = new ArrayList<>(Analyzer.words(text));
        for (int i = 0; i < words.size(); i++) {
            phrases.add(String.join(" ", words.subList(i, words.size())));
        }
    }
}
