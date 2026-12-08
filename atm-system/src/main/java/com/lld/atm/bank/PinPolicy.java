package com.lld.atm.bank;

import com.lld.atm.host.DeclinedException;

/** Format and strength rules for new PINs. */
public final class PinPolicy {

    private PinPolicy() {
    }

    public static void requireValid(String pin) {
        if (pin == null || !pin.matches("\\d{4,6}")) {
            throw new DeclinedException("A PIN has 4 to 6 digits");
        }
        if (isEasyToGuess(pin)) {
            throw new DeclinedException("Choose a PIN that is harder to guess");
        }
    }

    /** All digits the same (1111) or a run up or down (1234, 9876). */
    public static boolean isEasyToGuess(String pin) {
        boolean same = pin.chars().distinct().count() == 1;
        boolean up = true;
        boolean down = true;
        for (int i = 1; i < pin.length(); i++) {
            int step = pin.charAt(i) - pin.charAt(i - 1);
            up &= step == 1;
            down &= step == -1;
        }
        return same || up || down;
    }
}
