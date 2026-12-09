package com.lld.socialmedia.post;

/**
 * One line of a conversation, indented by {@code depth}. A post the reader may not see, or that was deleted, still
 * gets a line (a {@code placeholder} and no post) when replies the reader may see hang below it, so the shape of the
 * conversation survives; otherwise it and its hidden replies are left out.
 */
public record ThreadLine(int depth, PostView post, String placeholder) {

    public boolean hidden() {
        return post == null;
    }
}
