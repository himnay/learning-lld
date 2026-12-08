package com.lld.library.model;

import java.math.BigDecimal;
import java.util.List;
import java.util.Objects;

/** Bibliographic record (the "title"). Physical copies are {@link BookItem}s. */
public record Book(String isbn, String title, List<String> authors, String subject, int year,
                   BigDecimal replacementCost, boolean referenceOnly) {

    public Book {
        Objects.requireNonNull(isbn, "isbn");
        Objects.requireNonNull(title, "title");
        Objects.requireNonNull(subject, "subject");
        Objects.requireNonNull(replacementCost, "replacementCost");
        authors = List.copyOf(authors);
        isbn = normalizeIsbn(isbn);
        if (isbn.isEmpty()) {
            throw new IllegalArgumentException("isbn must not be blank");
        }
        if (replacementCost.signum() < 0) {
            throw new IllegalArgumentException("replacementCost must not be negative");
        }
    }

    /** "978-0-13-468599-1" and "9780134685991" are the same book. */
    public static String normalizeIsbn(String isbn) {
        return isbn.replaceAll("[\\s-]", "");
    }

    public static Book lendable(String isbn, String title, String author, String subject, int year, String cost) {
        return new Book(isbn, title, List.of(author), subject, year, new BigDecimal(cost), false);
    }
}
