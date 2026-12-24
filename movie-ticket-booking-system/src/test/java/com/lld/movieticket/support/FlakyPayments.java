package com.lld.movieticket.support;

import com.lld.movieticket.payment.FakePaymentGateway;
import com.lld.movieticket.payment.PaymentGateway;
import com.lld.movieticket.payment.PaymentResult;

import java.math.BigDecimal;
import java.util.HashMap;
import java.util.Map;

/**
 * Passes every call on, but can be unreachable, or lose the answer to the next call: the provider
 * acted, the caller never hears of it.
 */
public final class FlakyPayments implements PaymentGateway {

    private final PaymentGateway provider = new FakePaymentGateway();
    private final Map<String, BigDecimal> charged = new HashMap<>();
    private final Map<String, BigDecimal> refunded = new HashMap<>();
    private boolean loseNextAnswer;
    private boolean down;

    public void loseNextAnswer() {
        loseNextAnswer = true;
    }

    public void setDown(boolean down) {
        this.down = down;
    }

    /** What users have paid and not got back. */
    public BigDecimal kept() {
        return sum(charged).subtract(sum(refunded));
    }

    @Override
    public PaymentResult charge(String idempotencyKey, String userId, BigDecimal amount) {
        requireUp();
        PaymentResult result = provider.charge(idempotencyKey, userId, amount);
        if (result.success()) {
            charged.putIfAbsent(idempotencyKey, amount);
        }
        answer();
        return result;
    }

    @Override
    public void refund(String key, BigDecimal amount) {
        requireUp();
        provider.refund(key, amount);
        refunded.putIfAbsent(key, amount);
        answer();
    }

    private void requireUp() {
        if (down) {
            throw new IllegalStateException("Payment provider is unreachable");
        }
    }

    private void answer() {
        if (loseNextAnswer) {
            loseNextAnswer = false;
            throw new IllegalStateException("Payment provider timed out");
        }
    }

    private static BigDecimal sum(Map<String, BigDecimal> amounts) {
        return amounts.values().stream().reduce(BigDecimal.ZERO, BigDecimal::add);
    }
}
