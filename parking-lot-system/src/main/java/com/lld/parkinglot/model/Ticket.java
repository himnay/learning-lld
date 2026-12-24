package com.lld.parkinglot.model;

import com.lld.parkinglot.payment.Charge;

import java.time.Instant;
import java.util.Objects;
import java.util.Optional;
import java.util.concurrent.atomic.AtomicReference;

/** Issued at entry. Status changes only through compare-and-set, which makes checkout idempotent. */
public final class Ticket {

    private final String id;
    private final Vehicle vehicle;
    private final ParkingSpot spot;
    private final Instant entryTime;
    private final int tariffVersion;
    private final AtomicReference<TicketStatus> status = new AtomicReference<>(TicketStatus.ACTIVE);
    private volatile Receipt receipt;
    private volatile Charge unansweredCharge;

    /**
     * @param tariffVersion pricing version in force at entry. A rate change at noon must not
     *                      re-price a car that came in at 9, so the ticket remembers its tariff.
     */
    public Ticket(String id, Vehicle vehicle, ParkingSpot spot, Instant entryTime, int tariffVersion) {
        this.id = Objects.requireNonNull(id, "id");
        this.vehicle = Objects.requireNonNull(vehicle, "vehicle");
        this.spot = Objects.requireNonNull(spot, "spot");
        this.entryTime = Objects.requireNonNull(entryTime, "entryTime");
        this.tariffVersion = tariffVersion;
    }

    public int tariffVersion() {
        return tariffVersion;
    }

    public boolean compareAndSetStatus(TicketStatus expected, TicketStatus next) {
        return status.compareAndSet(expected, next);
    }

    /**
     * Writes the receipt before flipping the status. Both fields are volatile, so any thread that
     * reads PAID is guaranteed to also see the receipt (happens-before).
     */
    public void markPaid(Receipt paid) {
        this.receipt = Objects.requireNonNull(paid, "receipt");
        if (!status.compareAndSet(TicketStatus.PROCESSING, TicketStatus.PAID)) {
            throw new IllegalStateException("Ticket " + id + " is not being processed");
        }
    }

    /** A charge the payment provider never answered. Only the gate that is processing the ticket touches it. */
    public Optional<Charge> unansweredCharge() {
        return Optional.ofNullable(unansweredCharge);
    }

    public void setUnansweredCharge(Charge charge) {
        this.unansweredCharge = charge;
    }

    public String id() {
        return id;
    }

    public Vehicle vehicle() {
        return vehicle;
    }

    public ParkingSpot spot() {
        return spot;
    }

    public Instant entryTime() {
        return entryTime;
    }

    public TicketStatus status() {
        return status.get();
    }

    public Optional<Receipt> receipt() {
        return Optional.ofNullable(receipt);
    }

    @Override
    public String toString() {
        return "Ticket[" + id + ", " + vehicle.licensePlate() + " @ " + spot.id() + ", " + status.get() + "]";
    }
}
