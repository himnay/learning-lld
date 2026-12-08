package com.lld.parkinglot.model;

import java.util.Locale;
import java.util.Objects;

/** Immutable value object. Plates are normalised so "ka-01 " and "KA-01" are the same car. */
public record Vehicle(String licensePlate, VehicleType type) {

    public Vehicle {
        Objects.requireNonNull(type, "type");
        licensePlate = normalizePlate(licensePlate);
    }

    public static String normalizePlate(String plate) {
        Objects.requireNonNull(plate, "licensePlate");
        String normalized = plate.trim().toUpperCase(Locale.ROOT);
        if (normalized.isEmpty()) {
            throw new IllegalArgumentException("licensePlate must not be blank");
        }
        return normalized;
    }
}
