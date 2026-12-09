package com.lld.bookstore.search;

import com.lld.bookstore.model.Format;
import com.lld.bookstore.model.Isbn;
import com.lld.bookstore.model.Money;

import java.time.LocalDate;

/** An edition as the index holds it: the per-edition fields that format and price filters test together. */
record EditionDoc(Isbn isbn, Format format, Money price, LocalDate releaseDate) {
}
