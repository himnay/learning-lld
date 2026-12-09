package com.lld.otp.code;

import com.lld.otp.OtpException;
import com.lld.otp.delivery.Channel;

import java.util.Objects;

/**
 * A request for a code.
 *
 * @param context  what the code approves, shown in the message and bound into the code: required for a payment
 *                 ("120.00 EUR to Lake Bakery"), optional otherwise
 * @param clientIp the requester's address, for per-network limits
 * @param key      the client's idempotency key: a retry with the same key returns the same challenge
 */
public record SendRequest(Channel channel, String destination, Purpose purpose, String context, String clientIp,
                          String key) {

    public SendRequest {
        Objects.requireNonNull(channel, "channel");
        Objects.requireNonNull(purpose, "purpose");
        if (clientIp == null || clientIp.isBlank()) {
            throw new OtpException("A request needs the client's network address");
        }
        if (key != null && key.isBlank()) {
            throw new OtpException("An idempotency key cannot be blank");
        }
    }

    public static SendRequest sms(String phone, Purpose purpose, String clientIp) {
        return new SendRequest(Channel.SMS, phone, purpose, null, clientIp, null);
    }

    public static SendRequest email(String address, Purpose purpose, String clientIp) {
        return new SendRequest(Channel.EMAIL, address, purpose, null, clientIp, null);
    }

    public SendRequest withContext(String text) {
        return new SendRequest(channel, destination, purpose, text, clientIp, key);
    }

    public SendRequest withKey(String newKey) {
        return new SendRequest(channel, destination, purpose, context, clientIp, newKey);
    }
}
