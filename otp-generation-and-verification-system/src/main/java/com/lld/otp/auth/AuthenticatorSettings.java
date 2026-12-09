package com.lld.otp.auth;

import com.lld.otp.crypto.HmacAlgorithm;
import com.lld.otp.crypto.Hotp;

import java.time.Duration;

/**
 * Tunables for authenticator apps and hardware tokens.
 *
 * @param issuer             the name the app shows next to the account
 * @param algorithm          the HMAC; SHA-1 is what nearly every app supports, and HMAC-SHA-1 is not weakened by
 *                           SHA-1's collisions
 * @param digits             code length
 * @param period             seconds per TOTP step
 * @param window             steps accepted either side of the expected one
 * @param maxDrift           furthest a learned clock drift may move the window, in steps
 * @param failuresBeforeLock wrong codes in a row before a pause
 * @param lockBase           the first pause; each later one doubles
 * @param lockMax            the longest pause
 * @param hardLimit          wrong codes in a row after which the app is barred until a recovery code is used (NIST
 *                           SP 800-63B caps consecutive failures at 100)
 * @param recoveryCodes      recovery codes issued at a time
 * @param enrollmentTtl      how long a setup waits for its confirming code
 * @param hotpLookAhead      counter values a hardware token may have moved ahead unseen
 * @param hotpResyncWindow   counter values searched when resynchronising with two codes
 */
public record AuthenticatorSettings(String issuer, HmacAlgorithm algorithm, int digits, Duration period, int window,
                                    int maxDrift, int failuresBeforeLock, Duration lockBase, Duration lockMax,
                                    int hardLimit, int recoveryCodes, Duration enrollmentTtl, int hotpLookAhead,
                                    int hotpResyncWindow) {

    public AuthenticatorSettings {
        Hotp.checkDigits(digits);
        if (window < 0 || maxDrift < 0 || failuresBeforeLock < 1 || hardLimit < failuresBeforeLock || recoveryCodes < 1
                || hotpLookAhead < 1
                || hotpResyncWindow < hotpLookAhead || period.getSeconds() < 1) {
            throw new IllegalArgumentException("Authenticator settings out of range");
        }
    }

    public static AuthenticatorSettings defaults() {
        return new AuthenticatorSettings("Example App", HmacAlgorithm.SHA1, 6, Duration.ofSeconds(30), 1, 10, 5,
                Duration.ofMinutes(1), Duration.ofHours(1), 100, 10, Duration.ofMinutes(10), 10, 100);
    }

    public AuthenticatorSettings withAlgorithm(HmacAlgorithm newAlgorithm) {
        return new AuthenticatorSettings(issuer, newAlgorithm, digits, period, window, maxDrift, failuresBeforeLock,
                lockBase, lockMax, hardLimit, recoveryCodes, enrollmentTtl, hotpLookAhead, hotpResyncWindow);
    }
}
