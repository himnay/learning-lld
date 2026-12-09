package com.lld.ecommerce.catalog;

import com.lld.ecommerce.CommerceException;
import com.lld.ecommerce.model.Money;

import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/** Products and their current prices. Orders copy the price they were placed at, so later changes never touch them. */
public final class Catalog {

    private final Map<String, Product> products = new ConcurrentHashMap<>();

    public Product add(String sku, String title, Money price) {
        Product product = new Product(sku, title, price);
        if (products.putIfAbsent(sku, product) != null) {
            throw new IllegalArgumentException("Product " + sku + " already exists");
        }
        return product;
    }

    public Product product(String sku) {
        Product product = products.get(sku);
        if (product == null) {
            throw new CommerceException("There is no product " + sku);
        }
        return product;
    }

    /** The new price applies to checkouts from now on; orders already placed keep the price they were placed at. */
    public Product changePrice(String sku, Money price) {
        return products.compute(sku, (key, old) -> {
            if (old == null) {
                throw new CommerceException("There is no product " + sku);
            }
            return new Product(sku, old.title(), price);
        });
    }
}
