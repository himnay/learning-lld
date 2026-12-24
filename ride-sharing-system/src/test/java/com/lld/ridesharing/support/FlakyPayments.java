package com.lld.ridesharing.support;

import com.lld.ridesharing.model.Money;
import com.lld.ridesharing.payment.PaymentGateway;

import java.util.function.Supplier;

/** Passes every call on to the provider, but can be down, or can act and lose the answer to its next call. */
public final class FlakyPayments implements PaymentGateway {

    private final PaymentGateway provider;
    private boolean down;
    private boolean loseNextAnswer;

    public FlakyPayments(PaymentGateway provider) {
        this.provider = provider;
    }

    public void down(boolean down) {
        this.down = down;
    }

    public void loseNextAnswer() {
        loseNextAnswer = true;
    }

    @Override
    public String authorize(String idempotencyKey, String cardToken, Money amount) {
        return call(() -> provider.authorize(idempotencyKey, cardToken, amount));
    }

    @Override
    public void capture(String authorizationId, Money amount) {
        call(() -> {
            provider.capture(authorizationId, amount);
            return null;
        });
    }

    @Override
    public void voidAuthorization(String authorizationId) {
        call(() -> {
            provider.voidAuthorization(authorizationId);
            return null;
        });
    }

    @Override
    public String charge(String idempotencyKey, String cardToken, Money amount) {
        return call(() -> provider.charge(idempotencyKey, cardToken, amount));
    }

    @Override
    public void refund(String idempotencyKey, String paymentId, Money amount) {
        call(() -> {
            provider.refund(idempotencyKey, paymentId, amount);
            return null;
        });
    }

    private String call(Supplier<String> request) {
        String id = down ? null : request.get();
        if (down || loseNextAnswer) {
            loseNextAnswer = false;
            throw new IllegalStateException("Payment provider timed out");
        }
        return id;
    }
}
