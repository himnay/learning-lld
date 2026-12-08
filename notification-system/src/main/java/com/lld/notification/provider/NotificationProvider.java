package com.lld.notification.provider;

import com.lld.notification.model.Channel;
import com.lld.notification.model.Delivery;

/** Adapter for an external gateway (email service, SMS aggregator, APNs/FCM) or an internal channel. */
public interface NotificationProvider {

    String name();

    Channel channel();

    /**
     * Must be idempotent per delivery id (passed as the provider's idempotency key), so a retry after
     * a timeout or a worker crash never sends the same message twice.
     */
    SendResult send(Delivery delivery);
}
