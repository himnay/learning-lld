package com.lld.hotel.booking;

import com.lld.hotel.model.DateRange;
import com.lld.hotel.model.Guest;
import com.lld.hotel.pricing.RatePlan;

import java.util.Collections;
import java.util.Map;
import java.util.Objects;
import java.util.SortedMap;
import java.util.TreeMap;

/** Several rooms for the same stay, held all or nothing: {@code rooms} maps room type code to how many. */
public record GroupRequest(String idempotencyKey, Guest guest, DateRange stay, RatePlan plan,
                           SortedMap<String, Integer> rooms) {

    public GroupRequest {
        Objects.requireNonNull(idempotencyKey, "idempotencyKey");
        Objects.requireNonNull(guest, "guest");
        Objects.requireNonNull(stay, "stay");
        Objects.requireNonNull(plan, "plan");
        if (rooms.isEmpty() || rooms.values().stream().anyMatch(count -> count < 1)) {
            throw new IllegalArgumentException("A group asks for at least one room of each type it names");
        }
        rooms = Collections.unmodifiableSortedMap(new TreeMap<>(rooms));
    }

    public static GroupRequest of(String idempotencyKey, Guest guest, DateRange stay, RatePlan plan,
                                  Map<String, Integer> rooms) {
        return new GroupRequest(idempotencyKey, guest, stay, plan, new TreeMap<>(rooms));
    }
}
