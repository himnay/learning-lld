package com.lld.ecommerce.checkout;

/**
 * The steps of the checkout saga, each recorded before the next begins. Before {@code AUTHORIZED} a failure undoes
 * the earlier steps; from there the saga only goes forward to {@code CONFIRMED} (unless the stock vanished, in
 * which case the authorization is voided).
 */
public enum SagaState {
    STARTED, RESERVED, AUTHORIZING, AUTHORIZED, CONFIRMED, COMPENSATING, FAILED
}
