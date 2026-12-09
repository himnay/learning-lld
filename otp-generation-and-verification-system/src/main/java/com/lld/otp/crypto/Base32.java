package com.lld.otp.crypto;

import com.lld.otp.OtpException;

import java.io.ByteArrayOutputStream;

/**
 * Base32, RFC 4648: how authenticator apps exchange secrets. Upper-case letters and the digits 2 to 7 only, so the
 * look-alikes 0/O, 1/I/L and 8/B cannot be confused when a secret is typed by hand.
 */
public final class Base32 {

    private static final String ALPHABET = "ABCDEFGHIJKLMNOPQRSTUVWXYZ234567";

    private Base32() {
    }

    public static String encode(byte[] data, boolean padding) {
        StringBuilder out = new StringBuilder((data.length * 8 + 4) / 5 + 7);
        int buffer = 0;
        int bits = 0;
        for (byte b : data) {
            buffer = buffer << 8 | (b & 0xff);
            bits += 8;
            while (bits >= 5) {
                out.append(ALPHABET.charAt(buffer >>> (bits - 5) & 31));
                bits -= 5;
            }
        }
        if (bits > 0) {
            out.append(ALPHABET.charAt(buffer << (5 - bits) & 31));
        }
        while (padding && out.length() % 8 != 0) {
            out.append('=');
        }
        return out.toString();
    }

    /** Forgiving, as people type: lower case, spaces, hyphens and padding are accepted. */
    public static byte[] decode(String text) {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        int buffer = 0;
        int bits = 0;
        for (char c : text.toCharArray()) {
            if (c == ' ' || c == '-' || c == '=') {
                continue;
            }
            int value = ALPHABET.indexOf(Character.toUpperCase(c));
            if (value < 0) {
                throw new OtpException("A secret uses only the letters A to Z and the digits 2 to 7, not \"" + c + "\"");
            }
            buffer = buffer << 5 | value;
            bits += 5;
            if (bits >= 8) {
                out.write(buffer >>> (bits - 8) & 0xff);
                bits -= 8;
            }
        }
        return out.toByteArray();
    }
}
