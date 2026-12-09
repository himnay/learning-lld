package com.lld.airline.search;

import com.lld.airline.flight.Flight;
import com.lld.airline.model.Cabin;
import com.lld.airline.model.Money;

/** One flight of a trip, in the class it would be sold in, with the seats left at that price and the adult fare. */
public record PricedLeg(Flight flight, Cabin cabin, char fareClass, int seatsLeft, Money adultFare, boolean refundable) {
}
