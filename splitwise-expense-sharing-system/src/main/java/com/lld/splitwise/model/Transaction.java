package com.lld.splitwise.model;

/** Suggested payment: {@code from} pays {@code to} the {@code amount}. */
public record Transaction(String from, String to, Money amount) {

    @Override
    public String toString() {
        return from + " -> " + to + ": " + amount;
    }
}
