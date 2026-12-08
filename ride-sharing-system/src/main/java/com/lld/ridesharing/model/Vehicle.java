package com.lld.ridesharing.model;

/**
 * A driver's car. An XL car can also take Economy riders (it has the seats), but Premium is its own service:
 * a premium car does not serve cheaper requests, and an economy car cannot serve larger or premium ones.
 */
public record Vehicle(String plate, String model, RideType category) {

    public boolean serves(RideType requested) {
        return requested == category || (category == RideType.XL && requested == RideType.ECONOMY);
    }

    @Override
    public String toString() {
        return model + " " + plate;
    }
}
