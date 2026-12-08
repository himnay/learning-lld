package com.lld.notification.resilience;

import java.time.Duration;

@FunctionalInterface
public interface BackoffPolicy {

    /** Delay before retry number {@code attempt} (1 = after the first failure). */
    Duration delayFor(int attempt);
}
