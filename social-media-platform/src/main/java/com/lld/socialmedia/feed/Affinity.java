package com.lld.socialmedia.feed;

import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/** How often a reader has engaged with an author (likes, replies, reposts): the ranking's sense of closeness. */
final class Affinity {

    private final Map<String, Map<String, Integer>> interactions = new ConcurrentHashMap<>();

    void record(String from, String to) {
        if (!from.equals(to)) {
            interactions.computeIfAbsent(from, k -> new ConcurrentHashMap<>()).merge(to, 1, Integer::sum);
        }
    }

    int score(String from, String to) {
        return interactions.getOrDefault(from, Map.of()).getOrDefault(to, 0);
    }
}
