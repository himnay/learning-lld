package com.lld.hotel.booking;

/**
 * <pre>
 * HELD ──confirm──▶ CONFIRMED ──check in──▶ CHECKED_IN ──check out──▶ CHECKED_OUT
 *  │                  │
 *  ├─hold timer─▶ EXPIRED      ├─cancel─▶ CANCELLED
 *  └─cancel───▶ CANCELLED      ├─night audit, never arrived─▶ NO_SHOW
 *                              └─hotel oversold─▶ RELOCATED
 * </pre>
 */
public enum BookingStatus {
    HELD("on hold"),
    CONFIRMED("confirmed"),
    CHECKED_IN("checked in"),
    CHECKED_OUT("checked out"),
    CANCELLED("cancelled"),
    EXPIRED("expired"),
    NO_SHOW("a no-show"),
    RELOCATED("relocated to another hotel");

    private final String label;

    BookingStatus(String label) {
        this.label = label;
    }

    public String label() {
        return label;
    }

    public boolean canMoveTo(BookingStatus next) {
        return switch (this) {
            case HELD -> next == CONFIRMED || next == EXPIRED || next == CANCELLED;
            case CONFIRMED -> next == CHECKED_IN || next == CANCELLED || next == NO_SHOW || next == RELOCATED;
            case CHECKED_IN -> next == CHECKED_OUT;
            case CHECKED_OUT, CANCELLED, EXPIRED, NO_SHOW, RELOCATED -> false;
        };
    }
}
