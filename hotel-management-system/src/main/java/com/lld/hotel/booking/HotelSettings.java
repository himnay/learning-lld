package com.lld.hotel.booking;

import java.time.Duration;
import java.time.LocalTime;
import java.time.ZoneId;

/**
 * House rules. Times are local to the hotel: a cancellation deadline of "48 hours before arrival" means 48
 * hours before check-in time on the arrival date in the hotel's zone, wherever the guest is.
 */
public record HotelSettings(String name, ZoneId zone, LocalTime checkInTime, Duration holdTime, int maxNights,
                            int bookingHorizonDays, String partnerHotel) {

    public static HotelSettings defaults(String name, ZoneId zone) {
        return new HotelSettings(name, zone, LocalTime.of(15, 0), Duration.ofMinutes(10), 30, 365,
                "the partner hotel nearby");
    }
}
