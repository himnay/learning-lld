package com.lld.atm.bank;

import javax.crypto.SecretKeyFactory;
import javax.crypto.spec.PBEKeySpec;
import java.security.GeneralSecurityException;
import java.security.MessageDigest;
import java.security.SecureRandom;

/**
 * Salted PBKDF2 for PINs. A 4-digit PIN has only 10,000 values, so a slow hash only slows an attacker who
 * stole the database; what really protects a PIN is the online lockout after three tries. Real issuers verify
 * PINs inside a hardware security module and the PIN travels encrypted in a PIN block.
 */
public final class PinHasher {

    private static final SecureRandom RANDOM = new SecureRandom();

    private final int iterations;

    public PinHasher(int iterations) {
        if (iterations < 1) {
            throw new IllegalArgumentException("At least one iteration");
        }
        this.iterations = iterations;
    }

    public PinHash hash(String pin) {
        byte[] salt = new byte[16];
        RANDOM.nextBytes(salt);
        return new PinHash(salt, derive(pin, salt));
    }

    /** Compares in constant time, so response timing does not reveal how many bytes matched. */
    public boolean matches(String pin, PinHash stored) {
        return pin != null && MessageDigest.isEqual(derive(pin, stored.salt()), stored.hash());
    }

    private byte[] derive(String pin, byte[] salt) {
        PBEKeySpec spec = new PBEKeySpec(pin.toCharArray(), salt, iterations, 256);
        try {
            return SecretKeyFactory.getInstance("PBKDF2WithHmacSHA256").generateSecret(spec).getEncoded();
        } catch (GeneralSecurityException e) {
            throw new IllegalStateException("PBKDF2 is not available", e);
        } finally {
            spec.clearPassword();
        }
    }
}
