package com.lld.ecommerce.flashsale;

import com.lld.ecommerce.model.Money;

import java.time.Instant;

/** A customer's right to buy one unit of a flash sale at its price; {@code checkoutId} is the checkout using it, if any. */
public record ClaimView(String id, String saleId, String customerId, String sku, Money price, String poolId,
                        Instant expiresAt, ClaimStatus status, String checkoutId) {
}
