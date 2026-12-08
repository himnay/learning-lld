package com.lld.notification.provider;

/** Outcome of one provider call. Sealed, so the dispatcher's switch must handle every case. */
public sealed interface SendResult {

    record Sent(String providerMessageId) implements SendResult {
    }

    /** Timeout, 5xx, throttling: worth retrying, counts against the provider's circuit breaker. */
    record TransientFailure(String reason) implements SendResult {
    }

    /** Bad request or bad address: retrying cannot help. {@code invalidAddress} triggers clean-up. */
    record PermanentFailure(String reason, boolean invalidAddress) implements SendResult {
    }
}
