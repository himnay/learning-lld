package com.lld.socialmedia.graph;

/** What a follow did. */
public enum FollowResult {
    /** The follow took effect. */
    FOLLOWING,
    /** The account is private: a request now waits for its owner. */
    REQUESTED,
    /** Nothing changed: the user already follows the account. */
    ALREADY_FOLLOWING,
    /** Nothing changed: a request is already waiting. */
    ALREADY_REQUESTED
}
