package com.lld.notification.provider;

import com.lld.notification.model.Channel;
import com.lld.notification.model.Delivery;

import java.time.Clock;
import java.util.Objects;

/** Internal channel: writes to the inbox (a real system would also push it over an open WebSocket). */
public final class InAppProvider implements NotificationProvider {

    private final InAppInbox inbox;
    private final Clock clock;

    public InAppProvider(InAppInbox inbox, Clock clock) {
        this.inbox = Objects.requireNonNull(inbox, "inbox");
        this.clock = Objects.requireNonNull(clock, "clock");
    }

    @Override
    public SendResult send(Delivery delivery) {
        inbox.add(delivery.address(), new InAppInbox.Item(delivery.id(), delivery.message().subject(),
                delivery.message().body(), clock.instant()));
        return new SendResult.Sent("in-app-" + delivery.id());
    }

    @Override
    public String name() {
        return "in-app";
    }

    @Override
    public Channel channel() {
        return Channel.IN_APP;
    }
}
