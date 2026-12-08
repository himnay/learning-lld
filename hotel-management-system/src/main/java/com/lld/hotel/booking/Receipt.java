package com.lld.hotel.booking;

import com.lld.hotel.model.Money;

import java.util.List;

/** The settled folio handed to the guest at check-out. */
public record Receipt(String bookingId, String roomNumber, List<Folio.Entry> entries, Money paidAtCheckOut) {

    public Receipt {
        entries = List.copyOf(entries);
    }
}
