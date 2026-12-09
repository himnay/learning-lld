package com.lld.bookstore.search;

/** How many results a facet value would give, and whether the shopper has it ticked. */
public record FacetCount(String value, int count, boolean selected) {
}
