package com.lld.airline.search;

import com.lld.airline.model.Cabin;
import com.lld.airline.model.Traveler;

import java.time.LocalDate;
import java.util.List;

/** Trips from one airport to another leaving on a local date at the origin, for these travellers, in one cabin. */
public record SearchRequest(String origin, String destination, LocalDate date, Cabin cabin, List<Traveler> travellers) {

    public SearchRequest {
        travellers = List.copyOf(travellers);
    }
}
