package com.lld.otp.crypto;

import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import java.security.GeneralSecurityException;

/**
 * The HMACs that RFC 6238 allows. Each has a recommended secret length equal to its output: 20, 32 and 64 bytes.
 * A {@link Mac} is not thread-safe, so each call gets its own.
 */
public enum HmacAlgorithm {
    SHA1("HmacSHA1", 20),
    SHA256("HmacSHA256", 32),
    SHA512("HmacSHA512", 64);

    private final String jcaName;
    private final int length;

    HmacAlgorithm(String jcaName, int length) {
        this.jcaName = jcaName;
        this.length = length;
    }

    public byte[] mac(byte[] key, byte[] data) {
        try {
            Mac mac = Mac.getInstance(jcaName);
            mac.init(new SecretKeySpec(key, jcaName));
            return mac.doFinal(data);
        } catch (GeneralSecurityException e) {
            throw new IllegalStateException(jcaName + " is not available", e);
        }
    }

    /** Output length in bytes, and the recommended secret length. */
    public int length() {
        return length;
    }
}
