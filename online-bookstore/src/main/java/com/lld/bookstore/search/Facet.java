package com.lld.bookstore.search;

/**
 * A dimension to filter and count by. Values chosen within one facet are ORed (paperback or e-book); different facets
 * are ANDed. Format and price belong to an edition, so together they must hold for one and the same edition: a work
 * with a 30.00 hardcover and an 8.00 paperback does not match "hardcover under 10".
 */
public enum Facet {
    CATEGORY(false),
    AUTHOR(false),
    LANGUAGE(false),
    FORMAT(true),
    PRICE(true),
    RATING(false);

    private final boolean perEdition;

    Facet(boolean perEdition) {
        this.perEdition = perEdition;
    }

    public boolean perEdition() {
        return perEdition;
    }

    /** The RATING facet's values: "4 stars & up" down to "1 star & up". */
    public static String stars(int stars) {
        return stars == 1 ? "1 star & up" : stars + " stars & up";
    }
}
