package com.lld.bookstore.catalog;

import com.lld.bookstore.model.Format;
import com.lld.bookstore.model.Isbn;
import com.lld.bookstore.model.Money;

import java.time.LocalDate;

/**
 * One sellable form of a work. Immutable: a price change or a withdrawal replaces the edition in the catalog.
 *
 * @param releaseDate the day it goes on sale; before it, the edition can only be preordered
 * @param withdrawn   no longer sold (out of print, rights lapsed); e-books already bought stay readable
 */
public record Edition(Isbn isbn, String workId, Format format, Money price, LocalDate releaseDate, boolean withdrawn) {

    public Edition {
        if (isbn == null || workId == null || format == null || price == null || releaseDate == null) {
            throw new IllegalArgumentException("An edition needs an ISBN, a work, a format, a price and a release date");
        }
        if (!price.isPositive()) {
            throw new IllegalArgumentException("A price must be positive: " + price);
        }
    }

    public Edition withPrice(Money newPrice) {
        return new Edition(isbn, workId, format, newPrice, releaseDate, withdrawn);
    }

    public Edition withdraw() {
        return new Edition(isbn, workId, format, price, releaseDate, true);
    }

    public boolean releasedBy(LocalDate day) {
        return !releaseDate.isAfter(day);
    }
}
