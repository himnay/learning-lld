package com.lld.ecommerce.order;

import com.lld.ecommerce.model.Money;

/** A line of an order and what became of its units. */
public record LineView(String sku, String title, Money unitPrice, int quantity, int cancelled, int shipped,
                       int delivered, int returned, boolean flashSale) {
}
