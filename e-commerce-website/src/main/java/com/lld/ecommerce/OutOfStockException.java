package com.lld.ecommerce;

import java.util.List;
import java.util.stream.Collectors;

/** Some lines cannot be filled. Names every short line, so the shopper can fix the cart in one go. */
public final class OutOfStockException extends CommerceException {

    /** A line that cannot be filled: how many were wanted and how many can still be promised. */
    public record Shortage(String sku, int wanted, int left) {
    }

    private final List<Shortage> shortages;

    public OutOfStockException(List<Shortage> shortages) {
        super(shortages.stream()
                .map(s -> s.sku() + " (" + s.wanted() + " wanted, " + s.left() + " left)")
                .collect(Collectors.joining(", ", "Not enough stock: ", "")));
        this.shortages = List.copyOf(shortages);
    }

    public List<Shortage> shortages() {
        return shortages;
    }
}
