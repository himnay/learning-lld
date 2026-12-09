package com.lld.airline.model;

public enum Cabin {
    BUSINESS("Business"),
    ECONOMY("Economy");

    private final String label;

    Cabin(String label) {
        this.label = label;
    }

    public String label() {
        return label;
    }
}
