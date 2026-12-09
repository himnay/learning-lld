package com.lld.otp.crypto;

import java.time.Duration;
import java.time.Instant;

/**
 * TOTP, RFC 6238: HOTP whose counter is the number of whole periods since the Unix epoch (T0 = 0). The counter is a
 * {@code long}, so codes keep working after 2038.
 */
public final class Totp {

    private Totp() {
    }

    public static long step(Instant at, Duration period) {
        return Math.floorDiv(at.getEpochSecond(), period.getSeconds());
    }

    public static String at(byte[] secret, Instant at, Duration period, int digits, HmacAlgorithm algorithm) {
        return Hotp.generate(secret, step(at, period), digits, algorithm);
    }
}
