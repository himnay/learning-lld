package com.lld.bookstore.search;

import com.lld.bookstore.BookstoreException;
import com.lld.bookstore.catalog.CatalogListener;
import com.lld.bookstore.catalog.CatalogService;
import com.lld.bookstore.catalog.Categories;
import com.lld.bookstore.catalog.Edition;
import com.lld.bookstore.catalog.Work;
import com.lld.bookstore.model.Format;
import com.lld.bookstore.model.Isbn;
import com.lld.bookstore.rating.RatingListener;
import com.lld.bookstore.rating.RatingService;

import java.util.ArrayList;
import java.util.BitSet;
import java.util.Collections;
import java.util.Comparator;
import java.util.EnumMap;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Iterator;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.ToDoubleFunction;
import java.util.stream.IntStream;

/**
 * Full-text search with facets over the catalog, built like a small Lucene.
 *
 * <ul>
 *   <li><b>Near real time.</b> Catalog and rating changes only mark a work dirty. {@link #refresh()} rebuilds dirty
 *       works from the source of truth into a new immutable segment, marks their old documents deleted, and
 *       publishes a new snapshot. Rebuilding from the source (not from the change event) means two quick changes can
 *       never leave the older one indexed.</li>
 *   <li><b>Lock-free readers.</b> A search reads one snapshot from a volatile field; the single writer never changes
 *       a published snapshot. Recent snapshots are kept so later pages read the same point in time.</li>
 *   <li><b>Scoring.</b> BM25 per field with boosts (title over author over description), typo tolerance by edit
 *       distance, all words required, relaxed to "most words" only when nothing has them all.</li>
 *   <li><b>Facets.</b> Counts are disjunctive: each facet is counted with every filter but its own, so ticking
 *       "Paperback" still shows how many e-books there are. Format and price are tested on one edition at a time.</li>
 * </ul>
 */
public final class SearchIndex implements CatalogListener, RatingListener {

    private static final double K1 = 1.2;
    private static final double B = 0.75;
    /** A typo-corrected match counts for less than an exact one: 0.6 for one edit, 0.3 for two. */
    private static final double FUZZY_WEIGHT = 0.6;
    /** How many recent snapshots stay readable for later pages. */
    private static final int KEPT_SNAPSHOTS = 16;
    private static final List<String> FORMAT_ORDER = java.util.Arrays.stream(Format.values()).map(Format::label).toList();
    private static final List<String> PRICE_ORDER = java.util.Arrays.stream(PriceBand.values()).map(PriceBand::label).toList();
    private static final Comparator<Ranked> ORDER = Comparator.comparingDouble(Ranked::first)
            .thenComparingDouble(Ranked::second).thenComparing(r -> r.candidate().doc().workId());

    private record Address(int segment, int ordinal) {
    }

    private record Expansion(String term, double weight, int edits) {
    }

    private record Candidate(WorkDoc doc, int matched, double score) {
    }

    /** A result with the editions that passed the filters and its sort key (ascending; descending fields negated). */
    private record Ranked(Candidate candidate, List<EditionDoc> editions, double first, double second) {
    }

    private final CatalogService catalog;
    private final RatingService ratings;
    private final int maxSegments;
    private final Set<String> dirty = ConcurrentHashMap.newKeySet();
    private final Map<Long, Snapshot> kept = new ConcurrentHashMap<>();
    /** Where each work's live document is. Only the writer touches it, under this object's lock. */
    private final Map<String, Address> addresses = new HashMap<>();
    private volatile Snapshot current;
    private volatile ToDoubleFunction<String> popularity = workId -> 0;

    /** @param maxSegments merge everything into one segment once there are more than this */
    public SearchIndex(CatalogService catalog, RatingService ratings, int maxSegments) {
        if (maxSegments < 1) {
            throw new IllegalArgumentException("Allow at least one segment");
        }
        this.catalog = catalog;
        this.ratings = ratings;
        this.maxSegments = maxSegments;
        current = new Snapshot(0, List.of(), List.of(), ratings.prior());
        kept.put(0L, current);
    }

    /** How autocomplete ranks titles; recent sales by default. */
    public void setPopularity(ToDoubleFunction<String> popularity) {
        this.popularity = popularity;
    }

    @Override
    public void workChanged(Work work) {
        dirty.add(work.id());
    }

    @Override
    public void editionChanged(Edition before, Edition now) {
        dirty.add(now.workId());
    }

    @Override
    public void ratingChanged(String workId) {
        dirty.add(workId);
    }

    /**
     * Makes every change so far searchable and returns the new snapshot's version. A change that arrives while this
     * runs either makes it in or stays dirty for the next refresh: the listener marks a work dirty after the catalog
     * has changed, and this removes the mark before reading the catalog.
     */
    public synchronized long refresh() {
        List<String> ids = new ArrayList<>();
        for (Iterator<String> it = dirty.iterator(); it.hasNext(); ) {
            ids.add(it.next());
            it.remove();
        }
        if (ids.isEmpty()) {
            return current.version();
        }
        Collections.sort(ids);
        Snapshot before = current;
        List<Segment> segments = new ArrayList<>(before.segments());
        List<BitSet> deleted = new ArrayList<>(before.deleted());
        Set<Integer> copied = new HashSet<>();
        for (String id : ids) {
            Address old = addresses.remove(id);
            if (old != null) {
                if (copied.add(old.segment())) {
                    deleted.set(old.segment(), (BitSet) deleted.get(old.segment()).clone());
                }
                deleted.get(old.segment()).set(old.ordinal());
            }
        }
        List<WorkDoc> docs = new ArrayList<>();
        for (String id : ids) {
            WorkDoc doc = document(id);
            if (doc != null) {
                docs.add(doc);
            }
        }
        if (!docs.isEmpty()) {
            segments.add(new Segment(docs));
            deleted.add(new BitSet());
            for (int i = 0; i < docs.size(); i++) {
                addresses.put(docs.get(i).workId(), new Address(segments.size() - 1, i));
            }
        }
        publish(segments, deleted);
        if (segments.size() > maxSegments) {
            merge();
        }
        return current.version();
    }

    /** Rewrites all live documents into one segment, dropping deleted ones (and their effect on BM25 statistics). */
    public synchronized void merge() {
        Snapshot before = current;
        List<WorkDoc> live = new ArrayList<>();
        for (int s = 0; s < before.segments().size(); s++) {
            List<WorkDoc> docs = before.segments().get(s).docs;
            for (int ord = 0; ord < docs.size(); ord++) {
                if (before.live(s, ord)) {
                    live.add(docs.get(ord));
                }
            }
        }
        live.sort(Comparator.comparing(WorkDoc::workId));
        addresses.clear();
        for (int i = 0; i < live.size(); i++) {
            addresses.put(live.get(i).workId(), new Address(0, i));
        }
        publish(live.isEmpty() ? List.of() : List.of(new Segment(live)),
                live.isEmpty() ? List.of() : List.of(new BitSet()));
    }

    public long version() {
        return current.version();
    }

    public int segments() {
        return current.segments().size();
    }

    public int liveDocuments() {
        return current.liveDocs();
    }

    public SearchResult search(SearchQuery query) {
        Cursor cursor = query.cursor() == null ? null : Cursor.decode(query.cursor(), query.fingerprint());
        Snapshot snapshot = cursor == null ? current : kept.getOrDefault(cursor.snapshot(), current);
        Isbn isbn = isbnIn(query.text());
        if (isbn != null) {
            return byIsbn(snapshot, isbn);
        }
        List<String> terms = Analyzer.terms(query.text()).stream().distinct().toList();
        List<List<Expansion>> expansions = terms.stream().map(term -> expand(snapshot, term)).toList();
        List<Candidate> candidates = match(snapshot, terms, expansions);
        boolean relaxed = false;
        if (terms.size() > 1) {
            if (candidates.stream().anyMatch(c -> c.matched() == terms.size())) {
                candidates.removeIf(c -> c.matched() < terms.size());
            } else {
                relaxed = !candidates.isEmpty();
            }
        }
        Map<Facet, Set<String>> filters = query.filters();
        List<Ranked> ranked = new ArrayList<>();
        for (Candidate candidate : candidates) {
            List<EditionDoc> editions = editions(candidate.doc(), filters, null);
            if (passes(candidate.doc(), filters, null) && !editions.isEmpty()) {
                double bayesian = snapshot.prior().bayesian(candidate.doc().ratingSum(), candidate.doc().ratingCount());
                ranked.add(rank(candidate, editions, query.sort(), bayesian, relaxed));
            }
        }
        ranked.sort(ORDER);
        List<Ranked> page = new ArrayList<>();
        boolean more = false;
        for (Ranked r : ranked) {
            if (cursor != null && !cursor.before(r.first(), r.second(), r.candidate().doc().workId())) {
                continue;
            }
            if (page.size() == query.pageSize()) {
                more = true;
                break;
            }
            page.add(r);
        }
        String next = null;
        if (more) {
            Ranked last = page.getLast();
            next = new Cursor(snapshot.version(), last.first(), last.second(), last.candidate().doc().workId(),
                    query.fingerprint()).encode();
        }
        return new SearchResult(page.stream().map(SearchIndex::hit).toList(), ranked.size(),
                countFacets(candidates, filters), next, relaxed, didYouMean(snapshot, terms, expansions),
                snapshot.version());
    }

    /**
     * Titles starting with what was typed, at any word ("orch" finds "The Clockwork Orchard"), or by an author whose
     * name does; most popular first. Each segment keeps its phrases in a sorted map, so a prefix is a range scan.
     */
    public List<String> suggest(String prefix, int limit) {
        String typed = String.join(" ", Analyzer.words(prefix));
        if (typed.length() < 2) {
            return List.of();
        }
        Snapshot snapshot = current;
        Map<String, WorkDoc> found = new HashMap<>();
        for (int s = 0; s < snapshot.segments().size(); s++) {
            Segment segment = snapshot.segments().get(s);
            for (List<Integer> ords : segment.phrases.subMap(typed, true, typed + Character.MAX_VALUE, false).values()) {
                for (int ord : ords) {
                    if (snapshot.live(s, ord)) {
                        found.putIfAbsent(segment.docs.get(ord).workId(), segment.docs.get(ord));
                    }
                }
            }
        }
        ToDoubleFunction<String> heat = popularity;
        return found.values().stream()
                .sorted(Comparator.comparingDouble((WorkDoc d) -> -heat.applyAsDouble(d.workId())).thenComparing(WorkDoc::title))
                .limit(limit).map(WorkDoc::title).toList();
    }

    /** Compares the index with the catalog and the ratings. Meaningful after a refresh with no writes running. */
    public List<String> check() {
        List<String> problems = new ArrayList<>();
        if (!dirty.isEmpty()) {
            problems.add(dirty.size() + " changed works are not refreshed into the index yet");
        }
        Snapshot snapshot = current;
        Map<String, WorkDoc> live = new HashMap<>();
        for (int s = 0; s < snapshot.segments().size(); s++) {
            List<WorkDoc> docs = snapshot.segments().get(s).docs;
            for (int ord = 0; ord < docs.size(); ord++) {
                if (snapshot.live(s, ord) && live.put(docs.get(ord).workId(), docs.get(ord)) != null) {
                    problems.add("Work " + docs.get(ord).workId() + " has two live documents");
                }
            }
        }
        for (Work work : catalog.works()) {
            List<Edition> sellable = catalog.editionsOf(work.id()).stream().filter(e -> !e.withdrawn()).toList();
            WorkDoc doc = live.remove(work.id());
            if (sellable.isEmpty() || doc == null) {
                if (sellable.isEmpty() != (doc == null)) {
                    problems.add("Work " + work.id() + (doc == null ? " is for sale but cannot be found"
                            : " has nothing for sale but can still be found"));
                }
                continue;
            }
            Set<EditionDoc> expected = new HashSet<>();
            sellable.forEach(e -> expected.add(new EditionDoc(e.isbn(), e.format(), e.price(), e.releaseDate())));
            if (!expected.equals(new HashSet<>(doc.editions()))) {
                problems.add("Work " + work.id() + " is indexed with stale editions or prices");
            }
            long[] totals = ratings.totals(work.id());
            if (totals[0] != doc.ratingSum() || totals[1] != doc.ratingCount()) {
                problems.add("Work " + work.id() + " is indexed with stale ratings");
            }
        }
        live.keySet().forEach(id -> problems.add("Work " + id + " can be found but is not in the catalog"));
        return problems;
    }

    private void publish(List<Segment> segments, List<BitSet> deleted) {
        Snapshot next = new Snapshot(current.version() + 1, List.copyOf(segments), List.copyOf(deleted), ratings.prior());
        kept.put(next.version(), next);
        kept.remove(next.version() - KEPT_SNAPSHOTS);
        current = next;
    }

    /** The work as it should be searchable now, or null when it has no edition for sale. */
    private WorkDoc document(String workId) {
        Work work;
        try {
            work = catalog.work(workId);
        } catch (BookstoreException unknown) {
            return null;
        }
        List<Edition> sellable = catalog.editionsOf(workId).stream().filter(e -> !e.withdrawn()).toList();
        if (sellable.isEmpty()) {
            return null;
        }
        long[] totals = ratings.totals(workId);
        return WorkDoc.of(work, sellable, totals[0], (int) totals[1]);
    }

    private static List<Candidate> match(Snapshot snapshot, List<String> terms, List<List<Expansion>> expansions) {
        List<Candidate> candidates = new ArrayList<>();
        List<Segment> segments = snapshot.segments();
        if (terms.isEmpty()) {
            for (int s = 0; s < segments.size(); s++) {
                for (int ord = 0; ord < segments.get(s).docs.size(); ord++) {
                    if (snapshot.live(s, ord)) {
                        candidates.add(new Candidate(segments.get(s).docs.get(ord), 0, 0));
                    }
                }
            }
            return candidates;
        }
        int total = snapshot.totalDocs();
        double[] average = new double[Field.COUNT];
        for (int f = 0; f < Field.COUNT; f++) {
            long sum = 0;
            for (Segment segment : segments) {
                sum += segment.lengthSums[f];
            }
            average[f] = sum == 0 ? 1 : (double) sum / total;
        }
        Map<String, Double> idf = new HashMap<>();
        for (int s = 0; s < segments.size(); s++) {
            Segment segment = segments.get(s);
            Map<Integer, double[]> scores = new TreeMap<>();
            for (int t = 0; t < terms.size(); t++) {
                for (Expansion expansion : expansions.get(t)) {
                    int[] postings = segment.postings.get(expansion.term());
                    if (postings == null) {
                        continue;
                    }
                    double weight = expansion.weight() * idf.computeIfAbsent(expansion.term(), term -> {
                        int df = documentFrequency(snapshot, term);
                        return Math.log(1 + (total - df + 0.5) / (df + 0.5));
                    });
                    for (int ord : postings) {
                        if (snapshot.live(s, ord)) {
                            double score = weight * fieldScore(segment.docs.get(ord), expansion.term(), average);
                            double[] perTerm = scores.computeIfAbsent(ord, k -> new double[terms.size()]);
                            perTerm[t] = Math.max(perTerm[t], score);
                        }
                    }
                }
            }
            for (Map.Entry<Integer, double[]> entry : scores.entrySet()) {
                int matched = 0;
                double sum = 0;
                for (double score : entry.getValue()) {
                    if (score > 0) {
                        matched++;
                        sum += score;
                    }
                }
                candidates.add(new Candidate(segment.docs.get(entry.getKey()), matched, sum));
            }
        }
        return candidates;
    }

    /** BM25 per field, summed with each field's boost. */
    private static double fieldScore(WorkDoc doc, String term, double[] average) {
        int[] counts = doc.terms().get(term);
        if (counts == null) {
            return 0;
        }
        double score = 0;
        for (Field field : Field.values()) {
            int tf = counts[field.ordinal()];
            if (tf > 0) {
                double norm = K1 * (1 - B + B * doc.lengths()[field.ordinal()] / average[field.ordinal()]);
                score += field.boost * tf * (K1 + 1) / (tf + norm);
            }
        }
        return score;
    }

    private static int documentFrequency(Snapshot snapshot, String term) {
        int df = 0;
        for (Segment segment : snapshot.segments()) {
            int[] postings = segment.postings.get(term);
            df += postings == null ? 0 : postings.length;
        }
        return df;
    }

    /** The word itself when the index has it; otherwise the indexed words within the allowed number of edits. */
    private static List<Expansion> expand(Snapshot snapshot, String term) {
        if (snapshot.segments().stream().anyMatch(s -> s.postings.containsKey(term))) {
            return List.of(new Expansion(term, 1.0, 0));
        }
        int allowed = EditDistance.allowed(term);
        if (allowed == 0) {
            return List.of();
        }
        Map<String, Integer> found = new TreeMap<>();
        for (Segment segment : snapshot.segments()) {
            for (String word : segment.postings.keySet()) {
                if (!found.containsKey(word)) {
                    int edits = EditDistance.within(term, word, allowed);
                    if (edits <= allowed) {
                        found.put(word, edits);
                    }
                }
            }
        }
        return found.entrySet().stream()
                .map(e -> new Expansion(e.getKey(), FUZZY_WEIGHT / e.getValue(), e.getValue())).toList();
    }

    private static String didYouMean(Snapshot snapshot, List<String> terms, List<List<Expansion>> expansions) {
        boolean corrected = false;
        List<String> words = new ArrayList<>();
        for (int t = 0; t < terms.size(); t++) {
            List<Expansion> options = expansions.get(t);
            if (options.isEmpty() || options.getFirst().edits() == 0) {
                words.add(terms.get(t));
                continue;
            }
            Expansion best = options.stream().min(Comparator.comparingInt(Expansion::edits)
                    .thenComparing(e -> -documentFrequency(snapshot, e.term())).thenComparing(Expansion::term)).orElseThrow();
            words.add(best.term());
            corrected = true;
        }
        return corrected ? String.join(" ", words) : null;
    }

    private static Ranked rank(Candidate c, List<EditionDoc> editions, Sort sort, double bayesian, boolean relaxed) {
        long cheapest = editions.stream().mapToLong(e -> e.price().cents()).min().orElseThrow();
        long newest = editions.stream().mapToLong(e -> e.releaseDate().toEpochDay()).max().orElseThrow();
        return switch (sort) {
            case RELEVANCE -> relaxed ? new Ranked(c, editions, -c.matched(), -c.score())
                    : new Ranked(c, editions, -c.score(), -bayesian);
            case PRICE_LOW_TO_HIGH -> new Ranked(c, editions, cheapest, -bayesian);
            case PRICE_HIGH_TO_LOW -> new Ranked(c, editions, -cheapest, -bayesian);
            case RATING -> new Ranked(c, editions, -bayesian, -c.doc().ratingCount());
            case NEWEST -> new Ranked(c, editions, -newest, -bayesian);
        };
    }

    private static Hit hit(Ranked r) {
        WorkDoc doc = r.candidate().doc();
        EditionDoc cheapest = r.editions().stream()
                .min(Comparator.comparing(EditionDoc::price).thenComparing(EditionDoc::isbn)).orElseThrow();
        List<Format> formats = r.editions().stream().map(EditionDoc::format).distinct().sorted().toList();
        return new Hit(doc.workId(), doc.title(), doc.authors(), cheapest.isbn(), cheapest.format(), cheapest.price(),
                formats, doc.stars(), doc.ratingCount(), r.candidate().score());
    }

    /** Counts each facet over the results of every filter except its own, so other choices stay visible. */
    private static Map<Facet, List<FacetCount>> countFacets(List<Candidate> candidates, Map<Facet, Set<String>> filters) {
        Map<Facet, List<FacetCount>> result = new EnumMap<>(Facet.class);
        for (Facet facet : Facet.values()) {
            Map<String, Integer> counts = new HashMap<>();
            for (Candidate candidate : candidates) {
                List<EditionDoc> editions = editions(candidate.doc(), filters, facet);
                if (passes(candidate.doc(), filters, facet) && !editions.isEmpty()) {
                    for (String value : values(candidate.doc(), facet, editions)) {
                        counts.merge(value, 1, Integer::sum);
                    }
                }
            }
            Set<String> selected = filters.getOrDefault(facet, Set.of());
            selected.forEach(value -> counts.putIfAbsent(value, 0));
            if (!counts.isEmpty()) {
                result.put(facet, counts.entrySet().stream()
                        .map(e -> new FacetCount(e.getKey(), e.getValue(), selected.contains(e.getKey())))
                        .sorted(order(facet)).toList());
            }
        }
        return result;
    }

    private static List<String> values(WorkDoc doc, Facet facet, List<EditionDoc> editions) {
        return switch (facet) {
            case CATEGORY -> Categories.withAncestors(doc.category());
            case AUTHOR -> doc.authors();
            case LANGUAGE -> List.of(doc.language());
            case FORMAT -> editions.stream().map(e -> e.format().label()).distinct().toList();
            case PRICE -> editions.stream().map(e -> PriceBand.of(e.price()).label()).distinct().toList();
            case RATING -> doc.ratingCount() == 0 ? List.of()
                    : IntStream.rangeClosed(1, 4).filter(s -> doc.stars() >= s).mapToObj(Facet::stars).toList();
        };
    }

    private static Comparator<FacetCount> order(Facet facet) {
        return switch (facet) {
            case CATEGORY -> Comparator.comparing(FacetCount::value);
            case FORMAT -> Comparator.comparingInt((FacetCount c) -> rankIn(FORMAT_ORDER, c.value())).thenComparing(FacetCount::value);
            case PRICE -> Comparator.comparingInt((FacetCount c) -> rankIn(PRICE_ORDER, c.value())).thenComparing(FacetCount::value);
            case RATING -> Comparator.comparing(FacetCount::value).reversed();
            default -> Comparator.comparingInt(FacetCount::count).reversed().thenComparing(FacetCount::value);
        };
    }

    private static int rankIn(List<String> known, String value) {
        int index = known.indexOf(value);
        return index < 0 ? Integer.MAX_VALUE : index;
    }

    /** Work-level filters, skipping {@code except} (for disjunctive counts) and the per-edition ones. */
    private static boolean passes(WorkDoc doc, Map<Facet, Set<String>> filters, Facet except) {
        for (Map.Entry<Facet, Set<String>> filter : filters.entrySet()) {
            Facet facet = filter.getKey();
            Set<String> wanted = filter.getValue();
            if (facet == except || facet.perEdition()) {
                continue;
            }
            boolean ok = switch (facet) {
                case CATEGORY -> wanted.stream().anyMatch(path -> Categories.isWithin(doc.category(), path));
                case AUTHOR -> doc.authors().stream().anyMatch(wanted::contains);
                case LANGUAGE -> wanted.contains(doc.language());
                case RATING -> doc.ratingCount() > 0
                        && doc.stars() >= wanted.stream().mapToInt(SearchIndex::starsIn).min().orElse(0);
                default -> true;
            };
            if (!ok) {
                return false;
            }
        }
        return true;
    }

    /** The editions that pass every per-edition filter except {@code except}: each must pass all of them itself. */
    private static List<EditionDoc> editions(WorkDoc doc, Map<Facet, Set<String>> filters, Facet except) {
        Set<String> formats = except == Facet.FORMAT ? null : filters.get(Facet.FORMAT);
        Set<String> prices = except == Facet.PRICE ? null : filters.get(Facet.PRICE);
        return doc.editions().stream()
                .filter(e -> formats == null || formats.contains(e.format().label()))
                .filter(e -> prices == null || prices.contains(PriceBand.of(e.price()).label()))
                .toList();
    }

    private static int starsIn(String label) {
        char first = label.isEmpty() ? '?' : label.charAt(0);
        if (first < '1' || first > '5') {
            throw new BookstoreException("There is no rating filter \"" + label + "\"");
        }
        return first - '0';
    }

    private static Isbn isbnIn(String text) {
        String compact = text.replace("-", "").replace(" ", "");
        if (!compact.matches("\\d{9}[\\dXx]|\\d{13}")) {
            return null;
        }
        try {
            return Isbn.parse(compact);
        } catch (IllegalArgumentException notAnIsbn) {
            return null;
        }
    }

    private static SearchResult byIsbn(Snapshot snapshot, Isbn isbn) {
        for (int s = snapshot.segments().size() - 1; s >= 0; s--) {
            Segment segment = snapshot.segments().get(s);
            Integer ord = segment.byIsbn.get(isbn);
            if (ord != null && snapshot.live(s, ord)) {
                WorkDoc doc = segment.docs.get(ord);
                EditionDoc edition = doc.editions().stream().filter(e -> e.isbn().equals(isbn)).findFirst().orElseThrow();
                Hit hit = new Hit(doc.workId(), doc.title(), doc.authors(), isbn, edition.format(), edition.price(),
                        List.of(edition.format()), doc.stars(), doc.ratingCount(), 0);
                return new SearchResult(List.of(hit), 1, Map.of(), null, false, null, snapshot.version());
            }
        }
        return new SearchResult(List.of(), 0, Map.of(), null, false, null, snapshot.version());
    }
}
