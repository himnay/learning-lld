package com.lld.airline.reservation;

import com.lld.airline.model.Cabin;
import com.lld.airline.model.Money;
import com.lld.airline.model.Traveler;
import com.lld.airline.search.Itinerary;

import java.util.List;

/**
 * A request to book (or waitlist) these flights in one cabin for these travellers, at no more than
 * {@code acceptedTotal}. The key makes retries safe: the same key always means the same booking.
 */
public record BookingRequest(String key, List<String> flightIds, Cabin cabin, List<Traveler> travellers,
                             Money acceptedTotal) {

    public BookingRequest {
        flightIds = List.copyOf(flightIds);
        travellers = List.copyOf(travellers);
        if (cabin == null || acceptedTotal == null) {
            throw new IllegalArgumentException("A booking request needs a cabin and an accepted total");
        }
    }

    public static BookingRequest of(String key, Itinerary itinerary, List<Traveler> travellers) {
        return new BookingRequest(key, itinerary.flightIds(), itinerary.cabin(), travellers, itinerary.total());
    }

    public BookingRequest accepting(Money total) {
        return new BookingRequest(key, flightIds, cabin, travellers, total);
    }

    /** What the request asks for, without the price: a retry after a price change is the same request. */
    String fingerprint() {
        return flightIds + "|" + cabin + "|" + travellers;
    }
}
