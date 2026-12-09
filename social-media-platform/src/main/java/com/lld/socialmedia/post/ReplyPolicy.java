package com.lld.socialmedia.post;

/** Who may reply. The root post's policy governs every reply in its conversation; the root's author always may. */
public enum ReplyPolicy {
    EVERYONE,
    /** Only accounts the root's author follows. */
    FOLLOWED,
    /** Only accounts the root post mentions. */
    MENTIONED
}
