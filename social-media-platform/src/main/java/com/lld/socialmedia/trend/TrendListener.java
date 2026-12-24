package com.lld.socialmedia.trend;

import com.lld.socialmedia.graph.SocialGraph;
import com.lld.socialmedia.post.Audience;
import com.lld.socialmedia.post.Post;
import com.lld.socialmedia.post.PostListener;
import com.lld.socialmedia.post.PostStore;

/**
 * Feeds trending from published posts. Only public posts of public accounts count: trends are public, and counting
 * followers-only or private posts would leak what private conversations are about. A repost counts as its reposter
 * using the original's tags (a repost is a vote), unless the reposter's account is private. Edits do not count, so a
 * tag cannot be pushed by editing. Trending also never sees who may read a post later; a post that goes private
 * afterwards stays counted, which is one reason trend counts are approximate.
 */
public final class TrendListener implements PostListener {

    private final SocialGraph graph;
    private final PostStore store;
    private final TrendingService trends;

    public TrendListener(SocialGraph graph, PostStore store, TrendingService trends) {
        this.graph = graph;
        this.store = store;
        this.trends = trends;
    }

    @Override
    public void published(Post post) {
        Post source = store.original(post);
        if (!source.hashtags().isEmpty() && open(post) && open(source) && open(store.require(source.rootId()))) {
            trends.record(post.author(), source.hashtags(), post.createdAt());
        }
    }

    /** Public post, public account. Checked for a reply's root too: a public reply can sit in a private conversation. */
    private boolean open(Post post) {
        return post.audience() == Audience.PUBLIC && !graph.isPrivate(post.author());
    }
}
