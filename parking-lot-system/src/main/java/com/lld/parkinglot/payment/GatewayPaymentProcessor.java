package com.lld.parkinglot.payment;

import java.math.BigDecimal;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Predicate;

/**
 * Simulated card/UPI gateway that honours idempotency keys the way Stripe or Razorpay do:
 * a successful charge is cached per key, so a retry returns the same transaction.
 * Declines are not cached, so the driver can retry the same ticket with another card.
 */
public final class GatewayPaymentProcessor implements PaymentProcessor {

    private final PaymentMode mode;
    private final Predicate<BigDecimal> authorizer;
    private final Map<String, PaymentResult> processed = new ConcurrentHashMap<>();
    private final AtomicInteger charges = new AtomicInteger();

    public GatewayPaymentProcessor(PaymentMode mode, Predicate<BigDecimal> authorizer) {
        if (mode == PaymentMode.CASH) {
            throw new IllegalArgumentException("Use CashPaymentProcessor for cash");
        }
        this.mode = mode;
        this.authorizer = Objects.requireNonNull(authorizer, "authorizer");
    }

    @Override
    public PaymentMode mode() {
        return mode;
    }

    @Override
    public PaymentResult pay(String idempotencyKey, BigDecimal amount) {
        // computeIfAbsent makes "look up key, else charge" atomic per key.
        PaymentResult result = processed.computeIfAbsent(idempotencyKey, key -> charge(amount));
        if (!result.success()) {
            processed.remove(idempotencyKey, result);
        }
        return result;
    }

    private PaymentResult charge(BigDecimal amount) {
        if (!authorizer.test(amount)) {
            return PaymentResult.failure("Declined by issuer");
        }
        charges.incrementAndGet();
        return PaymentResult.success("TXN-" + UUID.randomUUID());
    }

    /** Number of times money actually moved. */
    public int chargeCount() {
        return charges.get();
    }
}
