package com.lld.bookstore;

import com.lld.bookstore.alerts.AlertService;
import com.lld.bookstore.catalog.CatalogService;
import com.lld.bookstore.catalog.Edition;
import com.lld.bookstore.digital.Library;
import com.lld.bookstore.digital.LinkSigner;
import com.lld.bookstore.model.Isbn;
import com.lld.bookstore.order.OrderService;
import com.lld.bookstore.order.PaymentGateway;
import com.lld.bookstore.order.TaxPolicy;
import com.lld.bookstore.rating.RatingService;
import com.lld.bookstore.recommend.RecommendationService;
import com.lld.bookstore.search.SearchIndex;

import java.time.Clock;
import java.time.Duration;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.List;
import java.util.random.RandomGenerator;

/**
 * Wires the services together (composition root). Listeners are registered here, after every service is built,
 * so no constructor lets {@code this} escape half-made.
 */
public final class Bookstore {

    public final CatalogService catalog;
    public final Library library;
    public final RecommendationService recommendations;
    public final OrderService orders;
    public final RatingService ratings;
    public final SearchIndex search;
    public final AlertService alerts;

    public Bookstore(Clock clock, ZoneId zone, PaymentGateway payments, Notifier notifier, RandomGenerator random) {
        Notifier messages = Notifier.neverFailing(notifier);
        catalog = new CatalogService(clock);
        library = new Library(catalog, clock, new LinkSigner(random), random);
        recommendations = new RecommendationService(catalog, Duration.ofDays(7), clock.instant());
        orders = new OrderService(catalog, library, payments, messages, TaxPolicy.standard(), clock, zone);
        ratings = new RatingService(catalog, clock, orders::hasBought, 10);
        search = new SearchIndex(catalog, ratings, 4);
        alerts = new AlertService(catalog, messages);
        orders.addPurchaseListener(recommendations);
        orders.addStockListener(alerts);
        catalog.addListener(search);
        catalog.addListener(alerts);
        ratings.addListener(search);
        search.setPopularity(recommendations::heat);
    }

    /** Stops selling an edition and cancels, with refunds, every preorder and backorder still waiting for it. */
    public Edition withdraw(Isbn isbn) {
        Edition withdrawn = catalog.withdraw(isbn);
        orders.cancelWaiting(isbn);
        return withdrawn;
    }

    /** Every scrubber at once. Run with nothing in flight, after a search refresh. */
    public List<String> check() {
        List<String> problems = new ArrayList<>();
        problems.addAll(orders.check());
        problems.addAll(ratings.check());
        problems.addAll(recommendations.check());
        problems.addAll(search.check());
        return problems;
    }
}
