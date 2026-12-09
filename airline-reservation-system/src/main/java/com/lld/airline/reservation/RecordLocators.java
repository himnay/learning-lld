package com.lld.airline.reservation;

import java.util.random.RandomGenerator;

/** Six-character booking references from letters and digits people do not misread (no I, L, O, 0 or 1). */
public final class RecordLocators {

    public static final String ALPHABET = "ABCDEFGHJKMNPQRSTUVWXYZ23456789";
    public static final int LENGTH = 6;

    private final RandomGenerator random;

    /** Production passes a {@code SecureRandom}, so references cannot be guessed; the demo seeds one to be repeatable. */
    public RecordLocators(RandomGenerator random) {
        this.random = random;
    }

    public synchronized String next() {
        char[] code = new char[LENGTH];
        for (int i = 0; i < LENGTH; i++) {
            code[i] = ALPHABET.charAt(random.nextInt(ALPHABET.length()));
        }
        return new String(code);
    }
}
