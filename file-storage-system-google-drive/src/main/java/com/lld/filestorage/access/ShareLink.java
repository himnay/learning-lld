package com.lld.filestorage.access;

/**
 * A link to an item. Anyone holding the token can download what it covers without signing in; a signed-in person
 * who joins with it gets {@code role} on the item and everything inside it. The token is 128 random bits, so it
 * cannot be guessed, only shared.
 */
public record ShareLink(String token, Role role) {
}
