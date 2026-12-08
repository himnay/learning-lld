package com.lld.ridesharing.model;

/** What the rider asks for. */
public enum RideType {
    ECONOMY("Economy", 4),
    XL("XL", 6),
    PREMIUM("Premium", 4);

    private final String label;
    private final int seats;

    RideType(String label, int seats) {
        this.label = label;
        this.seats = seats;
    }

    public String label() {
        return label;
    }

    public int seats() {
        return seats;
    }
}
