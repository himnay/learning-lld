package com.lld.otp.auth;

import java.time.Instant;

/**
 * What setup shows once: the secret in Base32, grouped in fours for typing, and the otpauth URI that a QR code
 * carries to the app. The server never shows the secret again.
 */
public record Enrollment(String secret, String uri, Instant expiresAt) {
}
