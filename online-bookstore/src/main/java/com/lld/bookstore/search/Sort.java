package com.lld.bookstore.search;

/**
 * Result orders. Ties always fall back to the Bayesian rating and then the work id, so the order is total and a
 * cursor can say exactly where a page ended. Prices and dates are those of the editions that match the filters.
 */
public enum Sort {
    RELEVANCE,
    PRICE_LOW_TO_HIGH,
    PRICE_HIGH_TO_LOW,
    RATING,
    NEWEST
}
