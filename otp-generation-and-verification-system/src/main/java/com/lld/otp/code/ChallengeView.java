package com.lld.otp.code;

import com.lld.otp.delivery.Channel;

import java.time.Instant;

/**
 * What the app may show about a challenge: the same for a decoy as for a real one, and never the code or the full
 * address.
 *
 * @param resendAt when another code may be asked for, or null when the challenge has sent all the codes it may
 */
public record ChallengeView(String id, Channel channel, Purpose purpose, String sentTo, Instant expiresAt,
                            Instant resendAt, int codesSent) {
}
