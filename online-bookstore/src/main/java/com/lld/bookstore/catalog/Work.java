package com.lld.bookstore.catalog;

import java.util.List;

/**
 * The book as written: title, authors, series, category, language and description. A work is sold as one or more
 * editions (hardcover, paperback, e-book, ...), each with its own ISBN and price. Search finds works; customers
 * buy editions.
 *
 * @param category a path from the root, such as "Fiction/Fantasy/Epic Fantasy"
 */
public record Work(String id, String title, List<String> authors, Series series, String category, String language,
                   String description) {

    public Work {
        if (id == null || id.isBlank() || title == null || title.isBlank()) {
            throw new IllegalArgumentException("A work needs an id and a title");
        }
        if (authors == null || authors.isEmpty()) {
            throw new IllegalArgumentException("Work " + title + " needs at least one author");
        }
        authors = List.copyOf(authors);
        if (category == null || category.isBlank() || category.startsWith("/") || category.endsWith("/")) {
            throw new IllegalArgumentException("A category is a path such as Fiction/Fantasy, not " + category);
        }
        description = description == null ? "" : description;
    }

    /** The category and each of its ancestors: "Fiction", "Fiction/Fantasy", "Fiction/Fantasy/Epic Fantasy". */
    public List<String> categoryPaths() {
        return Categories.withAncestors(category);
    }
}
