package com.lld.socialmedia.support;

import java.util.ArrayDeque;
import java.util.Deque;
import java.util.concurrent.Executor;

/** Queues fan-out tasks until the test runs them, so a test can act while a fan-out is still pending. */
public final class ManualExecutor implements Executor {

    private final Deque<Runnable> tasks = new ArrayDeque<>();

    @Override
    public synchronized void execute(Runnable task) {
        tasks.addLast(task);
    }

    /** Runs the oldest queued task; tasks it queues wait their turn. */
    public boolean runNext() {
        Runnable task;
        synchronized (this) {
            task = tasks.pollFirst();
        }
        if (task == null) {
            return false;
        }
        task.run();
        return true;
    }

    /** Runs the oldest task twice, as a worker that crashed before acknowledging it would have it redelivered. */
    public void runNextTwice() {
        Runnable task;
        synchronized (this) {
            task = tasks.pollFirst();
        }
        if (task != null) {
            task.run();
            task.run();
        }
    }

    /** Runs tasks until none are left, including those queued along the way. Returns how many ran. */
    public int runAll() {
        int ran = 0;
        while (runNext()) {
            ran++;
        }
        return ran;
    }

    public synchronized int pending() {
        return tasks.size();
    }
}
