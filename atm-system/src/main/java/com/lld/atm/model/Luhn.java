package com.lld.atm.model;

/** The mod-10 check digit on card numbers: catches mistyped or misread numbers before asking the bank. */
public final class Luhn {

    private Luhn() {
    }

    public static boolean isValid(String number) {
        return number != null && number.matches("\\d{2,19}") && sum(number, false) % 10 == 0;
    }

    /** The digit that makes {@code body + digit} valid. */
    public static char checkDigit(String body) {
        if (body == null || !body.matches("\\d+")) {
            throw new IllegalArgumentException("Digits only");
        }
        return (char) ('0' + (10 - sum(body, true) % 10) % 10);
    }

    /** Doubles every second digit from the right; {@code doubleFirst} when the check digit is still missing. */
    private static int sum(String digits, boolean doubleFirst) {
        int sum = 0;
        boolean doubleIt = doubleFirst;
        for (int i = digits.length() - 1; i >= 0; i--) {
            int digit = digits.charAt(i) - '0';
            if (doubleIt) {
                digit *= 2;
                if (digit > 9) {
                    digit -= 9;
                }
            }
            sum += digit;
            doubleIt = !doubleIt;
        }
        return sum;
    }
}
