package com.lld.otp.crypto;

import javax.crypto.AEADBadTagException;
import javax.crypto.Cipher;
import javax.crypto.SecretKey;
import javax.crypto.spec.GCMParameterSpec;
import javax.crypto.spec.SecretKeySpec;
import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.util.Arrays;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.random.RandomGenerator;

/**
 * Encrypts authenticator secrets at rest. They cannot be hashed like sent codes, because the server must compute the
 * same codes as the phone, so they are sealed with AES-256-GCM:
 * <ul>
 *   <li>a fresh 96-bit nonce per seal, so sealing one secret twice gives different ciphertexts;</li>
 *   <li>the GCM tag detects any change to the ciphertext;</li>
 *   <li>the context (the user and the factor) is authenticated data, so a sealed secret copied onto another account
 *       does not open there.</li>
 * </ul>
 * Keys have ids. {@link #rotate} makes a new key current while old ones still open what they sealed; once everything is
 * rewrapped, {@link #retire} removes the old key. In production the keys are data keys wrapped by a key management
 * service (envelope encryption), and random nonces mean a key should seal fewer than 2^32 secrets.
 */
public final class SecretVault {

    private static final int NONCE_BYTES = 12;
    private static final int TAG_BITS = 128;

    private final RandomGenerator random;
    private final Map<String, SecretKey> keys = new ConcurrentHashMap<>();
    private volatile String current;

    public SecretVault(RandomGenerator random, String keyId, byte[] key) {
        this.random = random;
        rotate(keyId, key);
    }

    /** Adds a key and seals every new secret with it. Older keys still open what they sealed. */
    public synchronized void rotate(String keyId, byte[] key) {
        if (key.length != 32) {
            throw new IllegalArgumentException("A vault key is 32 bytes (AES-256)");
        }
        if (keys.containsKey(keyId)) {
            throw new IllegalArgumentException("The key " + keyId + " exists already");
        }
        keys.put(keyId, new SecretKeySpec(key.clone(), "AES"));
        current = keyId;
    }

    /** Removes a key: what it sealed can no longer be opened, so rewrap first. */
    public synchronized void retire(String keyId) {
        if (keyId.equals(current)) {
            throw new IllegalArgumentException("The current key cannot be retired");
        }
        keys.remove(keyId);
    }

    public String currentKeyId() {
        return current;
    }

    public Sealed seal(byte[] secret, String context) {
        String keyId = current;
        byte[] nonce = new byte[NONCE_BYTES];
        random.nextBytes(nonce);
        return new Sealed(keyId, nonce, crypt(Cipher.ENCRYPT_MODE, keys.get(keyId), nonce, context, secret));
    }

    public byte[] open(Sealed sealed, String context) {
        SecretKey key = keys.get(sealed.keyId());
        if (key == null) {
            throw new IllegalStateException("The key " + sealed.keyId() + " was retired");
        }
        return crypt(Cipher.DECRYPT_MODE, key, sealed.nonce(), context, sealed.ciphertext());
    }

    /** Opens with whichever key sealed it, then seals again with the current key. */
    public Sealed rewrap(Sealed sealed, String context) {
        byte[] secret = open(sealed, context);
        try {
            return seal(secret, context);
        } finally {
            Arrays.fill(secret, (byte) 0);
        }
    }

    private static byte[] crypt(int mode, SecretKey key, byte[] nonce, String context, byte[] input) {
        try {
            Cipher cipher = Cipher.getInstance("AES/GCM/NoPadding");
            cipher.init(mode, key, new GCMParameterSpec(TAG_BITS, nonce));
            cipher.updateAAD(context.getBytes(StandardCharsets.UTF_8));
            return cipher.doFinal(input);
        } catch (AEADBadTagException e) {
            throw new IllegalStateException("The sealed secret was changed, or belongs to another account");
        } catch (GeneralSecurityException e) {
            throw new IllegalStateException("AES-GCM is not available", e);
        }
    }
}
