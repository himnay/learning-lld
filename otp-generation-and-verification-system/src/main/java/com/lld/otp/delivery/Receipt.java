package com.lld.otp.delivery;

import java.util.List;

/** What happened to one message, without its text: the provider that took it, or why each one failed. */
public record Receipt(String messageId, String challengeId, Channel channel, DeliveryStatus status, String provider,
                      List<String> failures) {
}
