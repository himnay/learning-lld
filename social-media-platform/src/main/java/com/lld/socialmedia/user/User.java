package com.lld.socialmedia.user;

import java.time.Instant;

/** A registered user. The handle is the user's id: lower case, unique and never changed. */
public record User(String handle, String displayName, Instant joinedAt) {
}
