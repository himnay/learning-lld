package com.lld.bookstore.model;

/**
 * An ISBN, always held as 13 digits. ISBN-10s are accepted and converted (prefix 978, new check digit), hyphens and
 * spaces are ignored, and the check digit is verified, so a mistyped number is refused rather than matching nothing.
 */
public record Isbn(String value) implements Comparable<Isbn> {

    public Isbn {
        if (!isValid13(value)) {
            throw new IllegalArgumentException("Not a valid ISBN-13: " + value);
        }
    }

    /** Parses an ISBN-10 or ISBN-13, with or without hyphens. */
    public static Isbn parse(String text) {
        String digits = text.replace("-", "").replace(" ", "").toUpperCase();
        if (digits.length() == 10) {
            if (!isValid10(digits)) {
                throw new IllegalArgumentException("The check digit of ISBN-10 " + text + " is wrong");
            }
            return new Isbn(withCheckDigit("978" + digits.substring(0, 9)));
        }
        if (digits.length() == 13) {
            if (!digits.startsWith("978") && !digits.startsWith("979")) {
                throw new IllegalArgumentException("An ISBN-13 starts with 978 or 979, not " + digits.substring(0, 3));
            }
            if (!isValid13(digits)) {
                throw new IllegalArgumentException("The check digit of ISBN-13 " + text + " is wrong");
            }
            return new Isbn(digits);
        }
        throw new IllegalArgumentException("An ISBN has 10 or 13 digits, not " + digits.length() + ": " + text);
    }

    /** Twelve digits plus their ISBN-13 check digit: weights 1, 3, 1, 3, ... and the rest to the next multiple of 10. */
    public static String withCheckDigit(String twelve) {
        if (!twelve.matches("\\d{12}")) {
            throw new IllegalArgumentException("Expected 12 digits: " + twelve);
        }
        int sum = 0;
        for (int i = 0; i < 12; i++) {
            sum += (twelve.charAt(i) - '0') * (i % 2 == 0 ? 1 : 3);
        }
        return twelve + (10 - sum % 10) % 10;
    }

    public static boolean isValid13(String digits) {
        return digits != null && digits.matches("\\d{13}") && withCheckDigit(digits.substring(0, 12)).equals(digits);
    }

    /** ISBN-10: weights 10 down to 1 must sum to a multiple of 11; the last digit may be X, meaning 10. */
    public static boolean isValid10(String digits) {
        if (digits == null || !digits.matches("\\d{9}[\\dX]")) {
            return false;
        }
        int sum = 0;
        for (int i = 0; i < 10; i++) {
            char c = digits.charAt(i);
            sum += (c == 'X' ? 10 : c - '0') * (10 - i);
        }
        return sum % 11 == 0;
    }

    /** The ISBN-10 form, which exists only for the 978 prefix. */
    public String toIsbn10() {
        if (!value.startsWith("978")) {
            throw new IllegalStateException("ISBN " + value + " has no ISBN-10 form: only 978 numbers do");
        }
        String nine = value.substring(3, 12);
        int sum = 0;
        for (int i = 0; i < 9; i++) {
            sum += (nine.charAt(i) - '0') * (10 - i);
        }
        int check = (11 - sum % 11) % 11;
        return nine + (check == 10 ? "X" : String.valueOf(check));
    }

    @Override
    public int compareTo(Isbn other) {
        return value.compareTo(other.value);
    }

    @Override
    public String toString() {
        return value;
    }
}
