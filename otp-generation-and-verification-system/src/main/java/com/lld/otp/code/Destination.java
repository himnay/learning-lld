package com.lld.otp.code;

import com.lld.otp.OtpException;
import com.lld.otp.delivery.Channel;

import java.util.Locale;

/**
 * Where a code goes, normalised before any limit applies, so "+44 7700 900123" and "0044-7700-900123" share one
 * allowance. {@code masked} is all a response may show: "+44 ••••••••23", "a••@mail.example".
 *
 * @param callingCode the country calling code of a phone number, or null for email
 */
public record Destination(Channel channel, String address, String masked, String callingCode) {

    public static Destination parse(Channel channel, String raw) {
        if (raw == null || raw.isBlank()) {
            throw new OtpException(channel == Channel.SMS ? "Enter a phone number" : "Enter an email address");
        }
        return channel == Channel.SMS ? phone(raw) : email(raw);
    }

    /** The key limits and locks use. */
    public String limitKey() {
        return channel + ":" + address;
    }

    private static Destination phone(String raw) {
        String compact = raw.strip().replaceAll("[\\s().-]", "");
        if (compact.startsWith("00")) {
            compact = "+" + compact.substring(2);
        }
        if (!compact.matches("\\+[1-9][0-9]{7,14}")) {
            throw new OtpException("A phone number needs its country code, like +44 7700 900123");
        }
        String digits = compact.substring(1);
        String callingCode = CallingCodes.of(digits);
        String masked = "+" + callingCode + " " + "•".repeat(digits.length() - callingCode.length() - 2)
                + digits.substring(digits.length() - 2);
        return new Destination(Channel.SMS, compact, masked, callingCode);
    }

    private static Destination email(String raw) {
        String address = raw.strip().toLowerCase(Locale.ROOT);
        int at = address.indexOf('@');
        boolean valid = at > 0 && at == address.lastIndexOf('@') && at < address.length() - 1
                && address.indexOf('.', at) > at + 1 && !address.endsWith(".") && address.chars().noneMatch(Character::isWhitespace);
        if (!valid) {
            throw new OtpException("That doesn't look like an email address");
        }
        String local = address.substring(0, at);
        String masked = local.charAt(0) + "•".repeat(Math.max(1, local.length() - 1)) + address.substring(at);
        return new Destination(Channel.EMAIL, address, masked, null);
    }
}
