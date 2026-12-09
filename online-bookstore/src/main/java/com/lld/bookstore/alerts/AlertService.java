package com.lld.bookstore.alerts;

import com.lld.bookstore.BookstoreException;
import com.lld.bookstore.Notifier;
import com.lld.bookstore.catalog.CatalogListener;
import com.lld.bookstore.catalog.CatalogService;
import com.lld.bookstore.catalog.Edition;
import com.lld.bookstore.catalog.Work;
import com.lld.bookstore.model.Isbn;
import com.lld.bookstore.model.Money;
import com.lld.bookstore.order.StockListener;

import java.util.ArrayList;
import java.util.Iterator;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Price-drop and back-in-stock alerts.
 *
 * <ul>
 *   <li>A price watch fires once, when the price first drops to the target or below, and is then gone; a watch set
 *       when the price is already low enough fires at once. The price is read under the same lock the drop handler
 *       uses, so a drop cannot slip between reading the price and adding the watch.</li>
 *   <li>A back-in-stock alert goes to as many waiting customers as there are copies, in the order they asked, not to
 *       everyone at once: telling ten thousand people about three copies is a thundering herd that ends in 9,997
 *       disappointments. The rest stay on the list for the next delivery.</li>
 * </ul>
 */
public final class AlertService implements CatalogListener, StockListener {

    private record Watch(String customerId, Money target) {
    }

    private final CatalogService catalog;
    private final Notifier notifier;
    /** Each list is guarded by itself. */
    private final Map<Isbn, List<Watch>> priceWatches = new ConcurrentHashMap<>();
    /** Each set is guarded by itself; insertion order is the order customers asked. */
    private final Map<Isbn, LinkedHashSet<String>> stockWatchers = new ConcurrentHashMap<>();

    public AlertService(CatalogService catalog, Notifier notifier) {
        this.catalog = catalog;
        this.notifier = notifier;
    }

    /** Tells the customer once the edition costs {@code target} or less. Setting a new target replaces the old one. */
    public void watchPrice(String customerId, Isbn isbn, Money target) {
        if (catalog.edition(isbn).withdrawn()) {
            throw new BookstoreException(catalog.describe(isbn) + " is no longer sold");
        }
        List<Watch> watches = priceWatches.computeIfAbsent(isbn, i -> new ArrayList<>());
        Money price;
        synchronized (watches) {
            price = catalog.edition(isbn).price();
            watches.removeIf(w -> w.customerId().equals(customerId));
            if (price.compareTo(target) > 0) {
                watches.add(new Watch(customerId, target));
                return;
            }
        }
        notifier.notify(customerId, catalog.describe(isbn) + " is already " + price + ", at or below your target of " + target);
    }

    /** Tells the customer when a sold-out printed edition has copies again. */
    public void watchStock(String customerId, Isbn isbn) {
        if (catalog.edition(isbn).withdrawn()) {
            throw new BookstoreException(catalog.describe(isbn) + " is no longer sold");
        }
        if (catalog.edition(isbn).format().digital()) {
            throw new BookstoreException(catalog.describe(isbn) + " is digital: it never runs out");
        }
        LinkedHashSet<String> watchers = stockWatchers.computeIfAbsent(isbn, i -> new LinkedHashSet<>());
        synchronized (watchers) {
            watchers.add(customerId);
        }
    }

    public int priceWatches(Isbn isbn) {
        List<Watch> watches = priceWatches.getOrDefault(isbn, List.of());
        synchronized (watches) {
            return watches.size();
        }
    }

    public int stockWatchers(Isbn isbn) {
        LinkedHashSet<String> watchers = stockWatchers.get(isbn);
        if (watchers == null) {
            return 0;
        }
        synchronized (watchers) {
            return watchers.size();
        }
    }

    @Override
    public void workChanged(Work work) {
    }

    @Override
    public void editionChanged(Edition before, Edition now) {
        if (now.withdrawn()) {
            priceWatches.remove(now.isbn());
            stockWatchers.remove(now.isbn());
            return;
        }
        if (before == null || now.price().compareTo(before.price()) >= 0) {
            return;
        }
        List<Watch> watches = priceWatches.get(now.isbn());
        if (watches == null) {
            return;
        }
        List<Watch> fired = new ArrayList<>();
        synchronized (watches) {
            watches.removeIf(w -> w.target().compareTo(now.price()) >= 0 && fired.add(w));
        }
        String name = catalog.describe(now.isbn());
        fired.forEach(w -> notifier.notify(w.customerId(), "Price drop: " + name + " is now " + now.price()
                + " (was " + before.price() + "), at or below your target of " + w.target()));
    }

    @Override
    public void backInStock(Isbn isbn, int available) {
        LinkedHashSet<String> watchers = stockWatchers.get(isbn);
        if (watchers == null) {
            return;
        }
        List<String> told = new ArrayList<>();
        synchronized (watchers) {
            Iterator<String> it = watchers.iterator();
            while (it.hasNext() && told.size() < available) {
                told.add(it.next());
                it.remove();
            }
        }
        String name = catalog.describe(isbn);
        told.forEach(customer -> notifier.notify(customer, "Back in stock: " + name + ". "
                + available + (available == 1 ? " copy" : " copies") + ", first come first served"));
    }
}
