package com.lld.airline.reservation;

import com.lld.airline.model.Money;

import java.util.List;

/** What happened when a gate closed; the lists hold booking locators. */
public record GateReport(String flightId, int boarded, List<String> upgraded, List<String> volunteers,
                         List<String> denied, List<String> noShows, Money compensation) {
}
