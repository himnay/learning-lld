package com.lld.notification.routing;

import com.lld.notification.model.Channel;
import com.lld.notification.model.Delivery;
import com.lld.notification.provider.NotificationProvider;
import com.lld.notification.provider.SendResult;
import com.lld.notification.resilience.CircuitBreaker;

import java.time.Clock;
import java.time.Duration;
import java.util.ArrayList;
import java.util.EnumMap;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;

/**
 * Chooses a provider per channel: primary first, then backups, skipping any whose circuit is open.
 * A transient failure fails over to the next provider within the same attempt. Configure before use.
 */
public final class ChannelRouter {

    public record Routed(String provider, SendResult result) {
    }

    private record Route(NotificationProvider provider, CircuitBreaker breaker) {
    }

    private final Clock clock;
    private final int failureThreshold;
    private final Duration openDuration;
    private final Map<Channel, List<Route>> routes = new EnumMap<>(Channel.class);
    private final Map<String, CircuitBreaker> breakers = new HashMap<>();

    public ChannelRouter(Clock clock, int failureThreshold, Duration openDuration) {
        this.clock = clock;
        this.failureThreshold = failureThreshold;
        this.openDuration = openDuration;
    }

    /** Providers of a channel are tried in registration order. */
    public ChannelRouter register(NotificationProvider provider) {
        CircuitBreaker breaker = new CircuitBreaker(failureThreshold, openDuration, clock);
        routes.computeIfAbsent(provider.channel(), c -> new ArrayList<>()).add(new Route(provider, breaker));
        breakers.put(provider.name(), breaker);
        return this;
    }

    /** Empty if every provider is cut off by its circuit breaker, so that nobody was called. */
    public Optional<Routed> send(Delivery delivery) {
        List<Route> candidates = routes.getOrDefault(delivery.channel(), List.of());
        if (candidates.isEmpty()) {
            return Optional.of(new Routed(null, new SendResult.PermanentFailure("No provider for " + delivery.channel(), false)));
        }
        Routed lastFailure = null;
        for (Route route : candidates) {
            if (!route.breaker().tryAcquire()) {
                continue;
            }
            SendResult result;
            try {
                result = route.provider().send(delivery);
            } catch (RuntimeException e) {
                result = new SendResult.TransientFailure(route.provider().name() + " threw " + e.getClass().getSimpleName());
            }
            if (result instanceof SendResult.TransientFailure) {
                route.breaker().onFailure();
                lastFailure = new Routed(route.provider().name(), result);
                continue;
            }
            route.breaker().onSuccess(); // a permanent failure is a bad address, not a sick provider
            return Optional.of(new Routed(route.provider().name(), result));
        }
        return Optional.ofNullable(lastFailure);
    }

    public CircuitBreaker.State breakerState(String providerName) {
        CircuitBreaker breaker = breakers.get(providerName);
        if (breaker == null) {
            throw new IllegalArgumentException("Unknown provider " + providerName);
        }
        return breaker.state();
    }
}
