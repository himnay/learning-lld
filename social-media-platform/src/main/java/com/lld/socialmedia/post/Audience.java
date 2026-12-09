package com.lld.socialmedia.post;

/** Who may see a post. A private account narrows every audience to its approved followers. */
public enum Audience {
    PUBLIC,
    FOLLOWERS,
    /** The author's close-friends list as it is when the post is read, not when it was written. */
    CLOSE_FRIENDS
}
