package com.lld.movieticket.model;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.List;
import java.util.Objects;
import java.util.concurrent.atomic.AtomicReference;

/** A user's claim on seats of one show. Price is locked at hold time. */
public final class Booking {

    private final String id;
    private final String userId;
    private final Show show;
    private final List<Seat> seats;
    private final BigDecimal amount;
    private final Instant createdAt;
    private final Instant holdExpiresAt;
    private final AtomicReference<BookingStatus> status = new AtomicReference<>(BookingStatus.PENDING_PAYMENT);
    private volatile boolean maybeCharged;
    private volatile String paymentReference;
    private volatile BigDecimal refundedAmount = BigDecimal.ZERO;

    public Booking(String id, String userId, Show show, List<Seat> seats, BigDecimal amount,
                   Instant createdAt, Instant holdExpiresAt) {
        this.id = Objects.requireNonNull(id, "id");
        this.userId = Objects.requireNonNull(userId, "userId");
        this.show = Objects.requireNonNull(show, "show");
        this.seats = List.copyOf(seats);
        this.amount = Objects.requireNonNull(amount, "amount");
        this.createdAt = Objects.requireNonNull(createdAt, "createdAt");
        this.holdExpiresAt = Objects.requireNonNull(holdExpiresAt, "holdExpiresAt");
    }

    public boolean compareAndSetStatus(BookingStatus expected, BookingStatus next) {
        return status.compareAndSet(expected, next);
    }

    /** Payment reference is written before the status flips, so CONFIRMED implies a reference. */
    public void markConfirmed(String reference) {
        this.paymentReference = Objects.requireNonNull(reference, "reference");
        if (!status.compareAndSet(BookingStatus.PAYMENT_IN_PROGRESS, BookingStatus.CONFIRMED)) {
            throw new IllegalStateException("Booking " + id + " is not being paid");
        }
    }

    public void setMaybeCharged(boolean maybeCharged) {
        this.maybeCharged = maybeCharged;
    }

    /** True once a charge was sent, unless the provider answered that it was declined. */
    public boolean maybeCharged() {
        return maybeCharged;
    }

    public void recordRefund(BigDecimal refund) {
        this.refundedAmount = Objects.requireNonNull(refund, "refund");
    }

    public List<String> seatIds() {
        return seats.stream().map(Seat::id).toList();
    }

    public String id() {
        return id;
    }

    public String userId() {
        return userId;
    }

    public Show show() {
        return show;
    }

    public List<Seat> seats() {
        return seats;
    }

    public BigDecimal amount() {
        return amount;
    }

    public Instant createdAt() {
        return createdAt;
    }

    public Instant holdExpiresAt() {
        return holdExpiresAt;
    }

    public BookingStatus status() {
        return status.get();
    }

    public String paymentReference() {
        return paymentReference;
    }

    public BigDecimal refundedAmount() {
        return refundedAmount;
    }

    @Override
    public String toString() {
        return "Booking[" + id + ", user=" + userId + ", seats=" + seatIds() + ", " + amount + ", " + status.get() + "]";
    }
}
