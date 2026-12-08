package com.lld.hotel.pricing;

import com.lld.hotel.model.DateRange;
import com.lld.hotel.model.Money;
import com.lld.hotel.model.RoomType;

import java.time.LocalDate;
import java.util.Collection;
import java.util.Collections;
import java.util.HashSet;
import java.util.SortedMap;
import java.util.TreeMap;

/**
 * The price of every night of a stay. Tax is worked out and rounded per night, so the nights the night audit
 * posts to the folio add up to exactly the total the guest was quoted. A quote is locked into a booking when
 * it is held, so later demand changes do not alter what the guest agreed to.
 */
public record Quote(RoomType type, DateRange stay, RatePlan plan, SortedMap<LocalDate, Night> nights) {

    public record Night(Money rate, Money tax) {

        public Money total() {
            return rate.plus(tax);
        }
    }

    public Quote {
        nights = Collections.unmodifiableSortedMap(new TreeMap<>(nights));
        if (!nights.keySet().equals(new HashSet<>(stay.nights()))) {
            throw new IllegalArgumentException("A quote prices every night of the stay and nothing else");
        }
    }

    public Night night(LocalDate date) {
        Night night = nights.get(date);
        if (night == null) {
            throw new IllegalArgumentException(date + " is not a night of " + stay);
        }
        return night;
    }

    public Night firstNight() {
        return nights.get(nights.firstKey());
    }

    public Money rooms() {
        return nights.values().stream().map(Night::rate).reduce(Money.ZERO, Money::plus);
    }

    public Money tax() {
        return nights.values().stream().map(Night::tax).reduce(Money.ZERO, Money::plus);
    }

    public Money total() {
        return rooms().plus(tax());
    }

    public Money totalFor(Collection<LocalDate> dates) {
        return dates.stream().map(date -> night(date).total()).reduce(Money.ZERO, Money::plus);
    }

    /** This stay followed by {@code later}, which must start on this stay's check-out date. */
    public Quote extendedBy(Quote later) {
        if (!later.stay().checkIn().equals(stay.checkOut())) {
            throw new IllegalArgumentException("An extension starts on the check-out date");
        }
        SortedMap<LocalDate, Night> all = new TreeMap<>(nights);
        all.putAll(later.nights());
        return new Quote(type, new DateRange(stay.checkIn(), later.stay().checkOut()), plan, all);
    }

    /** The same stay cut short to leave on {@code checkOut}. */
    public Quote endingOn(LocalDate checkOut) {
        DateRange shorter = new DateRange(stay.checkIn(), checkOut);
        return new Quote(type, shorter, plan, nights.headMap(checkOut));
    }

    /** The same nights and prices held on another room type (an upgrade keeps the price agreed). */
    public Quote on(RoomType other) {
        return new Quote(other, stay, plan, nights);
    }
}
