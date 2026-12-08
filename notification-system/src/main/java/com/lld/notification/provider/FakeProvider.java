package com.lld.notification.provider;

import com.lld.notification.model.Channel;
import com.lld.notification.model.Delivery;
import com.lld.notification.model.Message;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * Scriptable in-memory provider for demos and tests. Like a real gateway it de-duplicates on the
 * delivery id: a repeated call for an already accepted delivery returns the original message id.
 */
public final class FakeProvider implements NotificationProvider {

    public record SentMessage(String deliveryId, String address, Message message) {
    }

    private final String name;
    private final Channel channel;
    private final Deque<SendResult> script = new ArrayDeque<>();
    private final Map<String, String> messageIdByDelivery = new HashMap<>();
    private final List<SentMessage> sent = new ArrayList<>();
    private boolean down;
    private int calls;
    private long sequence;

    public FakeProvider(String name, Channel channel) {
        this.name = name;
        this.channel = channel;
    }

    /** Results to return for the next calls, in order; afterwards calls succeed. */
    public synchronized FakeProvider thenReturn(SendResult... results) {
        script.addAll(List.of(results));
        return this;
    }

    public synchronized void setDown(boolean down) {
        this.down = down;
    }

    @Override
    public synchronized SendResult send(Delivery delivery) {
        calls++;
        String existing = messageIdByDelivery.get(delivery.id());
        if (existing != null) {
            return new SendResult.Sent(existing);
        }
        if (down) {
            return new SendResult.TransientFailure(name + " unavailable");
        }
        SendResult scripted = script.pollFirst();
        if (scripted != null && !(scripted instanceof SendResult.Sent)) {
            return scripted;
        }
        String messageId = name + "-" + (++sequence);
        messageIdByDelivery.put(delivery.id(), messageId);
        sent.add(new SentMessage(delivery.id(), delivery.address(), delivery.message()));
        return new SendResult.Sent(messageId);
    }

    public synchronized List<SentMessage> sent() {
        return List.copyOf(sent);
    }

    public synchronized int calls() {
        return calls;
    }

    @Override
    public String name() {
        return name;
    }

    @Override
    public Channel channel() {
        return channel;
    }
}
