package com.lld.notification.queue;

import com.lld.notification.model.Delivery;
import com.lld.notification.model.Priority;

import java.time.Duration;
import java.time.Instant;
import java.util.ArrayDeque;
import java.util.Comparator;
import java.util.EnumMap;
import java.util.Map;
import java.util.Optional;
import java.util.PriorityQueue;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.locks.Condition;
import java.util.concurrent.locks.ReentrantLock;

/**
 * Two stages. {@code scheduled} is a min-heap on readyAt (scheduled sends, retries with backoff,
 * deferrals). {@code poll(now)} moves everything due into one FIFO per priority, then chooses a
 * priority by <b>smooth weighted round robin</b> (the nginx algorithm): with all four busy, 15 picks
 * are exactly 8 CRITICAL, 4 HIGH, 2 NORMAL, 1 LOW, interleaved. Urgent messages go first and
 * low-priority ones still make progress.
 *
 * <p>A delivery's readyAt only changes while it is out of the queue (claimed by a worker), so the
 * heap order is never corrupted. Cancelled deliveries are not removed; workers skip them.
 */
public final class DeliveryQueue {

    private final ReentrantLock lock = new ReentrantLock();
    private final Condition changed = lock.newCondition();
    private final PriorityQueue<Delivery> scheduled =
            new PriorityQueue<>(Comparator.comparing(Delivery::readyAt).thenComparingLong(Delivery::sequence));
    private final Map<Priority, ArrayDeque<Delivery>> ready = new EnumMap<>(Priority.class);
    private final Map<Priority, Integer> currentWeight = new EnumMap<>(Priority.class);

    public DeliveryQueue() {
        for (Priority priority : Priority.values()) {
            ready.put(priority, new ArrayDeque<>());
            currentWeight.put(priority, 0);
        }
    }

    public void offer(Delivery delivery) {
        lock.lock();
        try {
            scheduled.add(delivery);
            changed.signalAll();
        } finally {
            lock.unlock();
        }
    }

    /** The next delivery that is due at {@code now}, if any. */
    public Optional<Delivery> poll(Instant now) {
        lock.lock();
        try {
            while (!scheduled.isEmpty() && !scheduled.peek().readyAt().isAfter(now)) {
                Delivery due = scheduled.poll();
                ready.get(due.priority()).addLast(due);
            }
            Priority chosen = pickByWeight();
            return chosen == null ? Optional.empty() : Optional.of(ready.get(chosen).pollFirst());
        } finally {
            lock.unlock();
        }
    }

    /** Blocks until something is offered or the timeout passes (used by background workers). */
    public void awaitWork(Duration timeout) throws InterruptedException {
        lock.lock();
        try {
            changed.await(timeout.toNanos(), TimeUnit.NANOSECONDS);
        } finally {
            lock.unlock();
        }
    }

    public int size() {
        lock.lock();
        try {
            return scheduled.size() + ready.values().stream().mapToInt(ArrayDeque::size).sum();
        } finally {
            lock.unlock();
        }
    }

    private Priority pickByWeight() {
        Priority best = null;
        int total = 0;
        for (Priority priority : Priority.values()) {
            if (ready.get(priority).isEmpty()) {
                currentWeight.put(priority, 0);
                continue;
            }
            int weight = currentWeight.get(priority) + priority.weight();
            currentWeight.put(priority, weight);
            total += priority.weight();
            if (best == null || weight > currentWeight.get(best)) {
                best = priority;
            }
        }
        if (best != null) {
            currentWeight.put(best, currentWeight.get(best) - total);
        }
        return best;
    }
}
