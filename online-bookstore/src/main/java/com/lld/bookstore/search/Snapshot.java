package com.lld.bookstore.search;

import com.lld.bookstore.rating.Prior;

import java.util.BitSet;
import java.util.List;

/**
 * A point-in-time view of the index: segments, which of their documents are deleted, and the rating prior of the
 * moment. Readers take the current snapshot from a volatile field and never lock. A deletion set is copied before it
 * is changed, so a published snapshot never changes.
 */
record Snapshot(long version, List<Segment> segments, List<BitSet> deleted, Prior prior) {

    boolean live(int segment, int ordinal) {
        return !deleted.get(segment).get(ordinal);
    }

    /** Documents counted by BM25, deleted ones included until a merge removes them (as Lucene does). */
    int totalDocs() {
        return segments.stream().mapToInt(s -> s.docs.size()).sum();
    }

    int liveDocs() {
        int live = 0;
        for (int i = 0; i < segments.size(); i++) {
            live += segments.get(i).docs.size() - deleted.get(i).cardinality();
        }
        return live;
    }
}
