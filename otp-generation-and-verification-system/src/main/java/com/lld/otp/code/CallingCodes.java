package com.lld.otp.code;

import java.util.Set;

/**
 * The country calling code at the start of an international number. ITU codes are prefix-free: +1 and +7 are one
 * digit, the two-digit codes are listed here, and every other code has three digits (+353, +881, +970).
 */
final class CallingCodes {

    private static final Set<String> TWO_DIGIT = Set.of(
            "20", "27", "30", "31", "32", "33", "34", "36", "39", "40", "41", "43", "44", "45", "46", "47", "48", "49",
            "51", "52", "53", "54", "55", "56", "57", "58", "60", "61", "62", "63", "64", "65", "66", "81", "82", "84",
            "86", "90", "91", "92", "93", "94", "95", "98");

    private CallingCodes() {
    }

    /** {@code digits}: the number without its "+". */
    static String of(String digits) {
        char first = digits.charAt(0);
        if (first == '1' || first == '7') {
            return digits.substring(0, 1);
        }
        String two = digits.substring(0, 2);
        return TWO_DIGIT.contains(two) ? two : digits.substring(0, 3);
    }
}
