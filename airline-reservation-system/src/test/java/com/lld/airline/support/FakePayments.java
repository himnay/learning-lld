package com.lld.airline.support;

import com.lld.airline.model.Money;
import com.lld.airline.reservation.PaymentGateway;
import com.lld.airline.reservation.PaymentResult;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicInteger;

/** A payment provider that approves unless told to decline, and answers a repeated key with its first answer. */
public final class FakePayments implements PaymentGateway {

    private final Map<String, PaymentResult> answers = new ConcurrentHashMap<>();
    private final List<Money> charges = Collections.synchronizedList(new ArrayList<>());
    private final List<Money> refunds = Collections.synchronizedList(new ArrayList<>());
    private final Set<String> refundKeys = ConcurrentHashMap.newKeySet();
    private final AtomicInteger references = new AtomicInteger();
    private volatile int declines;
    private volatile int timeOuts;
    private volatile boolean timeOutAfterCharging;
    private volatile boolean refundTimesOut;
    private volatile Runnable duringCharge = () -> { };

    @Override
    public PaymentResult charge(String key, Money amount) {
        PaymentResult known = answers.get(key);
        if (known != null) {
            return known;
        }
        duringCharge.run();
        synchronized (this) {
            known = answers.get(key);
            if (known != null) {
                return known;
            }
            if (timeOuts > 0 && !timeOutAfterCharging) {
                timeOuts--;
                throw new IllegalStateException("The payment provider timed out");
            }
            PaymentResult result;
            if (declines > 0) {
                declines--;
                result = PaymentResult.declined();
            } else {
                result = PaymentResult.approved("PAY-" + references.incrementAndGet());
                charges.add(amount);
            }
            answers.put(key, result);
            if (timeOuts > 0) {
                timeOuts--;
                throw new IllegalStateException("The payment provider charged, but its answer was lost");
            }
            return result;
        }
    }

    @Override
    public void refund(String key, Money amount) {
        if (refundTimesOut) {
            refundTimesOut = false;
            throw new IllegalStateException("The payment provider timed out");
        }
        if (refundKeys.add(key)) {
            refunds.add(amount);
        }
    }

    public void declineNext(int count) {
        declines = count;
    }

    /** The next charge times out: before reaching the provider, or after it charged but before the answer arrived. */
    public void timeOutNext(boolean afterCharging) {
        timeOutAfterCharging = afterCharging;
        timeOuts = 1;
    }

    /** The next refund never reaches the provider. */
    public void timeOutNextRefund() {
        refundTimesOut = true;
    }

    public void duringCharge(Runnable action) {
        duringCharge = action;
    }

    public List<Money> charges() {
        synchronized (charges) {
            return List.copyOf(charges);
        }
    }

    public List<Money> refunds() {
        synchronized (refunds) {
            return List.copyOf(refunds);
        }
    }
}
