package com.lld.otp.delivery;

import com.lld.otp.OtpException;

import java.time.Clock;
import java.time.Duration;
import java.util.ArrayList;
import java.util.EnumMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.Executor;

/**
 * Sends messages through providers in priority order, on an executor (a queue and workers in production), so asking
 * for a code never waits on a gateway. Each provider has a {@link CircuitBreaker}: a provider that keeps failing is
 * skipped until it has had time to recover, and the next one takes the message. Any exception from a provider counts
 * as its failure. Every message gets a {@link Receipt}, which never holds the text; a receipt is only updated, never
 * re-added, so delivery finishing after {@link #forget} leaves nothing behind.
 */
public final class Courier {

    public static final int FAILURES_TO_OPEN = 3;
    public static final Duration COOL_OFF = Duration.ofSeconds(30);

    private record Route(Provider provider, CircuitBreaker breaker) {
    }

    private final Executor executor;
    private final Map<Channel, List<Route>> routes = new EnumMap<>(Channel.class);
    private final Map<String, Receipt> receipts = new ConcurrentHashMap<>();
    private final Map<String, List<String>> byChallenge = new ConcurrentHashMap<>();

    public Courier(Clock clock, Executor executor, List<Provider> providers) {
        this.executor = executor;
        for (Provider provider : providers) {
            routes.computeIfAbsent(provider.channel(), c -> new ArrayList<>())
                    .add(new Route(provider, new CircuitBreaker(clock, FAILURES_TO_OPEN, COOL_OFF)));
        }
    }

    /** Whether some provider for the channel could take a message now. */
    public boolean available(Channel channel) {
        return routes.getOrDefault(channel, List.of()).stream().anyMatch(route -> route.breaker().available());
    }

    public void dispatch(Message message) {
        if (!routes.containsKey(message.channel())) {
            throw new OtpException("No provider sends " + message.channel());
        }
        receipts.put(message.id(), new Receipt(message.id(), message.challengeId(), message.channel(),
                DeliveryStatus.QUEUED, null, List.of()));
        byChallenge.computeIfAbsent(message.challengeId(), id -> new CopyOnWriteArrayList<>()).add(message.id());
        executor.execute(() -> deliver(message));
    }

    /** Receipts of the messages sent for a challenge, oldest first. */
    public List<Receipt> receipts(String challengeId) {
        return byChallenge.getOrDefault(challengeId, List.of()).stream().map(receipts::get).toList();
    }

    public CircuitBreaker.State state(String providerName) {
        return routes.values().stream().flatMap(List::stream)
                .filter(route -> route.provider().name().equals(providerName))
                .map(route -> route.breaker().state())
                .findFirst()
                .orElseThrow(() -> new IllegalArgumentException("No provider " + providerName));
    }

    /** Drops the receipts of a challenge that no longer exists. */
    public void forget(String challengeId) {
        List<String> ids = byChallenge.remove(challengeId);
        if (ids != null) {
            ids.forEach(receipts::remove);
        }
    }

    private void deliver(Message message) {
        List<String> failures = new ArrayList<>();
        for (Route route : routes.get(message.channel())) {
            String name = route.provider().name();
            if (!route.breaker().allow()) {
                failures.add(name + ": skipped while its circuit is open");
                continue;
            }
            try {
                route.provider().deliver(message.to(), message.text());
                route.breaker().success();
                receipts.replace(message.id(), new Receipt(message.id(), message.challengeId(), message.channel(),
                        DeliveryStatus.SENT, name, List.copyOf(failures)));
                return;
            } catch (RuntimeException e) {
                route.breaker().failure();
                failures.add(name + ": " + (e.getMessage() == null ? e.getClass().getSimpleName() : e.getMessage()));
            }
        }
        receipts.replace(message.id(), new Receipt(message.id(), message.challengeId(), message.channel(),
                DeliveryStatus.FAILED, null, List.copyOf(failures)));
    }
}
