package com.lld.socialmedia.feed;

import com.lld.socialmedia.post.PostView;

/**
 * One feed entry as shown: the post, and who reposted it when it arrived as a repost.
 *
 * @param sortKey the timeline entry's id (the repost's id for a repost), which is also when it entered the feed
 */
public record FeedItem(long sortKey, PostView post, String repostedBy) {
}
