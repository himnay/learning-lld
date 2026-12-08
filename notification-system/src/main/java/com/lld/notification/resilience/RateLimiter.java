package com.lld.notification.resilience;

import com.lld.notification.model.Channel;

import java.time.Duration;
import java.time.Instant;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Per (user, channel) token buckets, e.g. at most 3 SMS per hour per user, to protect users from
 * floods and the company from SMS bills. In production the buckets live in Redis (Lua script, TTL).
 */
public final class RateLimiter {

    public record Limit(int capacity, Duration period) {
    }

    private final Map<Channel, Limit> limits;
    private final Map<String, TokenBucket> buckets = new ConcurrentHashMap<>();

    public RateLimiter(Map<Channel, Limit> limits) {
        this.limits = Map.copyOf(limits);
    }

    public static RateLimiter unlimited() {
        return new RateLimiter(Map.of());
    }

    /** ZERO if the message may go now (a token was taken), otherwise how long to wait. */
    public Duration tryAcquire(String userId, Channel channel, Instant now) {
        Limit limit = limits.get(channel);
        if (limit == null) {
            return Duration.ZERO;
        }
        return buckets.computeIfAbsent(userId + "|" + channel,
                key -> new TokenBucket(limit.capacity(), limit.period(), now)).tryAcquire(now);
    }
}
