package com.lld.bookstore;

import com.lld.bookstore.catalog.Work;
import com.lld.bookstore.model.Isbn;
import com.lld.bookstore.model.Money;
import com.lld.bookstore.order.CartItem;
import com.lld.bookstore.order.Order;
import com.lld.bookstore.order.OrderLine;
import com.lld.bookstore.order.PaymentUnavailableException;
import com.lld.bookstore.rating.RatingService.ReviewOrder;
import com.lld.bookstore.rating.ReviewView;
import com.lld.bookstore.search.Facet;
import com.lld.bookstore.search.SearchQuery;
import com.lld.bookstore.support.TestStore;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;
import java.util.Random;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

import static com.lld.bookstore.support.TestStore.BREAD_HC;
import static com.lld.bookstore.support.TestStore.CAFE_EB;
import static com.lld.bookstore.support.TestStore.CAFE_PB;
import static com.lld.bookstore.support.TestStore.CLOCKS_HC;
import static com.lld.bookstore.support.TestStore.DRAGONS_EB;
import static com.lld.bookstore.support.TestStore.DRAGONS_PB;
import static com.lld.bookstore.support.TestStore.EMPIRE_HC;
import static com.lld.bookstore.support.TestStore.EMPIRE_PB;
import static com.lld.bookstore.support.TestStore.HARVEST_EB;
import static com.lld.bookstore.support.TestStore.HARVEST_HC;
import static com.lld.bookstore.support.TestStore.ORCHARD_EB;
import static com.lld.bookstore.support.TestStore.ORCHARD_HC;
import static com.lld.bookstore.support.TestStore.ORCHARD_PB;
import static com.lld.bookstore.support.TestStore.STARS_EB;
import static com.lld.bookstore.support.TestStore.STARS_PB;
import static com.lld.bookstore.support.TestStore.TIDE_AUDIO;
import static com.lld.bookstore.support.TestStore.TIDE_EB;
import static com.lld.bookstore.support.TestStore.TIDE_PB;
import static com.lld.bookstore.support.TestStore.WINTER_EB;
import static com.lld.bookstore.support.TestStore.WINTER_HC;
import static org.assertj.core.api.Assertions.assertThat;

class ConcurrencyTest {

    private static final List<Isbn> PRINTED = List.of(ORCHARD_HC, ORCHARD_PB, HARVEST_HC, WINTER_HC, TIDE_PB, STARS_PB,
            CAFE_PB, BREAD_HC, DRAGONS_PB, EMPIRE_HC, EMPIRE_PB, CLOCKS_HC);
    private static final List<Isbn> DIGITAL = List.of(ORCHARD_EB, HARVEST_EB, WINTER_EB, TIDE_EB, TIDE_AUDIO, STARS_EB,
            CAFE_EB, DRAGONS_EB);
    private static final List<String> WORDS = List.of("clockwork", "tide", "dragon", "", "glas", "history", "orchard cycle");

    @Test
    @DisplayName("Eight threads shop, cancel, restock, ship, return, download, review, reprice and search at random while release day passes and the card processor fails now and then: every scrubber stays clean and the money adds up")
    void randomShoppingKeepsTheBooksBalanced() throws Exception {
        // Given
        TestStore t = new TestStore();
        t.store.orders.receiveStock(WINTER_HC, 4);
        List<String> works = t.store.catalog.works().stream().map(Work::id).toList();
        List<Isbn> editions = new ArrayList<>(PRINTED);
        editions.addAll(DIGITAL);
        int threads = 8;
        int steps = 600;
        AtomicInteger placed = new AtomicInteger();
        AtomicInteger searches = new AtomicInteger();
        CountDownLatch start = new CountDownLatch(1);
        ExecutorService pool = Executors.newFixedThreadPool(threads);
        List<Future<Throwable>> outcomes = new ArrayList<>();

        // When
        for (int w = 0; w < threads; w++) {
            int worker = w;
            outcomes.add(pool.submit(() -> {
                Random random = new Random(worker);
                try {
                    start.await();
                    for (int step = 0; step < steps; step++) {
                        if (worker == 0 && step == steps / 2) {
                            t.reachReleaseDay();
                            t.store.orders.releaseDue();
                            continue;
                        }
                        if (worker == 1 && step == steps * 3 / 4) {
                            t.store.withdraw(CAFE_PB);
                            continue;
                        }
                        String customer = "c" + random.nextInt(12);
                        try {
                            switch (random.nextInt(12)) {
                                case 0, 1, 2 -> {
                                    List<CartItem> cart = new ArrayList<>();
                                    for (int i = 0, n = 1 + random.nextInt(3); i < n; i++) {
                                        Isbn isbn = editions.get(random.nextInt(editions.size()));
                                        cart.add(new CartItem(isbn, DIGITAL.contains(isbn) ? 1 : 1 + random.nextInt(2)));
                                    }
                                    t.store.orders.checkout(t.key(), customer, cart, random.nextBoolean());
                                    placed.incrementAndGet();
                                }
                                case 3 -> {
                                    OrderLine line = randomLine(t, customer, random);
                                    if (line != null) {
                                        t.store.orders.cancel(line.order().id(), line.isbn());
                                    }
                                }
                                case 4 -> t.store.orders.receiveStock(PRINTED.get(random.nextInt(PRINTED.size())), 1 + random.nextInt(3));
                                case 5 -> {
                                    List<Order> mine = t.store.orders.ordersOf(customer);
                                    if (!mine.isEmpty()) {
                                        Order order = mine.get(random.nextInt(mine.size()));
                                        t.store.orders.ship(order.id());
                                        if (random.nextBoolean()) {
                                            t.store.orders.deliver(order.id());
                                        }
                                    }
                                }
                                case 6 -> {
                                    OrderLine line = randomLine(t, customer, random);
                                    if (line != null && line.digital()) {
                                        t.store.orders.returnEbook(line.order().id(), line.isbn());
                                    }
                                }
                                case 7 -> {
                                    t.store.library.registerDevice(customer, customer + "-reader");
                                    Isbn isbn = DIGITAL.get(random.nextInt(DIGITAL.size()));
                                    t.store.library.redeem(t.store.library.downloadLink(customer, isbn, customer + "-reader"));
                                }
                                case 8 -> {
                                    String work = works.get(random.nextInt(works.size()));
                                    String id = t.store.ratings.submit(customer, work, 1 + random.nextInt(5),
                                            random.nextBoolean() ? null : "Thoughts at step " + step);
                                    if (random.nextBoolean()) {
                                        t.store.ratings.moderate(id, random.nextBoolean(), "Off topic");
                                    }
                                }
                                case 9 -> {
                                    List<ReviewView> reviews = t.store.ratings.reviews(works.get(random.nextInt(works.size())), ReviewOrder.NEWEST);
                                    if (!reviews.isEmpty()) {
                                        t.store.ratings.vote(customer, reviews.get(random.nextInt(reviews.size())).id(), random.nextBoolean());
                                    }
                                }
                                case 10 -> {
                                    t.store.search.refresh();
                                    SearchQuery query = SearchQuery.of(WORDS.get(random.nextInt(WORDS.size())));
                                    if (random.nextBoolean()) {
                                        query = query.filter(Facet.FORMAT, "Paperback", "E-book");
                                    }
                                    var page = t.store.search.search(query.limit(3));
                                    if (page.nextCursor() != null) {
                                        t.store.search.search(query.limit(3).after(page.nextCursor()));
                                    }
                                    t.store.search.suggest("cl", 5);
                                    searches.incrementAndGet();
                                }
                                default -> {
                                    if (random.nextInt(4) == 0) {
                                        if (random.nextBoolean()) {
                                            t.payments.failNext(1, random.nextBoolean());
                                            t.payments.setRefundsDown(random.nextBoolean());
                                            t.store.orders.retryRefunds();
                                        } else if (random.nextBoolean()) {
                                            t.payments.decline("c11", "random decline");
                                        } else {
                                            t.payments.approve("c11");
                                        }
                                    } else {
                                        Isbn isbn = editions.get(random.nextInt(editions.size()));
                                        t.store.catalog.changePrice(isbn, new Money(500 + random.nextInt(2_500)));
                                    }
                                }
                            }
                        } catch (BookstoreException | PaymentUnavailableException refused) {
                            // A refusal (out of stock, already owned, shipped, ...) is a normal answer.
                        }
                    }
                    return null;
                } catch (Throwable unexpected) {
                    return unexpected;
                }
            }));
        }
        start.countDown();
        List<Throwable> failures = new ArrayList<>();
        for (Future<Throwable> outcome : outcomes) {
            failures.add(outcome.get(60, TimeUnit.SECONDS));
        }
        pool.shutdown();
        t.payments.failNext(0, false);
        t.payments.setRefundsDown(false);
        t.store.orders.releaseDue();
        t.store.orders.retryRefunds();
        t.store.search.refresh();

        // Then
        assertThat(failures).containsOnlyNulls();
        assertThat(placed.get()).isGreaterThan(50);
        assertThat(searches.get()).isGreaterThan(20);
        assertThat(t.store.check()).isEmpty();
        assertThat(t.payments.net()).isEqualTo(t.store.orders.netTaken());
        assertThat(t.store.orders.stock(WINTER_HC).onSale()).isTrue();
    }

    private static OrderLine randomLine(TestStore t, String customer, Random random) {
        List<Order> mine = t.store.orders.ordersOf(customer);
        if (mine.isEmpty()) {
            return null;
        }
        List<OrderLine> lines = mine.get(random.nextInt(mine.size())).lines();
        return lines.get(random.nextInt(lines.size()));
    }
}
