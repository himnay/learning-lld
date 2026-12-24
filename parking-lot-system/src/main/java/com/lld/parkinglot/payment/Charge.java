package com.lld.parkinglot.payment;

import java.math.BigDecimal;
import java.time.Instant;

/** One attempt to take money for a ticket: how, how much, and the exit time it was worked out for. */
public record Charge(PaymentMode mode, BigDecimal amount, Instant exitTime) {
}
