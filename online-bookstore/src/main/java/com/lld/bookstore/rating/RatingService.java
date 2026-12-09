package com.lld.bookstore.rating;

import com.lld.bookstore.BookstoreException;
import com.lld.bookstore.catalog.CatalogService;

import java.time.Clock;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;
import java.util.stream.IntStream;

/**
 * Reviews and star ratings. One review per customer per work: writing again edits it. A rating without text is
 * published at once; text waits for moderation, and while an edit waits the earlier version stays live. A work's
 * reviews, star counts and votes change under that work's lock, and the store-wide totals behind the Bayesian prior
 * are updated inside the same lock, so a scrubber can check one against the other.
 */
public final class RatingService {

    /** How reviews are listed. Most helpful ranks by the Wilson lower bound, not by the raw share of helpful votes. */
    public enum ReviewOrder { MOST_HELPFUL, NEWEST }

    /** 95% confidence. */
    private static final double Z = 1.959964;
    /** The prior's mean before the store has a single rating. */
    private static final double FIRST_MEAN = 3.0;

    private record Version(int stars, String text, Instant at) {
    }

    /** Guarded by the lock of its work's {@link WorkRatings}. */
    private static final class Review {
        final String id;
        final String workId;
        final String customerId;
        boolean verified;
        Version published;
        Version pending;
        String rejection;
        final Map<String, Boolean> votes = new HashMap<>();
        int helpful;
        int unhelpful;

        Review(String id, String workId, String customerId) {
            this.id = id;
            this.workId = workId;
            this.customerId = customerId;
        }
    }

    /** One work's reviews and the counts of its published stars; guarded by itself. */
    private static final class WorkRatings {
        final int[] histogram = new int[5];
        long sum;
        int count;
        final Map<String, Review> byCustomer = new HashMap<>();
    }

    private final CatalogService catalog;
    private final Clock clock;
    private final PurchaseCheck purchases;
    private final int priorWeight;
    private final Map<String, WorkRatings> works = new ConcurrentHashMap<>();
    private final Map<String, Review> reviews = new ConcurrentHashMap<>();
    private final AtomicLong totalStars = new AtomicLong();
    private final AtomicLong totalRatings = new AtomicLong();
    private final AtomicInteger sequence = new AtomicInteger(1000);
    private final List<RatingListener> listeners = new CopyOnWriteArrayList<>();

    /** @param priorWeight how many imaginary average reviews each work starts with */
    public RatingService(CatalogService catalog, Clock clock, PurchaseCheck purchases, int priorWeight) {
        if (priorWeight < 1) {
            throw new IllegalArgumentException("The prior needs a weight of at least 1");
        }
        this.catalog = catalog;
        this.clock = clock;
        this.purchases = purchases;
        this.priorWeight = priorWeight;
    }

    public void addListener(RatingListener listener) {
        listeners.add(listener);
    }

    /**
     * Writes or edits the customer's review of a work and returns its id. Without text it is a plain rating and is
     * published at once; with text it waits for moderation, and a published earlier version stays live meanwhile.
     */
    public String submit(String customerId, String workId, int stars, String text) {
        if (stars < 1 || stars > 5) {
            throw new BookstoreException("A rating is 1 to 5 stars, not " + stars);
        }
        catalog.work(workId);
        String body = text == null ? "" : text.strip();
        if (body.length() > 5_000) {
            throw new BookstoreException("A review can be at most 5,000 characters");
        }
        WorkRatings work = ratingsOf(workId);
        boolean changed;
        String id;
        synchronized (work) {
            Review review = work.byCustomer.computeIfAbsent(customerId,
                    c -> new Review("R-" + sequence.incrementAndGet(), workId, c));
            reviews.putIfAbsent(review.id, review);
            review.verified = purchases.hasBought(customerId, workId);
            Version version = new Version(stars, body, clock.instant());
            if (body.isEmpty()) {
                publish(work, review, version);
                review.pending = null;
                changed = true;
            } else {
                review.pending = version;
                changed = false;
            }
            id = review.id;
        }
        if (changed) {
            listeners.forEach(listener -> listener.ratingChanged(workId));
        }
        return id;
    }

    /** Approves or rejects the version waiting for moderation. A rejected edit leaves the published version live. */
    public void moderate(String reviewId, boolean approve, String reason) {
        Review review = review(reviewId);
        WorkRatings work = ratingsOf(review.workId);
        synchronized (work) {
            if (review.pending == null) {
                throw new BookstoreException("Review " + reviewId + " has nothing waiting for moderation");
            }
            if (approve) {
                publish(work, review, review.pending);
                review.rejection = null;
            } else {
                review.rejection = reason;
            }
            review.pending = null;
        }
        if (approve) {
            listeners.forEach(listener -> listener.ratingChanged(review.workId));
        }
    }

    /** One vote per customer per review; voting again changes the vote. Nobody votes on their own review. */
    public void vote(String voterId, String reviewId, boolean helpful) {
        Review review = review(reviewId);
        synchronized (ratingsOf(review.workId)) {
            if (review.customerId.equals(voterId)) {
                throw new BookstoreException("You cannot vote on your own review");
            }
            if (review.published == null) {
                throw new BookstoreException("Review " + reviewId + " is not published");
            }
            Boolean before = review.votes.put(voterId, helpful);
            if (before != null) {
                if (before) {
                    review.helpful--;
                } else {
                    review.unhelpful--;
                }
            }
            if (helpful) {
                review.helpful++;
            } else {
                review.unhelpful++;
            }
        }
    }

    /** Published reviews of a work. */
    public List<ReviewView> reviews(String workId, ReviewOrder order) {
        WorkRatings work = ratingsOf(workId);
        List<Review> published = new ArrayList<>();
        List<ReviewView> views = new ArrayList<>();
        synchronized (work) {
            work.byCustomer.values().stream().filter(r -> r.published != null).forEach(published::add);
            Comparator<Review> newest = Comparator.comparing((Review r) -> r.published.at()).reversed()
                    .thenComparing(r -> r.id);
            published.sort(order == ReviewOrder.NEWEST ? newest
                    : Comparator.comparingDouble((Review r) -> -wilsonLowerBound(r.helpful, r.helpful + r.unhelpful))
                    .thenComparing(newest));
            published.forEach(r -> views.add(view(r)));
        }
        return views;
    }

    /** The review as its author sees it, including a version waiting for moderation. */
    public ReviewView view(String reviewId) {
        Review review = review(reviewId);
        synchronized (ratingsOf(review.workId)) {
            return view(review);
        }
    }

    public RatingSummary summary(String workId) {
        WorkRatings work = ratingsOf(workId);
        synchronized (work) {
            double average = work.count == 0 ? 0 : (double) work.sum / work.count;
            return new RatingSummary(workId, work.count, average, prior().bayesian(work.sum, work.count),
                    IntStream.of(percentages(work.histogram)).boxed().toList());
        }
    }

    /** The work's published star total and count, for the search index. */
    public long[] totals(String workId) {
        WorkRatings work = works.get(workId);
        if (work == null) {
            return new long[] {0, 0};
        }
        synchronized (work) {
            return new long[] {work.sum, work.count};
        }
    }

    /**
     * The store-wide prior. The two totals are read one after the other, so under heavy writing the mean may mix
     * two moments; that is harmless for a prior, which is refreshed with every search snapshot anyway.
     */
    public Prior prior() {
        long count = totalRatings.get();
        double mean = count == 0 ? FIRST_MEAN : Math.min(5, Math.max(1, (double) totalStars.get() / count));
        return new Prior(mean, priorWeight);
    }

    /**
     * Lower bound of the 95% Wilson score interval for the share of helpful votes: one vote out of one scores about
     * 0.21, ninety out of a hundred about 0.83, so a review needs evidence, not luck, to rank first.
     */
    public static double wilsonLowerBound(int positive, int total) {
        if (total == 0) {
            return 0;
        }
        double share = (double) positive / total;
        double z2 = Z * Z;
        return (share + z2 / (2 * total) - Z * Math.sqrt((share * (1 - share) + z2 / (4 * total)) / total))
                / (1 + z2 / total);
    }

    /**
     * Whole percentages that add up to exactly 100, by the largest remainder method: round every share down, then
     * give the missing points to the largest remainders (ties to the higher star). Rounding each share on its own
     * can show 33 + 33 + 33 = 99.
     */
    public static int[] percentages(int[] counts) {
        int total = Arrays.stream(counts).sum();
        int[] result = new int[counts.length];
        if (total == 0) {
            return result;
        }
        int given = 0;
        for (int i = 0; i < counts.length; i++) {
            result[i] = counts[i] * 100 / total;
            given += result[i];
        }
        Integer[] order = IntStream.range(0, counts.length).boxed().toArray(Integer[]::new);
        Arrays.sort(order, Comparator.comparingInt((Integer i) -> -(counts[i] * 100 % total))
                .thenComparing(Comparator.reverseOrder()));
        for (int k = 0; k < 100 - given; k++) {
            result[order[k]]++;
        }
        return result;
    }

    /** Recounts every work's stars from its reviews and compares them, and the store totals, with what is kept. */
    public List<String> check() {
        List<String> problems = new ArrayList<>();
        long stars = 0;
        long ratings = 0;
        for (Map.Entry<String, WorkRatings> entry : works.entrySet()) {
            WorkRatings work = entry.getValue();
            synchronized (work) {
                int[] histogram = new int[5];
                long sum = 0;
                for (Review review : work.byCustomer.values()) {
                    if (review.published != null) {
                        histogram[review.published.stars() - 1]++;
                        sum += review.published.stars();
                    }
                }
                int count = Arrays.stream(histogram).sum();
                if (!Arrays.equals(histogram, work.histogram) || sum != work.sum || count != work.count) {
                    problems.add("Work " + entry.getKey() + " keeps " + work.count + " ratings summing to " + work.sum
                            + " but its reviews give " + count + " summing to " + sum);
                }
                stars += work.sum;
                ratings += work.count;
            }
        }
        if (stars != totalStars.get() || ratings != totalRatings.get()) {
            problems.add("Store totals are " + totalRatings.get() + " ratings / " + totalStars.get()
                    + " stars, but the works add up to " + ratings + " / " + stars);
        }
        return problems;
    }

    private void publish(WorkRatings work, Review review, Version version) {
        if (review.published != null) {
            count(work, review.published.stars(), -1);
        }
        review.published = version;
        count(work, version.stars(), 1);
    }

    private void count(WorkRatings work, int stars, int delta) {
        work.histogram[stars - 1] += delta;
        work.sum += (long) stars * delta;
        work.count += delta;
        totalStars.addAndGet((long) stars * delta);
        totalRatings.addAndGet(delta);
    }

    private ReviewView view(Review review) {
        Version shown = review.published != null ? review.published : review.pending;
        ReviewView.Status status = review.published != null ? ReviewView.Status.PUBLISHED
                : review.pending != null ? ReviewView.Status.PENDING : ReviewView.Status.REJECTED;
        int stars = shown == null ? 0 : shown.stars();
        String text = shown == null ? "" : shown.text();
        return new ReviewView(review.id, review.workId, review.customerId, stars, text, review.verified, status,
                review.helpful, review.unhelpful, review.published != null && review.pending != null, review.rejection);
    }

    private Review review(String reviewId) {
        Review review = reviews.get(reviewId);
        if (review == null) {
            throw new BookstoreException("There is no review " + reviewId);
        }
        return review;
    }

    private WorkRatings ratingsOf(String workId) {
        return works.computeIfAbsent(workId, id -> new WorkRatings());
    }
}
