package com.lld.ecommerce.checkout;

import com.lld.ecommerce.model.Money;

/** The answer to a checkout: the order, or a promise to email when the payment is settled. */
public record CheckoutResult(String checkoutId, CheckoutStatus status, String orderId, Money total, String message) {
}
