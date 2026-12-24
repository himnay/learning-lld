package com.lld.hotel.support;

import com.lld.hotel.booking.Notifier;
import com.lld.hotel.model.Guest;

import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;

/** Keeps every message so tests can check who was told what. */
public final class RecordingNotifier implements Notifier {

    private final List<String> guestMessages = new CopyOnWriteArrayList<>();
    private final List<String> staffMessages = new CopyOnWriteArrayList<>();
    private volatile boolean down;

    public void goDown() {
        down = true;
    }

    @Override
    public void toGuest(Guest guest, String message) {
        if (down) {
            throw new IllegalStateException("Mail server is down");
        }
        guestMessages.add(guest.name() + ": " + message);
    }

    @Override
    public void toStaff(String message) {
        staffMessages.add(message);
    }

    public List<String> guestMessages() {
        return List.copyOf(guestMessages);
    }

    public List<String> staffMessages() {
        return List.copyOf(staffMessages);
    }
}
