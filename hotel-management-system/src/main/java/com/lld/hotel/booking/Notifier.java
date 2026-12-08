package com.lld.hotel.booking;

import com.lld.hotel.model.Guest;

/** Messages to guests (email, text) and to staff (front desk screen, manager's phone). */
public interface Notifier {

    void toGuest(Guest guest, String message);

    void toStaff(String message);

    static Notifier silent() {
        return new Notifier() {
            @Override
            public void toGuest(Guest guest, String message) {
            }

            @Override
            public void toStaff(String message) {
            }
        };
    }
}
