package com.lld.otp.crypto;

import java.io.ByteArrayOutputStream;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;

/**
 * Hashes codes for storage: HMAC-SHA256 under a pepper. A 6-digit code has only a million values, so a plain or
 * salted hash would be reversed in milliseconds by anyone holding the table; the pepper lives outside the database
 * (a key management service in production), so a leaked table alone reveals nothing.
 */
public final class CodeHasher {

    private final byte[] pepper;

    public CodeHasher(byte[] pepper) {
        if (pepper.length < 32) {
            throw new IllegalArgumentException("A pepper is at least 32 bytes");
        }
        this.pepper = pepper.clone();
    }

    /** The parts, each prefixed by its length, so ("ab", "c") and ("a", "bc") hash differently. */
    public byte[] hash(String... parts) {
        ByteArrayOutputStream data = new ByteArrayOutputStream();
        for (String part : parts) {
            byte[] bytes = part.getBytes(StandardCharsets.UTF_8);
            data.writeBytes(ByteBuffer.allocate(Integer.BYTES).putInt(bytes.length).array());
            data.writeBytes(bytes);
        }
        return HmacAlgorithm.SHA256.mac(pepper, data.toByteArray());
    }

    /** Constant time: how long it takes does not depend on where the first difference is. */
    public static boolean same(byte[] a, byte[] b) {
        return MessageDigest.isEqual(a, b);
    }

    public static boolean same(String a, String b) {
        return MessageDigest.isEqual(a.getBytes(StandardCharsets.UTF_8), b.getBytes(StandardCharsets.UTF_8));
    }
}
