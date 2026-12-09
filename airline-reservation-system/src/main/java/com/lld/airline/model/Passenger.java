package com.lld.airline.model;

import com.lld.airline.ReservationException;

import java.time.LocalDate;
import java.time.Period;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;

/** A traveller on a booking, known there by an id such as "P1". */
public record Passenger(String id, String name, LocalDate birthDate, Tier tier) {

    /** The most travellers one booking may hold, as in most reservation systems. */
    public static final int MAX_PARTY = 9;

    /** Numbers the travellers P1, P2, ... in the order given. */
    public static List<Passenger> from(List<Traveler> travellers) {
        List<Passenger> passengers = new ArrayList<>();
        for (int i = 0; i < travellers.size(); i++) {
            Traveler traveler = travellers.get(i);
            passengers.add(new Passenger("P" + (i + 1), traveler.name(), traveler.birthDate(), traveler.tier()));
        }
        return List.copyOf(passengers);
    }

    public int ageOn(LocalDate date) {
        return Period.between(birthDate, date).getYears();
    }

    /** The age on the day of each flight decides the type, so an infant who turns two during a trip needs a seat home. */
    public PassengerType typeOn(LocalDate date) {
        return PassengerType.forAge(ageOn(date));
    }

    /** Checks the party can fly on {@code date}: 1 to 9 people, an adult with any children, a lap for every infant. */
    public static void checkParty(List<Passenger> party, LocalDate date) {
        if (party.isEmpty() || party.size() > MAX_PARTY) {
            throw new ReservationException("A booking holds 1 to " + MAX_PARTY + " travellers");
        }
        Set<String> seen = new HashSet<>();
        int adults = 0;
        int infants = 0;
        for (Passenger passenger : party) {
            if (!seen.add(passenger.name().strip().toLowerCase(Locale.ROOT) + "/" + passenger.birthDate())) {
                throw new ReservationException("The same traveller appears twice: " + passenger.name());
            }
            if (passenger.birthDate().isAfter(date)) {
                throw new ReservationException(passenger.name() + " is born after the flight");
            }
            switch (passenger.typeOn(date)) {
                case ADULT -> adults++;
                case INFANT -> infants++;
                case CHILD -> { }
            }
        }
        if (adults == 0) {
            throw new ReservationException("Children under 12 must travel with an adult");
        }
        if (infants > adults) {
            throw new ReservationException("Each infant needs an adult's lap: " + infants + " infants but " + adults
                    + (adults == 1 ? " adult" : " adults"));
        }
    }
}
