package com.lld.shoppingcart.catalog;

import com.lld.shoppingcart.CartException;
import com.lld.shoppingcart.model.Money;
import com.lld.shoppingcart.model.Product;

import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Products, current prices and stock on hand. Putting a product in a cart does not reserve it: the stock shown
 * while shopping is advice, checked again each time the cart is priced, and taken only at checkout.
 */
public final class Catalog {

    private final Map<String, Product> products = new ConcurrentHashMap<>();
    private final Map<String, Integer> stock = new ConcurrentHashMap<>();

    public void add(Product product, int inStock) {
        products.put(product.sku(), product);
        stock.put(product.sku(), inStock);
    }

    public Product product(String sku) {
        return find(sku).orElseThrow(() -> new CartException("Unknown product " + sku));
    }

    public Optional<Product> find(String sku) {
        return Optional.ofNullable(products.get(sku));
    }

    public void changePrice(String sku, Money price) {
        products.computeIfPresent(sku, (key, product) -> product.withPrice(price));
    }

    public void discontinue(String sku) {
        products.computeIfPresent(sku, (key, product) -> product.discontinued());
    }

    public int inStock(String sku) {
        return stock.getOrDefault(sku, 0);
    }

    public void setStock(String sku, int units) {
        stock.put(sku, units);
    }

    /**
     * Takes an order's units from stock, all or nothing. Each product is taken in one atomic step; if one is short,
     * the products already taken are given back and the shortage is returned. No lock is held across products, so
     * checkouts cannot deadlock; the cost is that a rival checkout may be refused for units given back a moment later.
     */
    public Optional<Shortage> take(Map<String, Integer> units) {
        Map<String, Integer> taken = new LinkedHashMap<>();
        for (Map.Entry<String, Integer> wanted : units.entrySet()) {
            String sku = wanted.getKey();
            int quantity = wanted.getValue();
            int[] onHand = new int[1];
            stock.compute(sku, (key, current) -> {
                onHand[0] = current == null ? 0 : current;
                return onHand[0] >= quantity ? onHand[0] - quantity : onHand[0];
            });
            if (onHand[0] < quantity) {
                giveBack(taken);
                return Optional.of(new Shortage(product(sku), onHand[0]));
            }
            taken.put(sku, quantity);
        }
        return Optional.empty();
    }

    /** Puts back units taken by a checkout that failed at a later step. */
    public void giveBack(Map<String, Integer> units) {
        units.forEach((sku, quantity) -> stock.merge(sku, quantity, Integer::sum));
    }

    /** A product with fewer units on hand than a cart line asks for, in the words the shopper sees. */
    public record Shortage(Product product, int available) {

        public String notice() {
            return available == 0 ? product.name() + " is out of stock"
                    : "Only " + available + " of " + product.name() + " left; please lower the quantity";
        }
    }
}
