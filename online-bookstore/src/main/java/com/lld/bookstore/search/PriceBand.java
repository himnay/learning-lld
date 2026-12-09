package com.lld.bookstore.search;

import com.lld.bookstore.model.Money;

/** The PRICE facet's buckets; each includes its lower bound. */
public enum PriceBand {
    UNDER_10("Under 10", 0, 1_000),
    FROM_10_TO_20("10 to 20", 1_000, 2_000),
    FROM_20_TO_50("20 to 50", 2_000, 5_000),
    FROM_50("50 and over", 5_000, Long.MAX_VALUE);

    private final String label;
    private final long fromCents;
    private final long belowCents;

    PriceBand(String label, long fromCents, long belowCents) {
        this.label = label;
        this.fromCents = fromCents;
        this.belowCents = belowCents;
    }

    public String label() {
        return label;
    }

    public static PriceBand of(Money price) {
        for (PriceBand band : values()) {
            if (price.cents() >= band.fromCents && price.cents() < band.belowCents) {
                return band;
            }
        }
        throw new IllegalArgumentException("No band for " + price);
    }
}
