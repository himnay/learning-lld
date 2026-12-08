package com.lld.movieticket.payment;

import java.math.BigDecimal;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicInteger;

/** In-memory gateway with idempotency keys, failure injection and refund bookkeeping. */
public final class FakePaymentGateway implements PaymentGateway {

    private final Map<String, PaymentResult> resultsByKey = new ConcurrentHashMap<>();
    private final Map<String, BigDecimal> refunds = new ConcurrentHashMap<>();
    private final AtomicInteger charges = new AtomicInteger();
    private volatile boolean declineAll;

    @Override
    public PaymentResult charge(String idempotencyKey, String userId, BigDecimal amount) {
        PaymentResult result = resultsByKey.computeIfAbsent(idempotencyKey, key -> {
            if (declineAll) {
                return PaymentResult.failure("Card declined");
            }
            charges.incrementAndGet();
            return PaymentResult.success("PAY-" + UUID.randomUUID());
        });
        if (!result.success()) {
            resultsByKey.remove(idempotencyKey, result); // declines are retryable
        }
        return result;
    }

    @Override
    public void refund(String paymentReference, BigDecimal amount) {
        refunds.merge(paymentReference, amount, BigDecimal::add);
    }

    public void setDeclineAll(boolean declineAll) {
        this.declineAll = declineAll;
    }

    public int chargeCount() {
        return charges.get();
    }

    public BigDecimal refundedFor(String paymentReference) {
        return refunds.getOrDefault(paymentReference, BigDecimal.ZERO);
    }

    public int refundCount() {
        return refunds.size();
    }
}
