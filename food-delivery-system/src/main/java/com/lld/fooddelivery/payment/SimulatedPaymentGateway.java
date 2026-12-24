package com.lld.fooddelivery.payment;

import com.lld.fooddelivery.FoodDeliveryException;
import com.lld.fooddelivery.model.Money;

import java.util.HashSet;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;

/**
 * In-memory gateway with the rules of a real one: every call can be repeated without a second effect, capture
 * at most the hold, refunds at most the capture. Declines are not cached, so a retry after fixing the
 * card can succeed.
 */
public final class SimulatedPaymentGateway implements PaymentGateway {

    public enum State { AUTHORIZED, CAPTURED, VOIDED }

    private static final class Hold {
        final Money amount;
        State state = State.AUTHORIZED;
        Money captured = Money.ZERO;
        Money refunded = Money.ZERO;
        final Set<String> refundKeys = new HashSet<>();

        Hold(Money amount) {
            this.amount = amount;
        }
    }

    private final Map<String, Authorization> byKey = new ConcurrentHashMap<>();
    private final Map<String, Hold> holds = new ConcurrentHashMap<>();
    private final AtomicLong ids = new AtomicLong();
    private final AtomicInteger authorizeCalls = new AtomicInteger();
    private volatile boolean declineAll;
    private final AtomicInteger capturesToFail = new AtomicInteger();

    public void setDeclineAll(boolean declineAll) {
        this.declineAll = declineAll;
    }

    /** Simulates a gateway outage: the next {@code count} captures fail with a timeout. */
    public void failNextCaptures(int count) {
        capturesToFail.set(count);
    }

    @Override
    public Authorization authorize(String idempotencyKey, String customerId, Money amount) {
        if (declineAll) {
            authorizeCalls.incrementAndGet();
            return new Authorization(null, amount, false, "card declined");
        }
        return byKey.computeIfAbsent(idempotencyKey, key -> {
            authorizeCalls.incrementAndGet();
            String id = "auth-" + ids.incrementAndGet();
            holds.put(id, new Hold(amount));
            return new Authorization(id, amount, true, null);
        });
    }

    @Override
    public void capture(String authorizationId, Money amount) {
        Hold hold = hold(authorizationId);
        if (capturesToFail.getAndUpdate(n -> Math.max(0, n - 1)) > 0) {
            throw new IllegalStateException("Payment gateway timed out");
        }
        synchronized (hold) {
            if (hold.state == State.CAPTURED && hold.captured.equals(amount)) {
                return; // a retry of a capture that already went through
            }
            if (hold.state != State.AUTHORIZED) {
                throw new FoodDeliveryException("Cannot capture a payment that is " + hold.state);
            }
            if (amount.isGreaterThan(hold.amount)) {
                throw new FoodDeliveryException("Cannot capture " + amount + ": only " + hold.amount + " is held");
            }
            hold.captured = amount;
            hold.state = State.CAPTURED;
        }
    }

    @Override
    public void voidAuthorization(String authorizationId) {
        Hold hold = hold(authorizationId);
        synchronized (hold) {
            if (hold.state == State.CAPTURED) {
                throw new FoodDeliveryException("Payment already captured; refund it instead");
            }
            hold.state = State.VOIDED;
        }
    }

    @Override
    public void refund(String idempotencyKey, String authorizationId, Money amount) {
        Hold hold = hold(authorizationId);
        synchronized (hold) {
            if (hold.refundKeys.contains(idempotencyKey)) {
                return; // a retry of a refund that already went through
            }
            if (hold.state != State.CAPTURED) {
                throw new FoodDeliveryException("Only captured payments can be refunded");
            }
            if (hold.refunded.plus(amount).isGreaterThan(hold.captured)) {
                throw new FoodDeliveryException("Refunds cannot exceed the captured " + hold.captured);
            }
            hold.refunded = hold.refunded.plus(amount);
            hold.refundKeys.add(idempotencyKey);
        }
    }

    public State state(String authorizationId) {
        Hold hold = hold(authorizationId);
        synchronized (hold) {
            return hold.state;
        }
    }

    public Money captured(String authorizationId) {
        Hold hold = hold(authorizationId);
        synchronized (hold) {
            return hold.captured;
        }
    }

    public Money refunded(String authorizationId) {
        Hold hold = hold(authorizationId);
        synchronized (hold) {
            return hold.refunded;
        }
    }

    public int authorizeCalls() {
        return authorizeCalls.get();
    }

    private Hold hold(String authorizationId) {
        Hold hold = holds.get(authorizationId);
        if (hold == null) {
            throw new FoodDeliveryException("Unknown authorisation " + authorizationId);
        }
        return hold;
    }
}
