package com.lld.filestorage.sync;

import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.concurrent.ConcurrentSkipListMap;
import java.util.concurrent.atomic.AtomicLong;

/**
 * An append-only journal of changes with increasing sequence numbers. A device keeps the last sequence it has
 * seen (its cursor) and asks for what came after. The drive appends only while holding its tree lock for
 * writing and reads while holding it for reading, so a reader never sees change 7 before change 6 is there.
 */
public final class ChangeLog {

    private final ConcurrentSkipListMap<Long, Change> changes = new ConcurrentSkipListMap<>();
    private final AtomicLong sequence = new AtomicLong();

    public Change append(String nodeId, ChangeKind kind, Instant at, Set<String> before, Set<String> after) {
        Change change = new Change(sequence.incrementAndGet(), nodeId, kind, at, before, after);
        changes.put(change.sequence(), change);
        return change;
    }

    public ChangePage since(String userId, long cursor, int limit) {
        if (limit < 1) {
            throw new IllegalArgumentException("A page holds at least one change");
        }
        List<ChangeView> views = new ArrayList<>();
        long last = cursor;
        for (Change change : changes.tailMap(cursor, false).values()) {
            if (views.size() == limit) {
                return new ChangePage(views, last, true);
            }
            last = change.sequence();
            if (change.concerns(userId)) {
                views.add(new ChangeView(change.sequence(), change.nodeId(), change.kind(),
                        change.audienceAfter().contains(userId)));
            }
        }
        return new ChangePage(views, last, false);
    }

    public long latest() {
        return sequence.get();
    }
}
