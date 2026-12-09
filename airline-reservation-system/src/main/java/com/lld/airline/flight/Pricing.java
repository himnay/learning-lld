package com.lld.airline.flight;

import com.lld.airline.model.Money;
import com.lld.airline.model.PassengerType;

/** What each traveller pays for a flight: a share of the adult fare by type, plus taxes for anyone in a seat. */
public record Pricing(Money taxPerFlight, int childPercent, int infantPercent) {

    public Pricing {
        if (childPercent < 0 || childPercent > 100 || infantPercent < 0 || infantPercent > 100) {
            throw new IllegalArgumentException("Child and infant fares are 0 to 100 percent of the adult fare");
        }
    }

    public Money fare(Money adultFare, PassengerType type) {
        return switch (type) {
            case ADULT -> adultFare;
            case CHILD -> adultFare.percent(childPercent);
            case INFANT -> adultFare.percent(infantPercent);
        };
    }

    public Money tax(PassengerType type) {
        return type == PassengerType.INFANT ? Money.ZERO : taxPerFlight;
    }
}
