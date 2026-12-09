package com.lld.otp;

/**
 * The answer to a code check. A refusal is an answer, not an exception: the app shows {@link #message()} and, for a
 * wrong code, how many tries are left. Malformed input ("12a456") is different: it throws before anything is counted.
 *
 * @param attemptsLeft tries left before a lock, for {@link Outcome#WRONG_CODE}; otherwise 0
 */
public record Verification(Outcome outcome, int attemptsLeft, String message) {

    public enum Outcome { VERIFIED, WRONG_CODE, EXPIRED, USED, LOCKED }

    public boolean verified() {
        return outcome == Outcome.VERIFIED;
    }

    public static Verification verified(String message) {
        return new Verification(Outcome.VERIFIED, 0, message);
    }

    public static Verification wrong(int attemptsLeft, String message) {
        return new Verification(Outcome.WRONG_CODE, attemptsLeft, message);
    }

    public static Verification expired(String message) {
        return new Verification(Outcome.EXPIRED, 0, message);
    }

    public static Verification used(String message) {
        return new Verification(Outcome.USED, 0, message);
    }

    public static Verification locked(String message) {
        return new Verification(Outcome.LOCKED, 0, message);
    }
}
