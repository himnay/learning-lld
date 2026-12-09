package com.lld.bookstore.recommend;

import com.lld.bookstore.catalog.CatalogService;
import com.lld.bookstore.catalog.Categories;
import com.lld.bookstore.catalog.Series;
import com.lld.bookstore.catalog.Work;
import com.lld.bookstore.order.PurchaseListener;

import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.PriorityQueue;
import java.util.Set;
import java.util.TreeSet;
import java.util.concurrent.locks.ReentrantReadWriteLock;

/**
 * Recommendations from purchases.
 *
 * <ul>
 *   <li><b>Also bought</b>: item-to-item collaborative filtering over distinct buyers. Two works are similar by the
 *       cosine of their buyer sets, co-buyers / sqrt(buyers(a) x buyers(b)), so a bestseller that everybody buys does
 *       not top every list. Pairs with fewer than {@link #MIN_SUPPORT} co-buyers are ignored as noise.</li>
 *   <li><b>For you</b>: the next unowned book of each series the customer reads, then works similar to what they
 *       own, then what is popular now (all a new customer gets: the cold start).</li>
 *   <li><b>Bestsellers</b>: sales with exponential time decay, kept by forward decay: each sale adds
 *       e^(lambda x (t - epoch)), which ranks exactly like the decayed sum without touching every score as time
 *       passes. The epoch moves forward before the weights could overflow.</li>
 * </ul>
 *
 * Counts are kept online under a read-write lock; a production system would recompute similarities in a batch job
 * and serve them from a key-value store.
 */
public final class RecommendationService implements PurchaseListener {

    /** Pairs bought together by fewer customers than this are noise, not a signal. */
    public static final int MIN_SUPPORT = 2;
    /** Rebase once a weight would pass e^300, far below where a double overflows (about e^709). */
    private static final double REBASE_AT = 300;

    private record Scored(String workId, double score, int together) {
    }

    private static final Comparator<Scored> BEST_FIRST = Comparator.comparingDouble((Scored s) -> -s.score())
            .thenComparingInt(s -> -s.together()).thenComparing(Scored::workId);

    private final CatalogService catalog;
    /** Decay per second: ln 2 / half-life. */
    private final double lambda;
    private final ReentrantReadWriteLock lock = new ReentrantReadWriteLock();
    private final Map<String, Set<String>> owned = new HashMap<>();
    private final Map<String, Integer> buyers = new HashMap<>();
    private final Map<String, Map<String, Integer>> together = new HashMap<>();
    private final Map<String, Double> heat = new HashMap<>();
    private Instant epoch;

    public RecommendationService(CatalogService catalog, Duration halfLife, Instant epoch) {
        if (halfLife.isZero() || halfLife.isNegative()) {
            throw new IllegalArgumentException("A half-life must be positive");
        }
        this.catalog = catalog;
        this.lambda = Math.log(2) / (halfLife.toMillis() / 1000.0);
        this.epoch = epoch;
    }

    @Override
    public void purchased(String customerId, Collection<String> workIds, Instant at) {
        Set<String> works = new TreeSet<>(workIds);
        lock.writeLock().lock();
        try {
            Set<String> mine = owned.computeIfAbsent(customerId, c -> new HashSet<>());
            for (String work : works) {
                if (mine.add(work)) {
                    buyers.merge(work, 1, Integer::sum);
                    for (String other : mine) {
                        if (!other.equals(work)) {
                            together.computeIfAbsent(work, w -> new HashMap<>()).merge(other, 1, Integer::sum);
                            together.computeIfAbsent(other, w -> new HashMap<>()).merge(work, 1, Integer::sum);
                        }
                    }
                }
            }
            double weight = weight(at);
            works.forEach(work -> heat.merge(work, weight, Double::sum));
        } finally {
            lock.writeLock().unlock();
        }
    }

    /** Works most often bought by the same customers as this one, by cosine similarity. */
    public List<Recommendation> alsoBought(String workId, int limit) {
        String title = catalog.work(workId).title();
        lock.readLock().lock();
        try {
            return similar(workId, Set.of(workId), limit).stream().map(s -> new Recommendation(s.workId(),
                    titleOf(s.workId()), "Customers who bought " + title + " also bought this")).toList();
        } finally {
            lock.readLock().unlock();
        }
    }

    /** Next in series, then similar to what the customer owns, then popular now; never something they own. */
    public List<Recommendation> forCustomer(String customerId, int limit) {
        lock.readLock().lock();
        try {
            Set<String> mine = owned.getOrDefault(customerId, Set.of());
            Map<String, Recommendation> picks = new LinkedHashMap<>();
            Set<String> series = new TreeSet<>();
            mine.stream().map(id -> catalog.work(id).series()).filter(Objects::nonNull).map(Series::name).forEach(series::add);
            for (String name : series) {
                catalog.series(name).stream().filter(w -> !mine.contains(w.id()) && sellable(w.id())).findFirst()
                        .ifPresent(w -> picks.putIfAbsent(w.id(), new Recommendation(w.id(), w.title(),
                                "Next in " + name + ": book " + w.series().number())));
            }
            Map<String, Double> score = new HashMap<>();
            Map<String, Scored> strongest = new HashMap<>();
            for (String work : new TreeSet<>(mine)) {
                for (Scored s : similar(work, mine, Integer.MAX_VALUE)) {
                    score.merge(s.workId(), s.score(), Double::sum);
                    Scored best = strongest.get(s.workId());
                    if (best == null || s.score() > best.score()) {
                        strongest.put(s.workId(), new Scored(work, s.score(), s.together()));
                    }
                }
            }
            score.entrySet().stream()
                    .sorted(Comparator.comparingDouble((Map.Entry<String, Double> e) -> -e.getValue()).thenComparing(Map.Entry::getKey))
                    .forEach(e -> picks.putIfAbsent(e.getKey(), new Recommendation(e.getKey(), titleOf(e.getKey()),
                            "Because you bought " + titleOf(strongest.get(e.getKey()).workId()))));
            for (Scored hot : hottest(null, Integer.MAX_VALUE)) {
                if (picks.size() >= limit) {
                    break;
                }
                if (!mine.contains(hot.workId())) {
                    picks.putIfAbsent(hot.workId(), new Recommendation(hot.workId(), titleOf(hot.workId()), "Popular right now"));
                }
            }
            return picks.values().stream().limit(limit).toList();
        } finally {
            lock.readLock().unlock();
        }
    }

    /** Most sold recently, optionally within a category (and everything below it). */
    public List<Recommendation> bestsellers(String category, int limit) {
        lock.readLock().lock();
        try {
            String reason = category == null ? "Bestseller" : "Bestseller in " + Categories.leaf(category);
            return hottest(category, limit).stream()
                    .map(s -> new Recommendation(s.workId(), titleOf(s.workId()), reason)).toList();
        } finally {
            lock.readLock().unlock();
        }
    }

    /** The decayed sales score in the current epoch's units: comparable across works, not across epochs. */
    public double heat(String workId) {
        lock.readLock().lock();
        try {
            return heat.getOrDefault(workId, 0.0);
        } finally {
            lock.readLock().unlock();
        }
    }

    /** Recounts buyers and co-buyers from the purchase histories and compares them with the kept counts. */
    public List<String> check() {
        lock.readLock().lock();
        try {
            Map<String, Integer> expectedBuyers = new HashMap<>();
            Map<String, Map<String, Integer>> expectedTogether = new HashMap<>();
            for (Set<String> works : owned.values()) {
                for (String a : works) {
                    expectedBuyers.merge(a, 1, Integer::sum);
                    for (String b : works) {
                        if (!a.equals(b)) {
                            expectedTogether.computeIfAbsent(a, k -> new HashMap<>()).merge(b, 1, Integer::sum);
                        }
                    }
                }
            }
            List<String> problems = new ArrayList<>();
            if (!expectedBuyers.equals(buyers)) {
                problems.add("Buyer counts differ from the purchase histories");
            }
            if (!expectedTogether.equals(together)) {
                problems.add("Bought-together counts differ from the purchase histories");
            }
            if (heat.values().stream().anyMatch(v -> v.isNaN() || v.isInfinite())) {
                problems.add("A bestseller score is not a finite number");
            }
            return problems;
        } finally {
            lock.readLock().unlock();
        }
    }

    /** Top works by cosine similarity to {@code workId}, using a bounded heap whose head is the worst kept. */
    private List<Scored> similar(String workId, Set<String> exclude, int limit) {
        PriorityQueue<Scored> heap = new PriorityQueue<>(BEST_FIRST.reversed());
        int mine = buyers.getOrDefault(workId, 0);
        for (Map.Entry<String, Integer> pair : together.getOrDefault(workId, Map.of()).entrySet()) {
            if (pair.getValue() < MIN_SUPPORT || exclude.contains(pair.getKey()) || !sellable(pair.getKey())) {
                continue;
            }
            double cosine = pair.getValue() / Math.sqrt((double) mine * buyers.get(pair.getKey()));
            heap.offer(new Scored(pair.getKey(), cosine, pair.getValue()));
            if (heap.size() > limit) {
                heap.poll();
            }
        }
        List<Scored> best = new ArrayList<>(heap);
        best.sort(BEST_FIRST);
        return best;
    }

    private List<Scored> hottest(String category, int limit) {
        PriorityQueue<Scored> heap = new PriorityQueue<>(BEST_FIRST.reversed());
        for (Map.Entry<String, Double> entry : heat.entrySet()) {
            Work work = catalog.work(entry.getKey());
            if ((category == null || Categories.isWithin(work.category(), category)) && sellable(work.id())) {
                heap.offer(new Scored(work.id(), entry.getValue(), 0));
                if (heap.size() > limit) {
                    heap.poll();
                }
            }
        }
        List<Scored> best = new ArrayList<>(heap);
        best.sort(BEST_FIRST);
        return best;
    }

    /** e^(lambda x (at - epoch)), moving the epoch forward first if the exponent has grown too large. */
    private double weight(Instant at) {
        double exponent = lambda * seconds(epoch, at);
        if (exponent > REBASE_AT) {
            double factor = Math.exp(-exponent);
            heat.replaceAll((work, value) -> value * factor);
            epoch = at;
            exponent = 0;
        }
        return Math.exp(exponent);
    }

    private boolean sellable(String workId) {
        return catalog.editionsOf(workId).stream().anyMatch(e -> !e.withdrawn());
    }

    private String titleOf(String workId) {
        return catalog.work(workId).title();
    }

    private static double seconds(Instant from, Instant to) {
        return Duration.between(from, to).toMillis() / 1000.0;
    }
}
