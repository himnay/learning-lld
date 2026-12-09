package com.lld.bookstore.catalog;

import com.lld.bookstore.BookstoreException;
import com.lld.bookstore.model.Isbn;
import com.lld.bookstore.model.Money;

import java.time.Clock;
import java.time.Instant;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;

/**
 * The source of truth for works and editions. Reads are lock-free; each edition changes under its own lock, and its
 * listeners (the search index, price alerts) hear about the change before the lock is released, so they see one
 * edition's changes in the order they happened. Every price an edition ever had is kept, for preorder price
 * guarantees and for audits.
 */
public final class CatalogService {

    private record PricePoint(Instant at, Money price) {
    }

    private final Clock clock;
    private final Map<String, Work> works = new ConcurrentHashMap<>();
    private final Map<Isbn, Edition> editions = new ConcurrentHashMap<>();
    private final Map<String, Set<Isbn>> editionsByWork = new ConcurrentHashMap<>();
    private final Map<Isbn, List<PricePoint>> prices = new ConcurrentHashMap<>();
    private final Map<Object, Object> locks = new ConcurrentHashMap<>();
    private final List<CatalogListener> listeners = new CopyOnWriteArrayList<>();

    public CatalogService(Clock clock) {
        this.clock = clock;
    }

    public void addListener(CatalogListener listener) {
        listeners.add(listener);
    }

    public Work addWork(Work work) {
        synchronized (lockOf("work:" + work.id())) {
            works.put(work.id(), work);
            listeners.forEach(listener -> listener.workChanged(work));
        }
        return work;
    }

    public Edition addEdition(Edition edition) {
        work(edition.workId());
        synchronized (lockOf(edition.isbn())) {
            if (editions.putIfAbsent(edition.isbn(), edition) != null) {
                throw new IllegalArgumentException("ISBN " + edition.isbn() + " is already in the catalog");
            }
            prices.put(edition.isbn(), new CopyOnWriteArrayList<>(List.of(new PricePoint(clock.instant(), edition.price()))));
            editionsByWork.computeIfAbsent(edition.workId(), k -> ConcurrentHashMap.newKeySet()).add(edition.isbn());
            listeners.forEach(listener -> listener.editionChanged(null, edition));
        }
        return edition;
    }

    /** Changes the price and records it in the history, under the edition's lock so history and listeners see one order. */
    public Edition changePrice(Isbn isbn, Money price) {
        synchronized (lockOf(isbn)) {
            Edition before = edition(isbn);
            if (before.price().equals(price)) {
                return before;
            }
            Edition now = before.withPrice(price);
            editions.put(isbn, now);
            prices.get(isbn).add(new PricePoint(clock.instant(), price));
            listeners.forEach(listener -> listener.editionChanged(before, now));
            return now;
        }
    }

    /** Stops selling an edition. Search no longer shows it and orders refuse it; e-books already bought stay readable. */
    public Edition withdraw(Isbn isbn) {
        synchronized (lockOf(isbn)) {
            Edition before = edition(isbn);
            if (before.withdrawn()) {
                return before;
            }
            Edition now = before.withdraw();
            editions.put(isbn, now);
            listeners.forEach(listener -> listener.editionChanged(before, now));
            return now;
        }
    }

    public Work work(String workId) {
        Work work = works.get(workId);
        if (work == null) {
            throw new BookstoreException("There is no book " + workId);
        }
        return work;
    }

    public Edition edition(Isbn isbn) {
        Edition edition = editions.get(isbn);
        if (edition == null) {
            throw new BookstoreException("There is no edition with ISBN " + isbn);
        }
        return edition;
    }

    public List<Edition> editionsOf(String workId) {
        return editionsByWork.getOrDefault(workId, Set.of()).stream().map(editions::get)
                .sorted(Comparator.comparing(Edition::format).thenComparing(Edition::isbn)).toList();
    }

    public List<Work> works() {
        return works.values().stream().sorted(Comparator.comparing(Work::id)).toList();
    }

    public List<Edition> editions() {
        return editions.values().stream().sorted(Comparator.comparing(Edition::isbn)).toList();
    }

    /** The works of a series, in series order. */
    public List<Work> series(String name) {
        return works.values().stream().filter(w -> w.series() != null && w.series().name().equals(name))
                .sorted(Comparator.comparingInt(w -> w.series().number())).toList();
    }

    /** The lowest price the edition has had from {@code since} until now: what a preorder placed then is charged. */
    public Money lowestPriceSince(Isbn isbn, Instant since) {
        List<PricePoint> history = List.copyOf(prices.get(isbn));
        Money lowest = null;
        for (int i = 0; i < history.size(); i++) {
            boolean stillCurrentAt = i + 1 == history.size() || history.get(i + 1).at().isAfter(since);
            if (stillCurrentAt) {
                lowest = lowest == null ? history.get(i).price() : Money.min(lowest, history.get(i).price());
            }
        }
        return lowest;
    }

    /** A display name for an edition: "The Clockwork Orchard (paperback)". */
    public String describe(Isbn isbn) {
        Edition edition = edition(isbn);
        return work(edition.workId()).title() + " (" + edition.format().label().toLowerCase() + ")";
    }

    private Object lockOf(Object key) {
        return locks.computeIfAbsent(key, k -> new Object());
    }
}
