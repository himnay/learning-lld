package com.lld.bookstore.support;

import com.lld.bookstore.model.Money;
import com.lld.bookstore.order.Charge;
import com.lld.bookstore.order.PaymentGateway;
import com.lld.bookstore.order.PaymentUnavailableException;

import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;

/**
 * An in-memory card processor: idempotent by key, declines cards it is told to, and refuses to refund more than a
 * charge took, so a double refund fails loudly in tests. Like a real processor it refuses a key reused with a
 * different amount. It can also fail on demand, before or after taking the money, and run an action in the middle of
 * a charge, as if another request ran while the card was being charged.
 */
public final class FakePayments implements PaymentGateway {

    private record Taken(String customerId, Money amount) {
    }

    private final Map<String, Charge> byKey = new ConcurrentHashMap<>();
    private final Map<String, Taken> charges = new ConcurrentHashMap<>();
    private final Map<String, Money> refundedByCharge = new ConcurrentHashMap<>();
    private final Map<String, Money> refundsByKey = new ConcurrentHashMap<>();
    private final Map<String, String> declined = new ConcurrentHashMap<>();
    private final AtomicInteger sequence = new AtomicInteger();
    private final AtomicInteger calls = new AtomicInteger();
    private final Map<String, Money> amountByKey = new ConcurrentHashMap<>();
    private final AtomicInteger failures = new AtomicInteger();
    private volatile boolean failAfterCharging;
    private volatile boolean refundsDown;
    private final AtomicReference<Runnable> duringNextCharge = new AtomicReference<>();

    public void decline(String customerId, String reason) {
        declined.put(customerId, reason);
    }

    public void approve(String customerId) {
        declined.remove(customerId);
    }

    /**
     * The next {@code count} charges throw {@link PaymentUnavailableException}. With {@code afterCharging} each card is
     * charged first and only the answer is lost, as when a timeout hides a success.
     */
    public void failNext(int count, boolean afterCharging) {
        failAfterCharging = afterCharging;
        failures.set(count);
    }

    /** While down, money cannot be given back. */
    public void setRefundsDown(boolean down) {
        refundsDown = down;
    }

    /** Runs {@code action} inside the next charge, before the processor decides. */
    public void duringNextCharge(Runnable action) {
        duringNextCharge.set(action);
    }

    @Override
    public Charge charge(String key, String customerId, Money amount) {
        Runnable action = duringNextCharge.getAndSet(null);
        if (action != null) {
            action.run();
        }
        boolean fail = failures.getAndUpdate(n -> Math.max(0, n - 1)) > 0;
        if (fail && !failAfterCharging) {
            throw new PaymentUnavailableException("The card processor is unreachable");
        }
        Money first = amountByKey.putIfAbsent(key, amount);
        if (first != null && !first.equals(amount)) {
            throw new IllegalStateException("Key " + key + " was used for " + first + " and again for " + amount);
        }
        Charge charge = byKey.computeIfAbsent(key, k -> {
            calls.incrementAndGet();
            String reason = declined.get(customerId);
            if (reason != null) {
                return new Charge(null, false, reason);
            }
            String id = "CH-" + sequence.incrementAndGet();
            charges.put(id, new Taken(customerId, amount));
            return new Charge(id, true, null);
        });
        if (fail) {
            throw new PaymentUnavailableException("The card processor timed out");
        }
        return charge;
    }

    @Override
    public synchronized void undo(String chargeKey) {
        requireRefundsUp();
        Charge charge = byKey.get(chargeKey);
        if (charge != null && charge.approved() && !refundsByKey.containsKey("undo-" + chargeKey)) {
            refund("undo-" + chargeKey, charge.id(), charges.get(charge.id()).amount());
        }
    }

    @Override
    public synchronized void refund(String key, String chargeId, Money amount) {
        requireRefundsUp();
        if (refundsByKey.containsKey(key)) {
            return;
        }
        Taken taken = charges.get(chargeId);
        if (taken == null) {
            throw new IllegalStateException("No charge " + chargeId);
        }
        Money after = refundedByCharge.getOrDefault(chargeId, Money.ZERO).plus(amount);
        if (after.compareTo(taken.amount()) > 0) {
            throw new IllegalStateException("Refunds of " + after + " exceed charge " + chargeId + " of " + taken.amount());
        }
        refundedByCharge.put(chargeId, after);
        refundsByKey.put(key, amount);
    }

    private void requireRefundsUp() {
        if (refundsDown) {
            throw new PaymentUnavailableException("The card processor is unreachable");
        }
    }

    /** Distinct charge attempts (retries with the same key are not counted). */
    public int attempts() {
        return calls.get();
    }

    public Money charged(String customerId) {
        return charges.values().stream().filter(t -> t.customerId().equals(customerId)).map(Taken::amount)
                .reduce(Money.ZERO, Money::plus);
    }

    public Money refunded() {
        return refundedByCharge.values().stream().reduce(Money.ZERO, Money::plus);
    }

    /** Everything charged minus everything refunded. */
    public Money net() {
        return charges.values().stream().map(Taken::amount).reduce(Money.ZERO, Money::plus).minus(refunded());
    }
}
