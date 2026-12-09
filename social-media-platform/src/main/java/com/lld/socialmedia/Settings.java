package com.lld.socialmedia;

import java.time.Duration;

/**
 * The platform's tunables. {@link #defaults()} holds production-like values; tests shrink them so that celebrities,
 * full timelines and inactive users appear with a handful of users.
 *
 * @param celebrityAt      followers at which an account's posts stop being pushed to followers and are pulled instead
 * @param timelineCapacity entries kept in each home timeline; older ones are trimmed
 * @param followBackfill   recent posts copied into a timeline when its owner follows someone
 * @param fanoutBatch      followers per fan-out delivery task
 * @param sessionSize      most items in one ranked feed session
 * @param sessionTtl       how long a ranked session's pages stay readable
 * @param inactiveAfter    followers inactive this long get no pushed posts; their timeline is rebuilt when they return
 * @param postBurst        posts a user may make at once
 * @param postEvery        one more post allowed per this interval
 */
public record Settings(int celebrityAt, int timelineCapacity, int followBackfill, int fanoutBatch, int sessionSize,
                       Duration sessionTtl, Duration inactiveAfter, int postBurst, Duration postEvery) {

    public Settings {
        if (celebrityAt < 2 || timelineCapacity < 1 || followBackfill < 0 || fanoutBatch < 1 || sessionSize < 1
                || postBurst < 1) {
            throw new IllegalArgumentException("Settings out of range");
        }
        if (sessionTtl.isNegative() || sessionTtl.isZero() || inactiveAfter.isNegative() || inactiveAfter.isZero()
                || postEvery.isNegative() || postEvery.isZero()) {
            throw new IllegalArgumentException("Durations must be positive");
        }
    }

    public static Settings defaults() {
        return new Settings(10_000, 800, 20, 1_000, 500, Duration.ofMinutes(10), Duration.ofDays(30), 10,
                Duration.ofSeconds(30));
    }

    /**
     * Followers below which a celebrity's posts are pushed again: half the threshold, so an account hovering around
     * the threshold does not flip between push and pull with every follow and unfollow (hysteresis).
     */
    public int ordinaryBelow() {
        return celebrityAt / 2;
    }

    public Settings withCelebrityAt(int followers) {
        return new Settings(followers, timelineCapacity, followBackfill, fanoutBatch, sessionSize, sessionTtl,
                inactiveAfter, postBurst, postEvery);
    }

    public Settings withTimelineCapacity(int entries) {
        return new Settings(celebrityAt, entries, followBackfill, fanoutBatch, sessionSize, sessionTtl, inactiveAfter,
                postBurst, postEvery);
    }

    public Settings withFollowBackfill(int entries) {
        return new Settings(celebrityAt, timelineCapacity, entries, fanoutBatch, sessionSize, sessionTtl, inactiveAfter,
                postBurst, postEvery);
    }

    public Settings withFanoutBatch(int followers) {
        return new Settings(celebrityAt, timelineCapacity, followBackfill, followers, sessionSize, sessionTtl,
                inactiveAfter, postBurst, postEvery);
    }

    public Settings withSessionSize(int items) {
        return new Settings(celebrityAt, timelineCapacity, followBackfill, fanoutBatch, items, sessionTtl, inactiveAfter,
                postBurst, postEvery);
    }

    public Settings withPostRate(int burst, Duration every) {
        return new Settings(celebrityAt, timelineCapacity, followBackfill, fanoutBatch, sessionSize, sessionTtl,
                inactiveAfter, burst, every);
    }
}
