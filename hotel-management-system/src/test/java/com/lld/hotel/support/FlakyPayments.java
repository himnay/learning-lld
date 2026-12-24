package com.lld.hotel.support;

import com.lld.hotel.model.Money;
import com.lld.hotel.payment.PaymentGateway;

/** Passes every call on, but can lose the answer to the next one: the provider acted, the hotel never hears of it. */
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
    public String authorize(String idempotencyKey, String cardToken, Money amount) {
        return answer(provider.authorize(idempotencyKey, cardToken, amount));
    }

    @Override
    public void capture(String authorizationId, Money amount) {
        provider.capture(authorizationId, amount);
        answer(null);
    }

    @Override
    public void voidAuthorization(String authorizationId) {
        provider.voidAuthorization(authorizationId);
        answer(null);
    }

    @Override
    public String charge(String idempotencyKey, String cardToken, Money amount) {
        return answer(provider.charge(idempotencyKey, cardToken, amount));
    }

    @Override
    public void refund(String idempotencyKey, String paymentId, Money amount) {
        provider.refund(idempotencyKey, paymentId, amount);
        answer(null);
    }

    private String answer(String id) {
        if (loseNextAnswer) {
            loseNextAnswer = false;
            throw new IllegalStateException("Payment gateway timed out");
        }
        return id;
    }
}
