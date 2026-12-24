package com.lld.fooddelivery.support;

import com.lld.fooddelivery.model.Money;
import com.lld.fooddelivery.payment.Authorization;
import com.lld.fooddelivery.payment.PaymentGateway;

/** Passes every call on, but can lose the answer to the next one: the provider acted, the caller never hears of it. */
public final class FlakyPayments implements PaymentGateway {

    private final PaymentGateway provider;
    private boolean loseNextAnswer;

    public FlakyPayments(PaymentGateway provider) {
        this.provider = provider;
    }

    public void loseNextAnswer() {
        loseNextAnswer = true;
    }

    @Override
    public Authorization authorize(String idempotencyKey, String customerId, Money amount) {
        Authorization authorization = provider.authorize(idempotencyKey, customerId, amount);
        answer();
        return authorization;
    }

    @Override
    public void capture(String authorizationId, Money amount) {
        provider.capture(authorizationId, amount);
        answer();
    }

    @Override
    public void voidAuthorization(String authorizationId) {
        provider.voidAuthorization(authorizationId);
        answer();
    }

    @Override
    public void refund(String idempotencyKey, String authorizationId, Money amount) {
        provider.refund(idempotencyKey, authorizationId, amount);
        answer();
    }

    private void answer() {
        if (loseNextAnswer) {
            loseNextAnswer = false;
            throw new IllegalStateException("Payment gateway timed out");
        }
    }
}
