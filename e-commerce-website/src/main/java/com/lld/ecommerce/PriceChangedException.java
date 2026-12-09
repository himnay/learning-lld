package com.lld.ecommerce;

import com.lld.ecommerce.model.Money;

import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.stream.Collectors;

/** A price rose after the shopper saw it. Nothing was held or charged; the shopper reviews the cart and tries again. */
public final class PriceChangedException extends CommerceException {

    private final Map<String, Money> newPrices;

    public PriceChangedException(Map<String, Money> seen, Map<String, Money> newPrices) {
        super(newPrices.keySet().stream()
                .map(sku -> sku + " " + seen.get(sku) + " -> " + newPrices.get(sku))
                .collect(Collectors.joining(", ", "Prices went up since you looked: ", "; please review your cart")));
        this.newPrices = Collections.unmodifiableMap(new LinkedHashMap<>(newPrices));
    }

    public Map<String, Money> newPrices() {
        return newPrices;
    }
}
