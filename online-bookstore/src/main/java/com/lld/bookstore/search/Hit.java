package com.lld.bookstore.search;

import com.lld.bookstore.model.Format;
import com.lld.bookstore.model.Isbn;
import com.lld.bookstore.model.Money;

import java.util.List;

/**
 * One work in the results. The ISBN, format and price are those of the cheapest edition that matches the filters;
 * {@code formats} lists every matching format.
 */
public record Hit(String workId, String title, List<String> authors, Isbn isbn, Format format, Money price,
                  List<Format> formats, double stars, int ratings, double score) {
}
