package com.lld.hotel.booking;

import java.time.LocalDate;
import java.util.List;

/** What the night audit did when it closed a business day. */
public record AuditReport(LocalDate businessDate, int nightsPosted, int holdsExpired, List<String> noShows,
                          List<String> relocated, List<String> overstays, List<String> repairsExtended,
                          List<String> failures) {

    public AuditReport {
        noShows = List.copyOf(noShows);
        relocated = List.copyOf(relocated);
        overstays = List.copyOf(overstays);
        repairsExtended = List.copyOf(repairsExtended);
        failures = List.copyOf(failures);
    }
}
