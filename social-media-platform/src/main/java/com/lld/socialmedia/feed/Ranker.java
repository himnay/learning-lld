package com.lld.socialmedia.feed;

import com.lld.socialmedia.id.Snowflake;
import com.lld.socialmedia.post.PostView;

import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.Iterator;
import java.util.LinkedList;
import java.util.List;

/**
 * Orders a "top" feed session. Each item gets
 * <pre>
 *   score = (1 + ln(1 + likes + 2 reposts + 3 replies))   engagement, damped so one viral post cannot drown the rest
 *         x (1 + ln(1 + affinity))                         how often the reader engages with the author
 *         x 0.5 ^ (age / 6 h)                              freshness, from when the entry reached the feed
 * </pre>
 * then a diversity pass picks, at each position, the best item whose author differs from the previous one, so one
 * prolific author cannot fill the screen. A real system learns these weights; the shape (engagement x affinity x decay,
 * then re-ranking for diversity) is the part that matters in the design.
 */
final class Ranker {

    static final double HALF_LIFE_HOURS = 6;

    private record Scored(FeedItem item, double score) {
    }

    private final Affinity affinity;

    Ranker(Affinity affinity) {
        this.affinity = affinity;
    }

    double score(String reader, FeedItem item, Instant now) {
        PostView post = item.post();
        double engagement = post.likes() + 2.0 * post.reposts() + 3.0 * post.replies();
        double quality = 1 + Math.log1p(engagement);
        double bond = 1 + Math.log1p(affinity.score(reader, post.author()));
        double ageHours = Math.max(0, Duration.between(Snowflake.timeOf(item.sortKey()), now).toMillis() / 3_600_000.0);
        double freshness = Math.pow(0.5, ageHours / HALF_LIFE_HOURS);
        return quality * bond * freshness;
    }

    List<FeedItem> rank(String reader, List<FeedItem> items, Instant now) {
        List<Scored> scored = new ArrayList<>(items.size());
        for (FeedItem item : items) {
            scored.add(new Scored(item, score(reader, item, now)));
        }
        scored.sort(Comparator.comparingDouble(Scored::score).reversed()
                .thenComparing(Comparator.comparingLong((Scored s) -> s.item().sortKey()).reversed()));
        LinkedList<FeedItem> rest = new LinkedList<>();
        scored.forEach(s -> rest.add(s.item()));
        List<FeedItem> ranked = new ArrayList<>(items.size());
        while (!rest.isEmpty()) {
            String previous = ranked.isEmpty() ? null : ranked.get(ranked.size() - 1).post().author();
            FeedItem pick = null;
            for (Iterator<FeedItem> it = rest.iterator(); it.hasNext(); ) {
                FeedItem candidate = it.next();
                if (!candidate.post().author().equals(previous)) {
                    pick = candidate;
                    it.remove();
                    break;
                }
            }
            ranked.add(pick != null ? pick : rest.removeFirst());
        }
        return ranked;
    }
}
