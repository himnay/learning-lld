package com.lld.socialmedia.feed;

import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.Comparator;
import java.util.Iterator;
import java.util.List;
import java.util.NavigableSet;
import java.util.NoSuchElementException;
import java.util.TreeSet;
import java.util.function.Predicate;

/**
 * One user's home timeline: the ids of the newest entries pushed to them, newest first, at most {@code capacity}.
 * Ids, not copies: an edit or a delete shows everywhere at once, and an entry costs 8 bytes (a list of 800 longs per
 * user in a cache such as Redis). Adding an id twice changes nothing, so a fan-out and a backfill racing to add one
 * post leave one entry.
 *
 * <p>{@code stale} marks a timeline that missed pushes while its owner was inactive; it is rebuilt on their next read.
 */
final class Timeline {

    private static final int CHUNK = 64;

    private final int capacity;
    private final NavigableSet<Long> ids = new TreeSet<>(Comparator.reverseOrder());
    private boolean stale;

    Timeline(int capacity) {
        this.capacity = capacity;
    }

    synchronized void add(long id) {
        ids.add(id);
        trim();
    }

    synchronized void addAll(Collection<Long> more) {
        ids.addAll(more);
        trim();
    }

    synchronized void removeIf(Predicate<Long> drop) {
        ids.removeIf(drop);
    }

    synchronized void markStale() {
        stale = true;
    }

    /** Reads and clears the stale mark in one step, so two concurrent reads do not both rebuild. */
    synchronized boolean takeStale() {
        boolean was = stale;
        stale = false;
        return was;
    }

    synchronized boolean stale() {
        return stale;
    }

    synchronized int size() {
        return ids.size();
    }

    synchronized List<Long> snapshot() {
        return List.copyOf(ids);
    }

    /** Ids below {@code bound}, newest first, copied a chunk at a time: no lock is held between chunks. */
    Iterator<Long> newestBelow(long bound) {
        return new Iterator<>() {
            private long next = bound;
            private Iterator<Long> chunk = Collections.emptyIterator();
            private boolean exhausted;

            @Override
            public boolean hasNext() {
                if (chunk.hasNext()) {
                    return true;
                }
                if (exhausted) {
                    return false;
                }
                List<Long> more = below(next);
                exhausted = more.size() < CHUNK;
                if (more.isEmpty()) {
                    return false;
                }
                next = more.get(more.size() - 1);
                chunk = more.iterator();
                return true;
            }

            @Override
            public Long next() {
                if (!hasNext()) {
                    throw new NoSuchElementException();
                }
                return chunk.next();
            }
        };
    }

    private synchronized List<Long> below(long bound) {
        List<Long> out = new ArrayList<>(CHUNK);
        for (Long id : ids.tailSet(bound, false)) {
            if (out.size() == CHUNK) {
                break;
            }
            out.add(id);
        }
        return out;
    }

    private void trim() {
        while (ids.size() > capacity) {
            ids.pollLast();
        }
    }
}
