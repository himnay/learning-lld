package com.lld.notification.service;

import com.lld.notification.model.Category;
import com.lld.notification.model.Delivery;
import com.lld.notification.model.DeliveryStatus;
import com.lld.notification.model.Priority;
import com.lld.notification.provider.SendResult;
import com.lld.notification.queue.DeliveryQueue;
import com.lld.notification.resilience.BackoffPolicy;
import com.lld.notification.resilience.RateLimiter;
import com.lld.notification.routing.ChannelRouter;
import com.lld.notification.user.UserDirectory;
import com.lld.notification.user.UserProfile;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.Optional;

/**
 * The worker step: claim, re-check the user's current preferences and address, quiet hours, rate limit, send
 * through the router, then record the outcome. Any number of threads may call {@link #processNext}.
 */
final class Dispatcher {

    interface Callbacks {
        boolean isSuppressed(String address);

        void sent(Delivery delivery);

        void finished(Delivery delivery);

        void deadLettered(Delivery delivery);

        void invalidAddress(Delivery delivery);
    }

    private final DeliveryQueue queue;
    private final ChannelRouter router;
    private final RateLimiter rateLimiter;
    private final BackoffPolicy backoff;
    private final int maxAttempts;
    private final Clock clock;
    private final UserDirectory users;
    private final Callbacks callbacks;

    Dispatcher(DeliveryQueue queue, ChannelRouter router, RateLimiter rateLimiter, BackoffPolicy backoff,
               int maxAttempts, Clock clock, UserDirectory users, Callbacks callbacks) {
        this.queue = queue;
        this.router = router;
        this.rateLimiter = rateLimiter;
        this.backoff = backoff;
        this.maxAttempts = maxAttempts;
        this.clock = clock;
        this.users = users;
        this.callbacks = callbacks;
    }

    /** Processes one due delivery; false if nothing was due. */
    boolean processNext() {
        Optional<Delivery> next = queue.poll(clock.instant());
        next.ifPresent(this::process);
        return next.isPresent();
    }

    private void process(Delivery delivery) {
        Instant now = clock.instant();
        int token = delivery.claim(now);
        if (token < 0) {
            return; // cancelled while it waited
        }
        Optional<UserProfile> user = users.find(delivery.userId());
        if (user.isEmpty()) {
            finish(delivery, token, DeliveryStatus.SUPPRESSED, "user no longer exists");
            return;
        }
        UserProfile profile = user.get();
        if (!profile.isEnabled(delivery.category(), delivery.channel())) {
            finish(delivery, token, DeliveryStatus.SUPPRESSED, "user opted out");
            return;
        }
        if (!profile.addresses(delivery.channel()).contains(delivery.address())
                || callbacks.isSuppressed(delivery.address())) {
            finish(delivery, token, DeliveryStatus.SUPPRESSED, "address no longer in use");
            return;
        }
        boolean urgent = delivery.priority() == Priority.CRITICAL || delivery.category() == Category.SECURITY;
        if (!urgent && delivery.channel().interruptive() && profile.quietHours() != null) {
            Instant allowed = profile.quietHours().nextAllowed(now, profile.zone());
            if (allowed.isAfter(now)) {
                requeue(delivery, token, allowed, "deferred: quiet hours");
                return;
            }
        }
        if (delivery.priority() != Priority.CRITICAL && !delivery.passedRateLimit()) {
            Duration wait = rateLimiter.tryAcquire(delivery.userId(), delivery.channel(), now);
            if (!wait.isZero()) {
                if (delivery.priority() == Priority.LOW) {
                    finish(delivery, token, DeliveryStatus.SUPPRESSED, "rate limited");
                } else {
                    requeue(delivery, token, now.plus(wait), "deferred: rate limited");
                }
                return;
            }
            delivery.passRateLimit(); // retries are the same message: they don't count again
        }
        Optional<ChannelRouter.Routed> answer = router.send(delivery);
        if (answer.isEmpty()) {
            // Nobody was called, so this is no attempt. Wait as long as the policy ever waits.
            requeue(delivery, token, clock.instant().plus(backoff.delayFor(maxAttempts)), "every provider is cut off");
            return;
        }
        int attempt = delivery.recordAttempt();
        ChannelRouter.Routed routed = answer.get();
        switch (routed.result()) {
            case SendResult.Sent sent -> {
                if (delivery.markSent(token, routed.provider(), sent.providerMessageId())) {
                    callbacks.sent(delivery);
                }
            }
            case SendResult.PermanentFailure failure -> {
                finish(delivery, token, DeliveryStatus.FAILED, failure.reason());
                if (failure.invalidAddress()) {
                    callbacks.invalidAddress(delivery);
                }
            }
            case SendResult.TransientFailure failure -> {
                if (attempt >= maxAttempts) {
                    if (delivery.finish(token, DeliveryStatus.DEAD_LETTERED, failure.reason())) {
                        callbacks.deadLettered(delivery);
                    }
                } else {
                    // Not from "now": the call may have taken longer than the pause.
                    requeue(delivery, token, clock.instant().plus(backoff.delayFor(attempt)), failure.reason());
                }
            }
        }
    }

    private void requeue(Delivery delivery, int token, Instant readyAt, String reason) {
        if (delivery.requeue(token, readyAt, reason)) {
            queue.offer(delivery);
        }
    }

    private void finish(Delivery delivery, int token, DeliveryStatus outcome, String reason) {
        if (delivery.finish(token, outcome, reason)) {
            callbacks.finished(delivery);
        }
    }
}
