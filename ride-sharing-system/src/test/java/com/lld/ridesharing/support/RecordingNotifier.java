package com.lld.ridesharing.support;

import com.lld.ridesharing.driver.Driver;
import com.lld.ridesharing.model.Rider;
import com.lld.ridesharing.ride.Notifier;

import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;

/** Keeps every message as "Name: message" so tests can check who was told what. */
public final class RecordingNotifier implements Notifier {

    private final List<String> riderMessages = new CopyOnWriteArrayList<>();
    private final List<String> driverMessages = new CopyOnWriteArrayList<>();

    @Override
    public void toRider(Rider rider, String message) {
        riderMessages.add(rider.name() + ": " + message);
    }

    @Override
    public void toDriver(Driver driver, String message) {
        driverMessages.add(driver.name() + ": " + message);
    }

    public List<String> riderMessages() {
        return List.copyOf(riderMessages);
    }

    public List<String> driverMessages() {
        return List.copyOf(driverMessages);
    }
}
