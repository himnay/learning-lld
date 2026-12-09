package com.lld.otp.code;

import java.time.Duration;

/**
 * Tunables for codes sent by text or email.
 *
 * @param digits              code length
 * @param ttl                 how long each code works
 * @param maxAttempts         wrong codes a challenge allows, in total, whatever resends happen
 * @param maxSends            codes one challenge may send: the first and the resends
 * @param resendCooldown      wait before the first resend; it doubles for each later one
 * @param lifetime            how long a challenge lasts, whatever resends happen
 * @param perNumberHour       sends to one address in any hour
 * @param perNumberDay        sends to one address in any day
 * @param perNetworkHour      sends requested from one network in any hour
 * @param textsPerCountryHour texts to one country calling code in any hour: the SMS pumping budget
 * @param failuresBeforeLock  wrong codes in a row, across challenges, before an address is locked
 * @param lockFor             the first lock; each later lock doubles, up to 16 times this
 * @param networkFailuresHour wrong codes from one network in any hour before it is refused
 * @param keyTtl              how long an idempotency key is remembered
 * @param appName             the name messages give
 * @param domain              the site that origin-bound texts name, for automatic filling
 */
public record CodeSettings(int digits, Duration ttl, int maxAttempts, int maxSends, Duration resendCooldown,
                           Duration lifetime, int perNumberHour, int perNumberDay, int perNetworkHour,
                           int textsPerCountryHour, int failuresBeforeLock, Duration lockFor, int networkFailuresHour,
                           Duration keyTtl, String appName, String domain) {

    public static CodeSettings defaults() {
        return new CodeSettings(6, Duration.ofMinutes(5), 5, 3, Duration.ofSeconds(30), Duration.ofMinutes(15), 5, 10,
                20, 1_000, 10, Duration.ofMinutes(15), 50, Duration.ofMinutes(10), "Example App", "app.example");
    }

    public CodeSettings withPerNetworkHour(int sends) {
        return new CodeSettings(digits, ttl, maxAttempts, maxSends, resendCooldown, lifetime, perNumberHour,
                perNumberDay, sends, textsPerCountryHour, failuresBeforeLock, lockFor, networkFailuresHour, keyTtl,
                appName, domain);
    }

    public CodeSettings withTextsPerCountryHour(int texts) {
        return new CodeSettings(digits, ttl, maxAttempts, maxSends, resendCooldown, lifetime, perNumberHour,
                perNumberDay, perNetworkHour, texts, failuresBeforeLock, lockFor, networkFailuresHour, keyTtl, appName,
                domain);
    }

    public CodeSettings withNetworkFailuresHour(int failures) {
        return new CodeSettings(digits, ttl, maxAttempts, maxSends, resendCooldown, lifetime, perNumberHour,
                perNumberDay, perNetworkHour, textsPerCountryHour, failuresBeforeLock, lockFor, failures, keyTtl,
                appName, domain);
    }
}
