package com.lld.shoppingcart.checkout;

import com.lld.shoppingcart.model.Money;

/**
 * "Place my order": the cart version and total the shopper reviewed, and a key the app keeps while it retries.
 */
public record CheckoutRequest(String cartId, long expectedVersion, Money expectedTotal, String idempotencyKey) {
}
