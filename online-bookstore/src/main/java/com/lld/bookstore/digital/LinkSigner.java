package com.lld.bookstore.digital;

import com.lld.bookstore.BookstoreException;

import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.security.MessageDigest;
import java.util.Base64;
import java.util.random.RandomGenerator;

/**
 * Signs download links with HMAC-SHA256 so the download server can trust them without asking the store:
 * {@code keyId.claims.signature}. Signatures are compared in constant time, so timing reveals nothing about how much
 * of a forged signature was right. Keys rotate; the key id in each link says which key signed it, and the previous key
 * still verifies, so a rotation never breaks a link handed out a moment before.
 */
public final class LinkSigner {

    private static final String ALGORITHM = "HmacSHA256";

    private record Key(String id, byte[] secret) {
    }

    /** Read as one volatile value, so a verifier never sees half a rotation. */
    private record Keys(Key current, Key previous) {
    }

    private final RandomGenerator random;
    private int generation;
    private volatile Keys keys;

    /** @param random a thread-safe source; production uses {@link java.security.SecureRandom} */
    public LinkSigner(RandomGenerator random) {
        this.random = random;
        this.keys = new Keys(newKey(), null);
    }

    /** Starts signing with a new key; links signed with the key before stay valid until the next rotation. */
    public synchronized void rotate() {
        keys = new Keys(newKey(), keys.current());
    }

    String sign(LinkClaims claims) {
        Key key = keys.current();
        String unsigned = key.id() + "." + claims.encode();
        return unsigned + "." + Base64.getUrlEncoder().withoutPadding().encodeToString(mac(key.secret(), unsigned));
    }

    LinkClaims verify(String link) {
        String[] parts = link.split("\\.", -1);
        if (parts.length != 3) {
            throw new BookstoreException("This is not a download link");
        }
        Keys now = keys;
        Key key = parts[0].equals(now.current().id()) ? now.current()
                : now.previous() != null && parts[0].equals(now.previous().id()) ? now.previous() : null;
        if (key == null) {
            throw new BookstoreException("This download link was signed with a retired key: ask for a new one");
        }
        byte[] expected = mac(key.secret(), parts[0] + "." + parts[1]);
        byte[] given;
        try {
            given = Base64.getUrlDecoder().decode(parts[2]);
        } catch (IllegalArgumentException malformed) {
            given = new byte[0];
        }
        if (!MessageDigest.isEqual(expected, given)) {
            throw new BookstoreException("This download link has been tampered with");
        }
        try {
            return LinkClaims.decode(parts[1]);
        } catch (RuntimeException malformed) {
            throw new BookstoreException("This download link has been tampered with");
        }
    }

    private synchronized Key newKey() {
        generation++;
        byte[] secret = new byte[32];
        random.nextBytes(secret);
        return new Key("k" + generation, secret);
    }

    private static byte[] mac(byte[] secret, String data) {
        try {
            Mac mac = Mac.getInstance(ALGORITHM);
            mac.init(new SecretKeySpec(secret, ALGORITHM));
            return mac.doFinal(data.getBytes(StandardCharsets.UTF_8));
        } catch (GeneralSecurityException e) {
            throw new IllegalStateException("HMAC-SHA256 is not available", e);
        }
    }
}
