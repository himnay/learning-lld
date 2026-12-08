package com.lld.hotel.booking;

import com.lld.hotel.model.DateRange;
import com.lld.hotel.model.Feature;
import com.lld.hotel.model.Guest;
import com.lld.hotel.pricing.RatePlan;

import java.util.Objects;
import java.util.Set;

/**
 * A request to hold one room. The idempotency key comes from the client: retrying the same request with the
 * same key returns the first booking instead of holding a second room.
 */
public record HoldRequest(String idempotencyKey, Guest guest, String roomType, DateRange stay, RatePlan plan,
                          int guests, Set<Feature> preferences) {

    public HoldRequest {
        Objects.requireNonNull(idempotencyKey, "idempotencyKey");
        Objects.requireNonNull(guest, "guest");
        Objects.requireNonNull(roomType, "roomType");
        Objects.requireNonNull(stay, "stay");
        Objects.requireNonNull(plan, "plan");
        if (guests < 1) {
            throw new IllegalArgumentException("A booking is for at least one guest");
        }
        preferences = Set.copyOf(preferences);
    }

    public static HoldRequest of(String idempotencyKey, Guest guest, String roomType, DateRange stay, RatePlan plan) {
        return new HoldRequest(idempotencyKey, guest, roomType, stay, plan, 1, Set.of());
    }

    public HoldRequest forGuests(int count) {
        return new HoldRequest(idempotencyKey, guest, roomType, stay, plan, count, preferences);
    }

    public HoldRequest preferring(Feature... features) {
        return new HoldRequest(idempotencyKey, guest, roomType, stay, plan, guests, Set.of(features));
    }
}
