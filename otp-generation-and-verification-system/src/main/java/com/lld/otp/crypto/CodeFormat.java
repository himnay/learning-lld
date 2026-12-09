package com.lld.otp.crypto;

import com.lld.otp.OtpException;

/** Codes are strings of digits, never numbers: "012345" must keep its leading zero. */
public final class CodeFormat {

    private CodeFormat() {
    }

    public static String pad(int value, int digits) {
        String text = Integer.toString(value);
        return "0".repeat(digits - text.length()) + text;
    }

    /**
     * What a person typed, as ASCII digits. Spaces and hyphens are dropped ("123 456", "123-456"), and decimal digits
     * of any script are accepted (full-width "１２３", Arabic-Indic "١٢٣"), because phones offer such keyboards.
     * Anything else, or the wrong length, is refused before a try is counted: a typo is not a guess.
     */
    public static String digits(String typed, int length) {
        if (typed == null || typed.isBlank()) {
            throw new OtpException("Enter the " + length + "-digit code");
        }
        StringBuilder out = new StringBuilder(length);
        for (int i = 0; i < typed.length(); ) {
            int cp = typed.codePointAt(i);
            i += Character.charCount(cp);
            if (cp == '-' || Character.isWhitespace(cp) || Character.isSpaceChar(cp)) {
                continue;
            }
            int digit = Character.digit(cp, 10);
            if (digit < 0) {
                throw new OtpException("A code is " + length + " digits");
            }
            out.append((char) ('0' + digit));
        }
        if (out.length() != length) {
            throw new OtpException("A code is " + length + " digits");
        }
        return out.toString();
    }
}
