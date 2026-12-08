package com.lld.parkinglot.service;

import com.lld.parkinglot.model.Receipt;
import com.lld.parkinglot.payment.PaymentMode;

import java.math.BigDecimal;
import java.util.Objects;

/** Physical exit terminal: scan the ticket, show the fee, take payment, open the barrier. */
public final class ExitGate {

    private final String id;
    private final ParkingLot lot;

    public ExitGate(String id, ParkingLot lot) {
        this.id = Objects.requireNonNull(id, "id");
        this.lot = Objects.requireNonNull(lot, "lot");
    }

    public BigDecimal scan(String ticketId) {
        return lot.quote(ticketId);
    }

    public Receipt pay(String ticketId, PaymentMode mode) {
        return lot.checkout(ticketId, mode);
    }

    public String id() {
        return id;
    }
}
