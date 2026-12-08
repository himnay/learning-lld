package com.lld.elevator.controller;

import java.time.Duration;
import java.util.Objects;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;

/** Drives the controller in real time: one tick every {@code tick}, on a dedicated thread. */
public final class ElevatorSimulation implements AutoCloseable {

    private static final System.Logger LOG = System.getLogger(ElevatorSimulation.class.getName());

    private final ScheduledExecutorService ticker = Executors.newSingleThreadScheduledExecutor(runnable -> {
        Thread thread = new Thread(runnable, "elevator-ticker");
        thread.setDaemon(true);
        return thread;
    });

    public ElevatorSimulation(ElevatorController controller, Duration tick) {
        Objects.requireNonNull(controller, "controller");
        long millis = Math.max(1, tick.toMillis());
        ticker.scheduleAtFixedRate(() -> {
            try {
                controller.step();
            } catch (RuntimeException e) {
                // An exception would silently cancel all future ticks, so log and keep going.
                LOG.log(System.Logger.Level.ERROR, "Tick failed", e);
            }
        }, 0, millis, TimeUnit.MILLISECONDS);
    }

    @Override
    public void close() throws InterruptedException {
        ticker.shutdownNow();
        ticker.awaitTermination(1, TimeUnit.SECONDS);
    }
}
