package com.lld.socialmedia.feed;

import java.util.Collection;
import java.util.Iterator;
import java.util.NoSuchElementException;
import java.util.PriorityQueue;

/**
 * Merges sources of ids, each newest first, into one stream newest first, each id once. A max-heap holds the head of
 * every source: each id costs O(log k) for k sources, and only as many ids are read as the caller takes, so merging
 * 2,000 followees' outboxes for a page of 20 reads about 2,020 ids, not every post they wrote.
 */
final class KWayMerge implements Iterator<Long> {

    private record Head(long id, Iterator<Long> rest) {
    }

    private final PriorityQueue<Head> heap = new PriorityQueue<>((a, b) -> Long.compare(b.id(), a.id()));
    private long last = Long.MIN_VALUE;
    private Long pending;

    KWayMerge(Collection<Iterator<Long>> sources) {
        for (Iterator<Long> source : sources) {
            if (source.hasNext()) {
                heap.add(new Head(source.next(), source));
            }
        }
    }

    @Override
    public boolean hasNext() {
        while (pending == null && !heap.isEmpty()) {
            Head head = heap.poll();
            if (head.rest().hasNext()) {
                heap.add(new Head(head.rest().next(), head.rest()));
            }
            if (head.id() != last) {
                pending = head.id();
            }
        }
        return pending != null;
    }

    @Override
    public Long next() {
        if (!hasNext()) {
            throw new NoSuchElementException();
        }
        last = pending;
        pending = null;
        return last;
    }
}
