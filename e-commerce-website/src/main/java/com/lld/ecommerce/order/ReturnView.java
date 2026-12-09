package com.lld.ecommerce.order;

import com.lld.ecommerce.model.Money;

/** A return of some units of one line. */
public record ReturnView(String id, String orderId, String sku, int quantity, ReturnStatus status, Money refund,
                         boolean restocked, String reason) {
}
