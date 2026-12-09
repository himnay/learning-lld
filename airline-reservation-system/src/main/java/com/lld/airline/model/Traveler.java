package com.lld.airline.model;

import java.time.LocalDate;

/** Someone to book: the name on their passport, their birth date (for age rules) and their status. */
public record Traveler(String name, LocalDate birthDate, Tier tier) {

    public Traveler {
        if (name == null || name.isBlank()) {
            throw new IllegalArgumentException("A traveller needs a name");
        }
        if (birthDate == null || tier == null) {
            throw new IllegalArgumentException("A traveller needs a birth date and a tier");
        }
    }
}
