package com.lld.socialmedia.notify;

public enum NotificationType {
    FOLLOW,
    FOLLOW_REQUEST,
    FOLLOW_ACCEPTED,
    LIKE,
    REPOST,
    REPLY,
    MENTION;

    /** Unread notifications of these types about one post (or, for follows, about the user) merge into one line. */
    boolean grouped() {
        return this == FOLLOW || this == LIKE || this == REPOST;
    }

    /** One actor triggers at most one of these per post, however often they like, unlike and like again. */
    boolean once() {
        return grouped() || this == FOLLOW_REQUEST;
    }
}
