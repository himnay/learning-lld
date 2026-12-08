package com.lld.ridesharing.ride;

import com.lld.ridesharing.driver.Driver;
import com.lld.ridesharing.model.Rider;

/** Push messages to the apps. Called while a ride is locked, so implementations must only queue the message. */
public interface Notifier {

    void toRider(Rider rider, String message);

    void toDriver(Driver driver, String message);

    static Notifier silent() {
        return new Notifier() {
            @Override
            public void toRider(Rider rider, String message) {
            }

            @Override
            public void toDriver(Driver driver, String message) {
            }
        };
    }
}
