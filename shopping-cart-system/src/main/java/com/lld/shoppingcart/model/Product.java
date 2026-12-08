package com.lld.shoppingcart.model;

/**
 * A product as the catalogue sells it now. Prices change by replacing the product, so a cart always prices with
 * the current price and can tell the shopper what changed since they added it.
 */
public record Product(String sku, String name, String category, Money price, TaxCategory taxCategory,
                      int maxPerOrder, boolean active) {

    public Product {
        if (price.isNegative()) {
            throw new IllegalArgumentException("Negative price for " + sku);
        }
        if (maxPerOrder < 1) {
            throw new IllegalArgumentException("maxPerOrder must be at least 1 for " + sku);
        }
    }

    public static Product of(String sku, String name, String category, String price, TaxCategory tax, int maxPerOrder) {
        return new Product(sku, name, category, Money.of(price), tax, maxPerOrder, true);
    }

    public Product withPrice(Money newPrice) {
        return new Product(sku, name, category, newPrice, taxCategory, maxPerOrder, active);
    }

    public Product discontinued() {
        return new Product(sku, name, category, price, taxCategory, maxPerOrder, false);
    }
}
