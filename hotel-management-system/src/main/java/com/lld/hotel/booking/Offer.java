package com.lld.hotel.booking;

import com.lld.hotel.model.RoomType;
import com.lld.hotel.pricing.Quote;

import java.util.List;

/**
 * A search result: a room type that fits the party with rooms left on every night, priced per rate plan,
 * cheapest first. A snapshot, not a promise: only a hold reserves a room and locks its price.
 */
public record Offer(RoomType type, int roomsLeft, List<Quote> prices) {

    public Offer {
        prices = List.copyOf(prices);
    }

    public Quote cheapest() {
        return prices.getFirst();
    }
}
