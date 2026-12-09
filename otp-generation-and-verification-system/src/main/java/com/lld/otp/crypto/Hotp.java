package com.lld.otp.crypto;

import java.nio.ByteBuffer;

/**
 * HOTP, RFC 4226: {@code code = Truncate(HMAC(secret, counter)) mod 10^digits}, the counter hashed as 8 bytes,
 * big-endian. TOTP (RFC 6238) is HOTP with the counter taken from the clock.
 */
public final class Hotp {

    public static final int MIN_DIGITS = 6;
    public static final int MAX_DIGITS = 8;
    private static final int[] POWERS = {1, 10, 100, 1_000, 10_000, 100_000, 1_000_000, 10_000_000, 100_000_000};

    private Hotp() {
    }

    public static String generate(byte[] secret, long counter, int digits, HmacAlgorithm algorithm) {
        checkDigits(digits);
        byte[] mac = algorithm.mac(secret, ByteBuffer.allocate(Long.BYTES).putLong(counter).array());
        return CodeFormat.pad(truncate(mac) % POWERS[digits], digits);
    }

    /**
     * Dynamic truncation: the low 4 bits of the last byte pick an offset, and the 4 bytes from there make a 31-bit
     * number. The top bit is cleared so that signed and unsigned arithmetic give the same result on every platform.
     */
    static int truncate(byte[] mac) {
        int offset = mac[mac.length - 1] & 0x0f;
        return (mac[offset] & 0x7f) << 24
                | (mac[offset + 1] & 0xff) << 16
                | (mac[offset + 2] & 0xff) << 8
                | (mac[offset + 3] & 0xff);
    }

    /** 10 raised to {@code digits}: how many codes of that length exist. */
    public static int codes(int digits) {
        checkDigits(digits);
        return POWERS[digits];
    }

    public static void checkDigits(int digits) {
        if (digits < MIN_DIGITS || digits > MAX_DIGITS) {
            throw new IllegalArgumentException("A code is " + MIN_DIGITS + " to " + MAX_DIGITS + " digits, not " + digits);
        }
    }
}
