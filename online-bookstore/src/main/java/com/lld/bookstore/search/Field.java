package com.lld.bookstore.search;

/** The parts of a work that are searched, and how much a match in each counts. */
enum Field {
    TITLE(3.0),
    AUTHOR(2.0),
    SERIES(2.0),
    CATEGORY(1.5),
    DESCRIPTION(1.0);

    static final int COUNT = values().length;

    final double boost;

    Field(double boost) {
        this.boost = boost;
    }
}
