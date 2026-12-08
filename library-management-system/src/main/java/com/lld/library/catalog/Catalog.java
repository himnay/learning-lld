package com.lld.library.catalog;

import com.lld.library.model.Book;

import java.text.Normalizer;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Comparator;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ConcurrentNavigableMap;
import java.util.concurrent.ConcurrentSkipListMap;
import java.util.regex.Pattern;

/**
 * Inverted index: term -> ISBNs. Each word of the title, authors and subject is indexed twice, as
 * {@code any:word} and as {@code field:word}. The index is a sorted map, so a prefix query is a
 * range scan ({@code subMap}), which gives search-as-you-type.
 *
 * <p>Query rules: every term must match (AND); each term matches as a prefix ("rob mart" finds
 * Robert Martin); {@code author:martin} limits a term to one field; case and accents are ignored;
 * an ISBN with or without hyphens returns that book.
 */
public final class Catalog {

    private static final String ANY = "any";
    private static final Set<String> FIELDS = Set.of("title", "author", "subject");
    private static final Pattern NON_WORD = Pattern.compile("[^\\p{L}\\p{N}]+");
    private static final Pattern ACCENTS = Pattern.compile("\\p{M}+");

    private final Map<String, Book> books = new ConcurrentHashMap<>();
    private final ConcurrentNavigableMap<String, Set<String>> index = new ConcurrentSkipListMap<>();

    public void add(Book book) {
        if (books.putIfAbsent(book.isbn(), book) != null) {
            throw new IllegalArgumentException("Book " + book.isbn() + " is already in the catalog");
        }
        Set<String> terms = new HashSet<>();
        addTerms(terms, "title", book.title());
        book.authors().forEach(author -> addTerms(terms, "author", author));
        addTerms(terms, "subject", book.subject());
        terms.forEach(term -> index.computeIfAbsent(term, t -> ConcurrentHashMap.newKeySet()).add(book.isbn()));
    }

    public Optional<Book> find(String isbn) {
        return Optional.ofNullable(books.get(Book.normalizeIsbn(isbn)));
    }

    public List<Book> search(String query) {
        Optional<Book> byIsbn = find(query);
        if (byIsbn.isPresent()) {
            return List.of(byIsbn.get());
        }
        List<String> terms = queryTerms(query);
        if (terms.isEmpty()) {
            return List.of();
        }
        Set<String> result = null;
        for (String term : terms) {
            Set<String> matches = new HashSet<>();
            index.subMap(term, true, term + Character.MAX_VALUE, false).values().forEach(matches::addAll);
            if (result == null) {
                result = matches;
            } else {
                result.retainAll(matches);
            }
            if (result.isEmpty()) {
                return List.of();
            }
        }
        return result.stream()
                .map(books::get)
                .sorted(Comparator.comparing(Book::title).thenComparing(Book::isbn))
                .toList();
    }

    private static void addTerms(Set<String> terms, String field, String text) {
        for (String word : words(text)) {
            terms.add(ANY + ":" + word);
            terms.add(field + ":" + word);
        }
    }

    private static List<String> queryTerms(String query) {
        List<String> terms = new ArrayList<>();
        for (String raw : query.trim().split("\\s+")) {
            int colon = raw.indexOf(':');
            String field = colon > 0 ? raw.substring(0, colon).toLowerCase(Locale.ROOT) : "";
            boolean scoped = FIELDS.contains(field);
            for (String word : words(scoped ? raw.substring(colon + 1) : raw)) {
                terms.add((scoped ? field : ANY) + ":" + word);
            }
        }
        return terms;
    }

    /** Lower-case, accents removed ("García" becomes "garcia"), split on anything but letters and digits. */
    static List<String> words(String text) {
        String folded = ACCENTS.matcher(Normalizer.normalize(text, Normalizer.Form.NFD)).replaceAll("");
        return Arrays.stream(NON_WORD.split(folded.toLowerCase(Locale.ROOT)))
                .filter(word -> !word.isEmpty())
                .toList();
    }
}
