package com.lld.ridesharing.payment;

import com.lld.ridesharing.RideSharingException;
import com.lld.ridesharing.model.Money;

import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.Supplier;

/**
 * In-memory gateway with the rules of a real one: idempotency keys, capture at most the hold, refund at most
 * what was taken, and a key reused for a different request is refused.
 */
public final class SimulatedPaymentGateway implements PaymentGateway {

    public enum State { AUTHORIZED, CAPTURED, VOIDED }

    private static final class Payment {
        final String cardToken;
        final Money amount;
        State state;
        Money taken = Money.ZERO;
        Money refunded = Money.ZERO;

        Payment(String cardToken, Money amount, State state) {
            this.cardToken = cardToken;
            this.amount = amount;
            this.state = state;
            if (state == State.CAPTURED) {
                taken = amount;
            }
        }
    }

    private record Request(String operation, String target, Money amount) { }

    private record Done(Request request, String id) { }

    private final Map<String, Payment> payments = new ConcurrentHashMap<>();
    private final Map<String, Done> byKey = new ConcurrentHashMap<>();
    private final Set<String> declined = ConcurrentHashMap.newKeySet();
    private final AtomicLong ids = new AtomicLong();

    public void decline(String cardToken) {
        declined.add(cardToken);
    }

    @Override
    public String authorize(String idempotencyKey, String cardToken, Money amount) {
        return once(idempotencyKey, new Request("authorize", cardToken, amount), () -> {
            requireAccepted(cardToken);
            return open("auth-", new Payment(cardToken, amount, State.AUTHORIZED));
        });
    }

    @Override
    public void capture(String authorizationId, Money amount) {
        Payment payment = payment(authorizationId);
        synchronized (payment) {
            if (payment.state == State.CAPTURED && payment.taken.equals(amount)) {
                return;
            }
            if (payment.state != State.AUTHORIZED) {
                throw new RideSharingException("Cannot capture a payment that is " + payment.state);
            }
            if (amount.isGreaterThan(payment.amount)) {
                throw new RideSharingException("Cannot capture " + amount + ": only " + payment.amount + " is held");
            }
            payment.taken = amount;
            payment.state = State.CAPTURED;
        }
    }

    @Override
    public void voidAuthorization(String authorizationId) {
        Payment payment = payment(authorizationId);
        synchronized (payment) {
            if (payment.state == State.CAPTURED) {
                throw new RideSharingException("Payment already captured; refund it instead");
            }
            payment.state = State.VOIDED;
        }
    }

    @Override
    public String charge(String idempotencyKey, String cardToken, Money amount) {
        return once(idempotencyKey, new Request("charge", cardToken, amount), () -> {
            requireAccepted(cardToken);
            return open("pay-", new Payment(cardToken, amount, State.CAPTURED));
        });
    }

    @Override
    public void refund(String idempotencyKey, String paymentId, Money amount) {
        once(idempotencyKey, new Request("refund", paymentId, amount), () -> {
            Payment payment = payment(paymentId);
            synchronized (payment) {
                if (payment.state != State.CAPTURED) {
                    throw new RideSharingException("Only money that was taken can be refunded");
                }
                if (payment.refunded.plus(amount).isGreaterThan(payment.taken)) {
                    throw new RideSharingException("Refunds cannot exceed the " + payment.taken + " taken");
                }
                payment.refunded = payment.refunded.plus(amount);
            }
            return "refund-" + ids.incrementAndGet();
        });
    }

    public State state(String paymentId) {
        Payment payment = payment(paymentId);
        synchronized (payment) {
            return payment.state;
        }
    }

    /** The amount authorised or charged. */
    public Money amount(String paymentId) {
        return payment(paymentId).amount;
    }

    /** What a capture or charge actually took. */
    public Money taken(String paymentId) {
        Payment payment = payment(paymentId);
        synchronized (payment) {
            return payment.taken;
        }
    }

    /** Money taken from the card and not given back. */
    public Money netCharged(String cardToken) {
        Money net = Money.ZERO;
        for (Payment payment : payments.values()) {
            synchronized (payment) {
                if (payment.cardToken.equals(cardToken)) {
                    net = net.plus(payment.taken).minus(payment.refunded);
                }
            }
        }
        return net;
    }

    /** Holds still open on the card. */
    public long openHolds(String cardToken) {
        return payments.values().stream()
                .filter(payment -> payment.cardToken.equals(cardToken))
                .filter(payment -> state(payment) == State.AUTHORIZED)
                .count();
    }

    private State state(Payment payment) {
        synchronized (payment) {
            return payment.state;
        }
    }

    private String open(String prefix, Payment payment) {
        String id = prefix + ids.incrementAndGet();
        payments.put(id, payment);
        return id;
    }

    private void requireAccepted(String cardToken) {
        if (declined.contains(cardToken)) {
            throw new PaymentDeclinedException();
        }
    }

    /** Runs {@code action} once per key; a failure is not remembered, so the key can be retried. */
    private String once(String key, Request request, Supplier<String> action) {
        synchronized (byKey) {
            Done done = byKey.get(key);
            if (done != null) {
                if (!done.request().equals(request)) {
                    throw new RideSharingException("Payment key " + key + " was already used for a different request");
                }
                return done.id();
            }
            String id = action.get();
            byKey.put(key, new Done(request, id));
            return id;
        }
    }

    private Payment payment(String id) {
        Payment payment = payments.get(id);
        if (payment == null) {
            throw new RideSharingException("Unknown payment " + id);
        }
        return payment;
    }
}
