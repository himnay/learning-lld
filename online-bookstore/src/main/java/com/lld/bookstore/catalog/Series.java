package com.lld.bookstore.catalog;

/** A work's place in a series: "Orchard Cycle", book 2. */
public record Series(String name, int number) {

    public Series {
        if (name == null || name.isBlank() || number < 1) {
            throw new IllegalArgumentException("A series needs a name and a number from 1: " + name + " #" + number);
        }
    }
}
