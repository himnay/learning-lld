package com.lld.parkinglot.model;

import com.lld.parkinglot.payment.PaymentMode;

import java.math.BigDecimal;
import java.time.Duration;
import java.time.Instant;

/** Immutable proof of payment, returned again on every retried checkout. */
public record Receipt(
        String ticketId,
        String licensePlate,
        String spotId,
        Instant entryTime,
        Instant exitTime,
        BigDecimal amount,
        PaymentMode paymentMode,
        String paymentReference) {

    public Duration duration() {
        return Duration.between(entryTime, exitTime);
    }
}
