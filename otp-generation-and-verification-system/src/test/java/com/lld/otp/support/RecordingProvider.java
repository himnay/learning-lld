package com.lld.otp.support;

import com.lld.otp.delivery.Channel;
import com.lld.otp.delivery.Provider;

import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;

/** A gateway that records what it delivers, and fails on demand. */
public final class RecordingProvider implements Provider {

    /** One delivered message. {@link #code()} is its first word: every template starts with the code. */
    public record Delivery(String provider, String to, String text) {

        public String code() {
            return text.substring(0, text.indexOf(' '));
        }
    }

    private final String name;
    private final Channel channel;
    private final List<Delivery> log;
    private final AtomicInteger calls = new AtomicInteger();
    private volatile RuntimeException failure;

    public RecordingProvider(String name, Channel channel, List<Delivery> log) {
        this.name = name;
        this.channel = channel;
        this.log = log;
    }

    @Override
    public String name() {
        return name;
    }

    @Override
    public Channel channel() {
        return channel;
    }

    @Override
    public void deliver(String to, String text) {
        calls.incrementAndGet();
        RuntimeException current = failure;
        if (current != null) {
            throw current;
        }
        log.add(new Delivery(name, to, text));
    }

    /** Fails every call with {@code error} until {@link #recover()}. */
    public void failWith(RuntimeException error) {
        failure = error;
    }

    public void recover() {
        failure = null;
    }

    /** Calls made, failed or not. */
    public int calls() {
        return calls.get();
    }
}
