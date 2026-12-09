package com.lld.airline.reservation;

import com.lld.airline.flight.FlightInventory;
import com.lld.airline.flight.Pricing;
import com.lld.airline.model.Cabin;
import com.lld.airline.model.Money;
import com.lld.airline.model.Passenger;
import com.lld.airline.model.PassengerType;
import com.lld.airline.search.PricedLeg;

import java.time.LocalDate;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * One flight of a booking. The fare class and its rules are frozen when sold, as on a ticket. {@code bucket} is the
 * inventory class actually holding the seats: the same class when sold normally, the top class after a rebooking or
 * an upgrade. Guarded by the booking's lock; inventory changes also hold the flight's lock.
 */
final class Segment {

    final FlightInventory flight;
    final char fareClass;
    final boolean refundable;
    final Map<String, Money> fares;
    final Map<String, Money> taxes;
    final int seated;
    final int infants;
    final Map<String, String> seats = new LinkedHashMap<>();
    Cabin cabin;
    int bucket;
    boolean active;
    CouponStatus status = CouponStatus.OPEN;
    int checkInSequence;
    boolean volunteer;

    private Segment(FlightInventory flight, Cabin cabin, char fareClass, int bucket, boolean refundable,
                    Map<String, Money> fares, Map<String, Money> taxes, List<Passenger> party) {
        this.flight = flight;
        this.cabin = cabin;
        this.fareClass = fareClass;
        this.bucket = bucket;
        this.refundable = refundable;
        this.fares = Map.copyOf(fares);
        this.taxes = Map.copyOf(taxes);
        LocalDate date = flight.flight().date();
        int seatedCount = (int) party.stream().filter(passenger -> passenger.typeOn(date).needsSeat()).count();
        this.seated = seatedCount;
        this.infants = party.size() - seatedCount;
    }

    static Segment priced(FlightInventory flight, PricedLeg leg, List<Passenger> party, Pricing pricing) {
        LocalDate date = flight.flight().date();
        Map<String, Money> fares = new LinkedHashMap<>();
        Map<String, Money> taxes = new LinkedHashMap<>();
        for (Passenger passenger : party) {
            PassengerType type = passenger.typeOn(date);
            fares.put(passenger.id(), pricing.fare(leg.adultFare(), type));
            taxes.put(passenger.id(), pricing.tax(type));
        }
        return new Segment(flight, leg.cabin(), leg.fareClass(), flight.cabin(leg.cabin()).indexOf(leg.fareClass()),
                leg.refundable(), fares, taxes, party);
    }

    static Segment rebooked(FlightInventory flight, Cabin cabin, char fareClass, boolean refundable,
                            Map<String, Money> fares, Map<String, Money> taxes, List<Passenger> party) {
        return new Segment(flight, cabin, fareClass, 0, refundable, fares, taxes, party);
    }

    Money fareTotal() {
        return fares.values().stream().reduce(Money.ZERO, Money::plus);
    }

    Money taxTotal() {
        return taxes.values().stream().reduce(Money.ZERO, Money::plus);
    }

    Money value() {
        return fareTotal().plus(taxTotal());
    }

    Money farePerSeat() {
        return new Money(fareTotal().cents() / Math.max(1, seated));
    }
}
