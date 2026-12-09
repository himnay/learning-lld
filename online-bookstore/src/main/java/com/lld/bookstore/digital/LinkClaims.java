package com.lld.bookstore.digital;

import com.lld.bookstore.model.Isbn;

import java.nio.charset.StandardCharsets;
import java.util.Base64;

/**
 * What a download link carries: who may download which e-book to which device until when, and a random id that
 * makes the link single-use.
 *
 * @param expiresAt epoch second after which the link is refused
 */
record LinkClaims(String customerId, Isbn isbn, String deviceId, long expiresAt, String nonce) {

    String encode() {
        String joined = String.join("\n", customerId, isbn.value(), deviceId, Long.toString(expiresAt), nonce);
        return Base64.getUrlEncoder().withoutPadding().encodeToString(joined.getBytes(StandardCharsets.UTF_8));
    }

    static LinkClaims decode(String text) {
        String[] parts = new String(Base64.getUrlDecoder().decode(text), StandardCharsets.UTF_8).split("\n", -1);
        if (parts.length != 5) {
            throw new IllegalArgumentException("A link carries five fields, not " + parts.length);
        }
        return new LinkClaims(parts[0], new Isbn(parts[1]), parts[2], Long.parseLong(parts[3]), parts[4]);
    }
}
