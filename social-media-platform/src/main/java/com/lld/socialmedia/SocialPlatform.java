package com.lld.socialmedia;

import com.lld.socialmedia.feed.FeedService;
import com.lld.socialmedia.graph.SocialGraph;
import com.lld.socialmedia.id.Snowflake;
import com.lld.socialmedia.notify.NotificationService;
import com.lld.socialmedia.post.PostService;
import com.lld.socialmedia.post.PostStore;
import com.lld.socialmedia.post.Visibility;
import com.lld.socialmedia.trend.TrendListener;
import com.lld.socialmedia.trend.TrendSettings;
import com.lld.socialmedia.trend.TrendingService;
import com.lld.socialmedia.user.UserService;

import java.time.Clock;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.Executor;

/**
 * Wires the services together. Posting knows nothing of feeds, trends or notifications: they listen to posts and to
 * the graph (observer pattern), so each can move to its own service behind a queue without touching the others.
 */
public final class SocialPlatform {

    public final Clock clock;
    public final Settings settings;
    public final UserService users;
    public final SocialGraph graph;
    public final PostStore store;
    public final Visibility visibility;
    public final PostService posts;
    public final FeedService feed;
    public final TrendingService trends;
    public final NotificationService notifications;

    /**
     * @param fanout   runs fan-outs: {@code Runnable::run} to finish them before posting returns, a thread pool to run
     *                 them in the background as production would
     * @param workerId this server's Snowflake worker id, unique among servers
     */
    public SocialPlatform(Clock clock, Settings settings, TrendSettings trendSettings, Executor fanout, int workerId) {
        this.clock = clock;
        this.settings = settings;
        this.users = new UserService(clock);
        this.graph = new SocialGraph(users, settings);
        this.store = new PostStore();
        this.visibility = new Visibility(graph, store);
        this.posts = new PostService(clock, settings, new Snowflake(clock, workerId), users, graph, store, visibility);
        this.feed = new FeedService(clock, settings, users, graph, store, visibility, fanout);
        this.trends = new TrendingService(clock, trendSettings);
        this.notifications = new NotificationService(clock, users, graph, store, visibility);
        posts.addListener(feed);
        posts.addListener(new TrendListener(graph, store, trends));
        posts.addListener(notifications);
        graph.addListener(feed);
        graph.addListener(notifications);
    }

    /** Every service's invariants and undelivered events, checked at rest (no writes in flight). Empty when all hold. */
    public List<String> check() {
        List<String> problems = new ArrayList<>();
        problems.addAll(graph.check());
        problems.addAll(posts.check());
        problems.addAll(feed.check());
        problems.addAll(notifications.check());
        graph.deadLetters().forEach(event -> problems.add("Not delivered to every listener: " + event));
        posts.deadLetters().forEach(event -> problems.add("Not delivered to every listener: " + event));
        return problems;
    }
}
