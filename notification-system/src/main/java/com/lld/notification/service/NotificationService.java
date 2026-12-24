package com.lld.notification.service;

import com.lld.notification.model.Channel;
import com.lld.notification.model.Delivery;
import com.lld.notification.model.DeliveryStatus;
import com.lld.notification.model.Message;
import com.lld.notification.model.Notification;
import com.lld.notification.model.NotificationRequest;
import com.lld.notification.model.ReceiptStatus;
import com.lld.notification.queue.DeliveryQueue;
import com.lld.notification.resilience.BackoffPolicy;
import com.lld.notification.resilience.ExponentialBackoff;
import com.lld.notification.resilience.RateLimiter;
import com.lld.notification.routing.ChannelRouter;
import com.lld.notification.template.TemplateEngine;
import com.lld.notification.user.UserDirectory;
import com.lld.notification.user.UserProfile;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.EnumMap;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;

/**
 * Facade. {@link #send} validates, de-duplicates, renders and fans a request out into deliveries,
 * then enqueues them and returns at once (asynchronous). Workers ({@link #dispatchDue} or
 * {@link #start}) do the sending with retries, failover, rate limits and quiet hours.
 */
public final class NotificationService implements AutoCloseable {

    private static final System.Logger LOG = System.getLogger(NotificationService.class.getName());

    private final Clock clock;
    private final UserDirectory users;
    private final TemplateEngine templates;
    private final DeliveryQueue queue = new DeliveryQueue();
    private final Dispatcher dispatcher;
    private final Map<String, Notification> notifications = new ConcurrentHashMap<>();
    private final Map<String, Notification> byIdempotencyKey = new ConcurrentHashMap<>();
    private final Map<String, Delivery> deliveries = new ConcurrentHashMap<>();
    private final Map<String, Delivery> byProviderMessageId = new ConcurrentHashMap<>();
    private final Map<String, Delivery> deadLetters = new ConcurrentHashMap<>();
    private final Set<String> suppressedAddresses = ConcurrentHashMap.newKeySet();
    private final List<DeliveryListener> listeners = new CopyOnWriteArrayList<>();
    private final AtomicLong sequence = new AtomicLong();
    private final List<Thread> workers = new ArrayList<>();
    private volatile boolean running;

    private NotificationService(Builder builder) {
        this.clock = builder.clock;
        this.users = builder.users;
        this.templates = builder.templates;
        this.dispatcher = new Dispatcher(queue, builder.router, builder.rateLimiter, builder.backoff,
                builder.maxAttempts, clock, users, new Tracker());
    }

    public static Builder builder(Clock clock, UserDirectory users, TemplateEngine templates, ChannelRouter router) {
        return new Builder(clock, users, templates, router);
    }

    // ---------- intake ----------

    /** Idempotent per {@code request.idempotencyKey()}; reusing a key for a different request is an error. */
    public Notification send(NotificationRequest request) {
        Notification existing = byIdempotencyKey.get(request.idempotencyKey());
        if (existing != null) {
            return sameRequestOrConflict(existing, request);
        }
        Notification candidate = build(request); // validation and rendering, no side effects yet
        Notification winner = byIdempotencyKey.putIfAbsent(request.idempotencyKey(), candidate);
        if (winner != null) {
            return sameRequestOrConflict(winner, request); // lost a race with an identical retry
        }
        notifications.put(candidate.id(), candidate);
        for (Delivery delivery : candidate.deliveries()) {
            deliveries.put(delivery.id(), delivery);
            if (delivery.status() == DeliveryStatus.QUEUED) {
                queue.offer(delivery);
            } else {
                notifyListeners(delivery);
            }
        }
        return candidate;
    }

    /** Cancels whatever has not been sent yet. Returns how many deliveries were cancelled. */
    public int cancel(String notificationId) {
        int cancelled = 0;
        for (Delivery delivery : notification(notificationId).deliveries()) {
            if (delivery.cancel()) {
                cancelled++;
                notifyListeners(delivery);
            }
        }
        return cancelled;
    }

    // ---------- workers ----------

    /** Sends everything due now on the calling thread. Returns the number of deliveries taken from the queue. */
    public int dispatchDue() {
        int processed = 0;
        while (dispatcher.processNext()) {
            processed++;
        }
        return processed;
    }

    /** Same, with {@code workerCount} threads competing for the queue. */
    public int dispatchDue(int workerCount) {
        AtomicInteger processed = new AtomicInteger();
        try (ExecutorService pool = Executors.newVirtualThreadPerTaskExecutor()) {
            List<Future<?>> futures = new ArrayList<>();
            for (int i = 0; i < workerCount; i++) {
                futures.add(pool.submit(() -> {
                    while (dispatcher.processNext()) {
                        processed.incrementAndGet();
                    }
                }));
            }
            for (Future<?> future : futures) {
                future.get();
            }
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException("Interrupted while dispatching", e);
        } catch (ExecutionException e) {
            throw new IllegalStateException("A worker failed", e.getCause());
        }
        return processed.get();
    }

    /** Background mode: {@code workerCount} virtual threads keep draining the queue until {@link #close}. */
    public synchronized void start(int workerCount) {
        if (running) {
            throw new IllegalStateException("Already running");
        }
        running = true;
        for (int i = 0; i < workerCount; i++) {
            workers.add(Thread.ofVirtual().name("notification-worker-" + i).start(this::workLoop));
        }
    }

    private void workLoop() {
        while (running) {
            try {
                if (!dispatcher.processNext()) {
                    queue.awaitWork(Duration.ofMillis(50));
                }
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                return;
            } catch (RuntimeException e) {
                LOG.log(System.Logger.Level.WARNING, "Worker error: " + e);
            }
        }
    }

    @Override
    public synchronized void close() {
        running = false;
        workers.forEach(Thread::interrupt);
        for (Thread worker : workers) {
            try {
                worker.join(Duration.ofSeconds(1));
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            }
        }
        workers.clear();
    }

    /**
     * Recovery sweep (visibility timeout): deliveries claimed longer ago than {@code timeout} belong to
     * a worker that died; they go back to the queue. Delivery is at-least-once, and providers
     * de-duplicate on the delivery id, so the user still receives the message once.
     */
    public int requeueStuck(Duration timeout) {
        Instant now = clock.instant();
        Instant cutoff = now.minus(timeout);
        int requeued = 0;
        for (Delivery delivery : deliveries.values()) {
            if (delivery.reclaimIfStuck(cutoff, now)) {
                queue.offer(delivery);
                requeued++;
            }
        }
        return requeued;
    }

    // ---------- feedback, dead letters, queries ----------

    /** Provider webhook. Unknown or repeated receipts are ignored; a hard bounce suppresses the address. */
    public boolean recordReceipt(String providerMessageId, ReceiptStatus receipt, String reason) {
        Delivery delivery = byProviderMessageId.get(providerMessageId);
        if (delivery == null) {
            LOG.log(System.Logger.Level.INFO, "Receipt for unknown message " + providerMessageId);
            return false;
        }
        boolean applied = delivery.applyReceipt(receipt == ReceiptStatus.DELIVERED, reason);
        if (applied) {
            if (receipt == ReceiptStatus.BOUNCED) {
                suppressedAddresses.add(delivery.address());
            }
            notifyListeners(delivery);
        }
        return applied;
    }

    public List<Delivery> deadLetters() {
        return deadLetters.values().stream().sorted(Comparator.comparingLong(Delivery::sequence)).toList();
    }

    /** Operator action after fixing the cause: the delivery gets a fresh retry budget. */
    public void redrive(String deliveryId) {
        Delivery delivery = deadLetters.remove(deliveryId);
        if (delivery == null) {
            throw new IllegalArgumentException("Delivery " + deliveryId + " is not in the dead-letter queue");
        }
        if (delivery.redrive(clock.instant())) {
            queue.offer(delivery);
        }
    }

    public Notification notification(String notificationId) {
        Notification notification = notifications.get(notificationId);
        if (notification == null) {
            throw new IllegalArgumentException("Unknown notification " + notificationId);
        }
        return notification;
    }

    public Map<DeliveryStatus, Long> statusCounts() {
        Map<DeliveryStatus, Long> counts = new EnumMap<>(DeliveryStatus.class);
        deliveries.values().forEach(delivery -> counts.merge(delivery.status(), 1L, Long::sum));
        return counts;
    }

    public int pending() {
        return queue.size();
    }

    public void addListener(DeliveryListener listener) {
        listeners.add(Objects.requireNonNull(listener, "listener"));
    }

    // ---------- internals ----------

    private Notification build(NotificationRequest request) {
        for (Channel channel : request.channels()) {
            if (!templates.has(request.templateId(), channel)) {
                throw new IllegalArgumentException("No template '" + request.templateId() + "' for " + channel);
            }
        }
        String notificationId = "N" + sequence.incrementAndGet();
        Instant now = clock.instant();
        Instant readyAt = request.sendAt() != null && request.sendAt().isAfter(now) ? request.sendAt() : now;
        List<Channel> channels = request.channels().stream().sorted().toList();
        List<Delivery> created = new ArrayList<>();
        for (String userId : request.userIds()) {
            Optional<UserProfile> profile = users.find(userId);
            for (Channel channel : channels) {
                if (profile.isEmpty()) {
                    created.add(suppressed(notificationId, userId, channel, request, null, "unknown user"));
                    continue;
                }
                UserProfile user = profile.get();
                if (!user.isEnabled(request.category(), channel)) {
                    created.add(suppressed(notificationId, userId, channel, request, null, "user opted out"));
                    continue;
                }
                List<String> addresses = user.addresses(channel);
                if (addresses.isEmpty()) {
                    created.add(suppressed(notificationId, userId, channel, request, null, "no " + channel + " address"));
                    continue;
                }
                Map<String, String> variables = new HashMap<>(user.attributes()); // per-recipient personalisation
                variables.putAll(request.variables());
                Message message = templates.render(request.templateId(), channel, user.locale(), variables);
                for (String address : addresses) {
                    if (suppressedAddresses.contains(address)) {
                        created.add(suppressed(notificationId, userId, channel, request, address, "address on suppression list"));
                    } else {
                        long seq = sequence.incrementAndGet();
                        created.add(Delivery.queued("D" + seq, seq, notificationId, userId, channel,
                                request.category(), request.priority(), address, message, readyAt));
                    }
                }
            }
        }
        return new Notification(notificationId, request, now, created);
    }

    private Delivery suppressed(String notificationId, String userId, Channel channel, NotificationRequest request,
                                String address, String reason) {
        long seq = sequence.incrementAndGet();
        return Delivery.suppressed("D" + seq, seq, notificationId, userId, channel, request.category(),
                request.priority(), address, reason);
    }

    private static Notification sameRequestOrConflict(Notification existing, NotificationRequest request) {
        if (!existing.request().equals(request)) {
            throw new IllegalStateException("Idempotency key " + request.idempotencyKey()
                    + " was already used for a different request");
        }
        return existing;
    }

    private void notifyListeners(Delivery delivery) {
        for (DeliveryListener listener : listeners) {
            try {
                listener.onUpdate(delivery);
            } catch (RuntimeException e) {
                LOG.log(System.Logger.Level.WARNING, "Listener failed: " + e);
            }
        }
    }

    private final class Tracker implements Dispatcher.Callbacks {
        @Override
        public boolean isSuppressed(String address) {
            return suppressedAddresses.contains(address);
        }

        @Override
        public void sent(Delivery delivery) {
            byProviderMessageId.put(delivery.providerMessageId(), delivery);
            notifyListeners(delivery);
        }

        @Override
        public void finished(Delivery delivery) {
            notifyListeners(delivery);
        }

        @Override
        public void deadLettered(Delivery delivery) {
            deadLetters.put(delivery.id(), delivery);
            notifyListeners(delivery);
        }

        @Override
        public void invalidAddress(Delivery delivery) {
            if (delivery.channel() == Channel.PUSH) {
                users.find(delivery.userId()).ifPresent(user -> user.removeDeviceToken(delivery.address()));
            } else {
                suppressedAddresses.add(delivery.address());
            }
        }
    }

    public static final class Builder {
        private final Clock clock;
        private final UserDirectory users;
        private final TemplateEngine templates;
        private final ChannelRouter router;
        private RateLimiter rateLimiter = RateLimiter.unlimited();
        private BackoffPolicy backoff = ExponentialBackoff.withFullJitter(Duration.ofSeconds(1), Duration.ofMinutes(5));
        private int maxAttempts = 5;

        private Builder(Clock clock, UserDirectory users, TemplateEngine templates, ChannelRouter router) {
            this.clock = Objects.requireNonNull(clock, "clock");
            this.users = Objects.requireNonNull(users, "users");
            this.templates = Objects.requireNonNull(templates, "templates");
            this.router = Objects.requireNonNull(router, "router");
        }

        public Builder rateLimiter(RateLimiter rateLimiter) {
            this.rateLimiter = Objects.requireNonNull(rateLimiter, "rateLimiter");
            return this;
        }

        public Builder backoff(BackoffPolicy backoff) {
            this.backoff = Objects.requireNonNull(backoff, "backoff");
            return this;
        }

        public Builder maxAttempts(int maxAttempts) {
            if (maxAttempts < 1) {
                throw new IllegalArgumentException("maxAttempts must be >= 1");
            }
            this.maxAttempts = maxAttempts;
            return this;
        }

        public NotificationService build() {
            return new NotificationService(this);
        }
    }
}
