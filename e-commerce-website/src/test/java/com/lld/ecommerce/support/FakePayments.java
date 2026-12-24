package com.lld.ecommerce.support;

import com.lld.ecommerce.model.Money;
import com.lld.ecommerce.payment.Authorization;
import com.lld.ecommerce.payment.Capture;
import com.lld.ecommerce.payment.PaymentGateway;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;

/**
 * A card provider: approves unless told to decline, keeps the holds it placed, and answers a repeated key with its
 * first answer. It can also time out, before acting or after acting with the answer lost.
 */
public final class FakePayments implements PaymentGateway {

    private static final class Hold {
        final Money amount;
        Money captured = Money.ZERO;
        Money refunded = Money.ZERO;
        boolean voided;
        boolean expired;

        Hold(Money amount) {
            this.amount = amount;
        }
    }

    private final Map<String, Authorization> authorizations = new HashMap<>();
    private final Map<String, Hold> holds = new LinkedHashMap<>();
    private final Map<String, Capture> captures = new HashMap<>();
    private final Set<String> voids = new HashSet<>();
    private final Set<String> refunds = new HashSet<>();
    private final List<String> log = new ArrayList<>();
    private int ids;
    private int authorizeCalls;
    private int declines;
    private int timeOuts;
    private boolean timeOutAfterActing;

    @Override
    public synchronized Authorization authorize(String key, String customerId, Money amount) {
        authorizeCalls++;
        if (timeOuts > 0 && !timeOutAfterActing) {
            timeOuts--;
            throw new IllegalStateException("The card provider timed out");
        }
        Authorization answer = authorizations.get(key);
        if (answer == null) {
            if (declines > 0) {
                declines--;
                answer = Authorization.decline("insufficient funds");
            } else {
                String id = "AUTH-" + ++ids;
                holds.put(id, new Hold(amount));
                answer = Authorization.approve(id);
                log.add("authorize " + id + " " + amount);
            }
            authorizations.put(key, answer);
        }
        if (timeOuts > 0) {
            timeOuts--;
            throw new IllegalStateException("The card provider answered, but the answer was lost");
        }
        return answer;
    }

    @Override
    public synchronized Capture capture(String key, String authorizationId, Money amount) {
        Capture known = captures.get(key);
        if (known != null) {
            return known;
        }
        Hold hold = holds.get(authorizationId);
        Capture result;
        if (hold == null || hold.voided) {
            result = Capture.failure("the hold was released");
        } else if (hold.expired) {
            result = Capture.failure("the authorization expired");
        } else if (hold.captured.plus(amount).compareTo(hold.amount) > 0) {
            result = Capture.failure("more than the hold");
        } else {
            hold.captured = hold.captured.plus(amount);
            result = Capture.success("CAP-" + ++ids);
            log.add("capture " + authorizationId + " " + amount);
        }
        captures.put(key, result);
        return result;
    }

    @Override
    public synchronized void voidAuthorization(String key, String authorizationId) {
        if (!voids.add(key)) {
            return;
        }
        Hold hold = holds.get(authorizationId);
        if (hold != null && !hold.voided) {
            hold.voided = true;
            log.add("void " + authorizationId);
        }
    }

    @Override
    public synchronized void refund(String key, String authorizationId, Money amount) {
        if (refunds.contains(key)) {
            return;
        }
        Hold hold = holds.get(authorizationId);
        if (hold == null || hold.refunded.plus(amount).compareTo(hold.captured) > 0) {
            throw new IllegalStateException("A refund of " + amount + " is more than was captured on " + authorizationId);
        }
        refunds.add(key);
        hold.refunded = hold.refunded.plus(amount);
        log.add("refund " + authorizationId + " " + amount);
    }

    public synchronized void declineNext(int count) {
        declines = count;
    }

    /** The next {@code count} authorizations time out: before acting, or after acting with the answer lost. */
    public synchronized void timeOutNext(int count, boolean afterActing) {
        timeOuts = count;
        timeOutAfterActing = afterActing;
    }

    /** The hold can no longer be captured, as after the seven days most card holds last. */
    public synchronized void expire(String authorizationId) {
        holds.get(authorizationId).expired = true;
    }

    /** How often the shop asked for a hold, repeats of one key included. */
    public synchronized int authorizeCalls() {
        return authorizeCalls;
    }

    public synchronized int holdsPlaced() {
        return holds.size();
    }

    /** What is still held and not captured on one authorization. */
    public synchronized Money held(String authorizationId) {
        Hold hold = holds.get(authorizationId);
        return hold.voided ? Money.ZERO : hold.amount.minus(hold.captured);
    }

    public synchronized Money openHolds() {
        return holds.keySet().stream().map(this::held).reduce(Money.ZERO, Money::plus);
    }

    public synchronized Set<String> openHoldIds() {
        Set<String> open = new TreeSet<>();
        holds.forEach((id, hold) -> {
            if (!hold.voided && hold.captured.compareTo(hold.amount) < 0) {
                open.add(id);
            }
        });
        return open;
    }

    public synchronized boolean voided(String authorizationId) {
        return holds.get(authorizationId).voided;
    }

    public synchronized Money captured() {
        return holds.values().stream().map(hold -> hold.captured).reduce(Money.ZERO, Money::plus);
    }

    public synchronized Money refunded() {
        return holds.values().stream().map(hold -> hold.refunded).reduce(Money.ZERO, Money::plus);
    }

    public synchronized List<String> log() {
        return List.copyOf(log);
    }
}
