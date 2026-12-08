package com.lld.hotel.booking;

import com.lld.hotel.model.RoomType;

/** What happens when a guest arrives at the desk. */
public sealed interface CheckInResult {

    /** The guest has a room; {@code upgraded} when it is of a better type than booked, at the booked price. */
    record CheckedIn(String roomNumber, RoomType roomType, boolean upgraded) implements CheckInResult { }

    /** No room is ready yet but one will be tonight; the guest is told the moment it is. */
    record Waiting(int position) implements CheckInResult { }

    /** The hotel sold more rooms than it has: the guest stays at another hotel at this hotel's expense. */
    record Relocated(String hotel) implements CheckInResult { }
}
