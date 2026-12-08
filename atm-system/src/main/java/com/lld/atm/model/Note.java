package com.lld.atm.model;

/** A banknote put into the deposit slot. The validator rejects counterfeits and unknown denominations. */
public record Note(int denomination, boolean genuine) {

    public static Note of(int denomination) {
        return new Note(denomination, true);
    }

    public static Note counterfeit(int denomination) {
        return new Note(denomination, false);
    }
}
