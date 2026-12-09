package com.lld.airline.model;

/** Fare type by age on the day of the flight. */
public enum PassengerType {
    ADULT,
    CHILD,
    INFANT;

    /** Infants are under 2 and fly on an adult's lap; children are 2 to 11. */
    public static PassengerType forAge(int age) {
        return age < 2 ? INFANT : age < 12 ? CHILD : ADULT;
    }

    public boolean needsSeat() {
        return this != INFANT;
    }
}
