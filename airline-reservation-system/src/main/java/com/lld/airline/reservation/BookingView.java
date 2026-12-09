package com.lld.airline.reservation;

import com.lld.airline.model.Money;
import com.lld.airline.model.Passenger;

import java.time.Instant;
import java.util.List;
import java.util.Map;

/** A consistent snapshot of a booking, taken under its lock. */
public record BookingView(String locator, BookingStatus status, List<Passenger> passengers, List<SegmentView> segments,
                          Money total, Money paid, Money refunded, Money compensation, Instant holdUntil,
                          Map<String, String> tickets, List<String> history) {

    public SegmentView segment(String flightId) {
        return segments.stream().filter(segment -> segment.flightId().equals(flightId)).findFirst()
                .orElseThrow(() -> new IllegalArgumentException("Flight " + flightId + " is not in booking " + locator));
    }

    /** The flights the booking holds seats on, in order. */
    public List<String> flightIds() {
        return segments.stream().filter(SegmentView::active).map(SegmentView::flightId).toList();
    }

    public String seatOf(String flightId, String passengerId) {
        return segment(flightId).seats().get(passengerId);
    }
}
