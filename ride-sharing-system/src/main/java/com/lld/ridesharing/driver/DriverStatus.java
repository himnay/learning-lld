package com.lld.ridesharing.driver;

/**
 * <pre>
 * OFFLINE -> AVAILABLE -> OFFERED -> EN_ROUTE -> ON_TRIP -> AVAILABLE
 *               ^            |           |
 *               +------------+-----------+   (declined, missed, cancelled before pickup)
 * </pre>
 * OFFERED is a reservation: while one ride's offer is open, no other ride can offer this driver anything.
 */
public enum DriverStatus {
    OFFLINE,
    AVAILABLE,
    OFFERED,
    EN_ROUTE,
    ON_TRIP
}
