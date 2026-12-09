package com.lld.bookstore.order;

/**
 * The processor did not answer, so nobody knows whether the charge happened. Retry with the same key and the same
 * amount: the processor deduplicates by key, so a charge that did go through is returned, not taken again.
 */
public final class PaymentUnavailableException extends RuntimeException {

    public PaymentUnavailableException(String message) {
        super(message);
    }
}
