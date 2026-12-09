package com.lld.socialmedia.post;

import com.lld.socialmedia.SocialException;

import java.util.Objects;

/**
 * What a user asks to publish. {@link #of} gives a public post anyone may reply to, with no idempotency key; the
 * withers return copies, so a draft can serve as a template.
 *
 * @param key     the client's idempotency key: a retry with the same key and the same content returns the first post
 * @param replyTo the post replied to, or null for a new conversation
 */
public record Draft(String author, String text, Audience audience, ReplyPolicy replyPolicy, String key, Long replyTo) {

    public Draft {
        Objects.requireNonNull(audience, "audience");
        Objects.requireNonNull(replyPolicy, "replyPolicy");
        if (key != null && key.isBlank()) {
            throw new SocialException("An idempotency key cannot be blank");
        }
    }

    public static Draft of(String author, String text) {
        return new Draft(author, text, Audience.PUBLIC, ReplyPolicy.EVERYONE, null, null);
    }

    public Draft withAudience(Audience newAudience) {
        return new Draft(author, text, newAudience, replyPolicy, key, replyTo);
    }

    public Draft withReplyPolicy(ReplyPolicy policy) {
        return new Draft(author, text, audience, policy, key, replyTo);
    }

    public Draft withKey(String newKey) {
        return new Draft(author, text, audience, replyPolicy, newKey, replyTo);
    }

    public Draft inReplyTo(long postId) {
        return new Draft(author, text, audience, replyPolicy, key, postId);
    }
}
