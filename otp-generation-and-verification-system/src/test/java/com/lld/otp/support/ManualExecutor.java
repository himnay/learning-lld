package com.lld.otp.support;

import java.util.ArrayDeque;
import java.util.Deque;
import java.util.concurrent.Executor;

/** Queues delivery tasks until the test runs them, so a test can look at a message that is still waiting. */
public final class ManualExecutor implements Executor {

    private final Deque<Runnable> tasks = new ArrayDeque<>();

    @Override
    public synchronized void execute(Runnable task) {
        tasks.addLast(task);
    }

    /** Runs tasks until none are left. Returns how many ran. */
    public int runAll() {
        int ran = 0;
        while (true) {
            Runnable task;
            synchronized (this) {
                task = tasks.pollFirst();
            }
            if (task == null) {
                return ran;
            }
            task.run();
            ran++;
        }
    }
}
