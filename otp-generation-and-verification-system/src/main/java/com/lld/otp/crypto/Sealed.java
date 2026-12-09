package com.lld.otp.crypto;

/**
 * A secret encrypted by the {@link SecretVault}: which key sealed it, the nonce, and the ciphertext with its GCM tag.
 * This is all the database holds.
 */
public record Sealed(String keyId, byte[] nonce, byte[] ciphertext) {
}
