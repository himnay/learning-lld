package com.lld.bookstore;

import com.lld.bookstore.catalog.Edition;
import com.lld.bookstore.catalog.Series;
import com.lld.bookstore.catalog.Work;
import com.lld.bookstore.digital.Library;
import com.lld.bookstore.model.Format;
import com.lld.bookstore.model.Isbn;
import com.lld.bookstore.model.Money;
import com.lld.bookstore.order.CartItem;
import com.lld.bookstore.order.Charge;
import com.lld.bookstore.order.Order;
import com.lld.bookstore.order.OrderLine;
import com.lld.bookstore.order.PaymentGateway;
import com.lld.bookstore.order.StockLevel;
import com.lld.bookstore.rating.RatingService;
import com.lld.bookstore.rating.RatingService.ReviewOrder;
import com.lld.bookstore.rating.RatingSummary;
import com.lld.bookstore.rating.ReviewView;
import com.lld.bookstore.recommend.Recommendation;
import com.lld.bookstore.search.Facet;
import com.lld.bookstore.search.Hit;
import com.lld.bookstore.search.SearchQuery;
import com.lld.bookstore.search.SearchResult;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Random;
import java.util.concurrent.Callable;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.stream.Collectors;
import java.util.stream.IntStream;

/** A guided tour of the bookstore: search, ratings, recommendations, orders, preorders, e-books and alerts. */
public final class OnlineBookstoreDemo {

    private static final LocalDate RELEASED = LocalDate.parse("2025-03-02");
    private static final LocalDate RELEASE_DAY = LocalDate.parse("2026-03-12");
    private static final Isbn ORCHARD_HC = isbn(1);
    private static final Isbn ORCHARD_PB = isbn(2);
    private static final Isbn ORCHARD_EB = isbn(3);
    private static final Isbn HARVEST_HC = isbn(4);
    private static final Isbn HARVEST_EB = isbn(5);
    private static final Isbn WINTER_HC = isbn(6);
    private static final Isbn WINTER_EB = isbn(7);
    private static final Isbn TIDE_PB = isbn(8);
    private static final Isbn TIDE_EB = isbn(9);
    private static final Isbn STARS_PB = isbn(11);
    private static final Isbn CAFE_PB = isbn(13);
    private static final Isbn BREAD_HC = isbn(15);
    private static final Isbn DRAGONS_PB = isbn(16);
    private static final Isbn DRAGONS_EB = isbn(17);

    private final DemoClock clock = new DemoClock(Instant.parse("2026-03-02T10:00:00Z"));
    private final DemoPayments payments = new DemoPayments();
    private final DemoNotifier notifier = new DemoNotifier();
    private final Bookstore store = new Bookstore(clock, ZoneOffset.UTC, payments, notifier, new Random(7));
    private final AtomicInteger keys = new AtomicInteger();

    public static void main(String[] args) throws Exception {
        new OnlineBookstoreDemo().run();
    }

    private void run() throws Exception {
        seed();
        isbns();
        search();
        ratings();
        recommendations();
        checkout();
        backorders();
        preorders();
        ebooks();
        alerts();
        randomLoad();
    }

    private void isbns() {
        section("1. ISBNs");
        Isbn ten = Isbn.parse("0-306-40615-2");
        System.out.println("ISBN-10 0-306-40615-2 is stored as " + ten + " and converts back to " + ten.toIsbn10());
        System.out.println("ISBN-10 080442957X (check digit X = 10) is " + Isbn.parse("080442957X"));
        refused("A mistyped digit", () -> Isbn.parse("978-0-306-40615-8"));
    }

    private void search() {
        section("2. Search");
        show("\"clockwork\" (title beats description)", find(SearchQuery.of("clockwork")));
        SearchResult typo = find(SearchQuery.of("clokwork orchrd"));
        show("\"clokwork orchrd\" (did you mean: " + typo.didYouMean() + ")", typo);
        SearchResult relaxed = find(SearchQuery.of("glass trees"));
        show("\"glass trees\" (no book has both words, relaxed=" + relaxed.relaxed() + ")", relaxed);
        show("\"orchard\" (the series name finds the whole series)", find(SearchQuery.of("orchard")));
        String ten = ORCHARD_PB.toIsbn10();
        Hit byIsbn = find(SearchQuery.of(ten)).hits().getFirst();
        System.out.println("ISBN-10 " + ten + " -> " + byIsbn.title() + ", " + byIsbn.format().label() + ", " + byIsbn.price());
        SearchResult paperbacks = find(SearchQuery.of("").filter(Facet.FORMAT, "Paperback").limit(20));
        System.out.println("Ticked Paperback: " + paperbacks.total() + " books; format counts still show the others: "
                + counts(paperbacks, Facet.FORMAT));
        System.out.println("  categories within paperbacks: " + counts(paperbacks, Facet.CATEGORY));
        SearchQuery hardcover = SearchQuery.of("clockwork orchard").filter(Facet.FORMAT, "Hardcover");
        System.out.println("Hardcover + Under 10 for The Clockwork Orchard (24.99 hardcover, 9.99 e-book): "
                + find(hardcover.filter(Facet.PRICE, "Under 10")).total() + " results; Hardcover + 20 to 50: "
                + find(hardcover.filter(Facet.PRICE, "20 to 50")).titles());
        System.out.println("Autocomplete \"quill\": " + store.search.suggest("quill", 5) + ", \"orch\": " + store.search.suggest("orch", 5));
        SearchQuery browse = SearchQuery.of("").limit(4);
        SearchResult first = find(browse);
        addWork("W-AAA", "Aardvark Almanac", "Owen Brask", null, "Nonfiction/History", "Everything about aardvarks.");
        addEdition(isbn(60), "W-AAA", Format.PAPERBACK, "10.00", RELEASED);
        store.search.refresh();
        List<String> seen = new ArrayList<>(first.titles());
        SearchResult page = first;
        while (page.nextCursor() != null) {
            page = store.search.search(browse.after(page.nextCursor()));
            seen.addAll(page.titles());
        }
        System.out.println("Paged 4 at a time while a new book was indexed: " + seen.size() + " books, "
                + seen.stream().distinct().count() + " distinct, new book seen: " + seen.contains("Aardvark Almanac")
                + " (all pages read snapshot " + first.snapshot() + "); a new search finds " + find(browse).total());
        store.catalog.changePrice(TIDE_PB, money("5.99"));
        SearchQuery glassPaperback = SearchQuery.of("glass").filter(Facet.FORMAT, "Paperback");
        System.out.println("The Glass Tide paperback goes from 8.99 to 5.99: search shows "
                + store.search.search(glassPaperback).hits().getFirst().price() + " until the next refresh, then "
                + find(glassPaperback).hits().getFirst().price() + " (near real time)");
        store.catalog.changePrice(TIDE_PB, money("8.99"));
        store.search.refresh();
    }

    private void ratings() {
        section("3. Ratings and reviews");
        RatingService ratings = store.ratings;
        ratings.submit("r0", "W-CAFE", 5, null);
        for (int i = 1; i <= 20; i++) {
            ratings.submit("r" + i, "W-TIDE", i <= 16 ? 5 : 4, null);
        }
        for (int i = 21; i <= 30; i++) {
            ratings.submit("r" + i, "W-BREAD", 2, null);
        }
        RatingSummary cafe = ratings.summary("W-CAFE");
        RatingSummary tide = ratings.summary("W-TIDE");
        System.out.printf("Store mean %.2f, prior weight %d%n", ratings.prior().mean(), ratings.prior().weight());
        System.out.printf("Café Stories: %.1f stars from %d rating -> Bayesian %.2f%n", cafe.stars(), cafe.count(), cafe.bayesian());
        System.out.printf("The Glass Tide: %.1f stars from %d ratings -> Bayesian %.2f%n", tide.stars(), tide.count(), tide.bayesian());
        System.out.println("Sorted by rating: " + find(SearchQuery.of("").sortedBy(com.lld.bookstore.search.Sort.RATING).limit(3)).titles()
                + " (an unrated book sits at the store mean, above Slow Bread's 2.0 from 10 ratings)");
        String lucky = ratings.submit("a", "W-STARS", 5, null);
        String proven = ratings.submit("b", "W-STARS", 4, null);
        ratings.vote("v0", lucky, true);
        for (int i = 1; i <= 10; i++) {
            ratings.vote("v" + i, proven, i <= 9);
        }
        System.out.printf("Review with 1/1 helpful: Wilson %.2f; with 9/10: Wilson %.2f; most helpful first: %s%n",
                RatingService.wilsonLowerBound(1, 1), RatingService.wilsonLowerBound(9, 10),
                ratings.reviews("W-STARS", ReviewOrder.MOST_HELPFUL).stream().map(r -> r.helpful() + "/" + (r.helpful() + r.unhelpful())).toList());
        ratings.submit("p", "W-CLOCKS", 3, null);
        ratings.submit("q", "W-CLOCKS", 4, null);
        ratings.submit("s", "W-CLOCKS", 5, null);
        RatingSummary clocks = ratings.summary("W-CLOCKS");
        System.out.println("Three ratings of 3, 4 and 5 stars show as " + IntStream.rangeClosed(1, 5).mapToObj(s -> s + "*:" + clocks.percent(s) + "%")
                .collect(Collectors.joining(" ")) + " (adds up to 100)");
        String review = ratings.submit("ann", "W-TIDE", 5, "Clever and quick.");
        ratings.moderate(review, true, null);
        ratings.submit("ann", "W-TIDE", 1, "Actually the ending spoils it: the detective is ...");
        ReviewView waiting = ratings.view(review);
        System.out.println("Ann edits the review: it still shows " + waiting.stars() + " stars (\"" + waiting.text() + "\"), edit pending: " + waiting.editPending());
        ratings.moderate(review, false, "Contains a spoiler");
        System.out.println("Edit rejected (" + ratings.view(review).rejection() + "): the 5-star version stays live");
        store.search.refresh();
    }

    private void recommendations() {
        section("4. Recommendations");
        for (int i = 0; i < 10; i++) {
            store.recommendations.purchased("fan" + i, List.of("W-TIDE"), clock.instant());
        }
        store.recommendations.purchased("fan0", List.of("W-ORCHARD", "W-HARVEST"), clock.instant());
        store.recommendations.purchased("fan1", List.of("W-ORCHARD", "W-HARVEST"), clock.instant());
        store.recommendations.purchased("fan2", List.of("W-ORCHARD"), clock.instant());
        System.out.println("Customers who bought The Clockwork Orchard also bought: " + titles(store.recommendations.alsoBought("W-ORCHARD", 3))
                + " (Harvest: 2 co-buyers of 2; Tide: 3 co-buyers, but everyone buys it)");
        System.out.println("For fan2: " + store.recommendations.forCustomer("fan2", 3).stream().map(r -> r.title() + " [" + r.reason() + "]").toList());
        Instant monthAgo = clock.instant().minus(Duration.ofDays(30));
        for (int i = 0; i < 10; i++) {
            store.recommendations.purchased("old" + i, List.of("W-BREAD"), monthAgo);
        }
        for (int i = 0; i < 6; i++) {
            store.recommendations.purchased("new" + i, List.of("W-CLOCKS"), clock.instant());
        }
        System.out.println("Nonfiction bestsellers (7-day half-life; 10 sales a month ago vs 6 today): "
                + titles(store.recommendations.bestsellers("Nonfiction", 3)));
        System.out.println("For a brand-new customer: " + store.recommendations.forCustomer("zed", 2).stream().map(r -> r.title() + " [" + r.reason() + "]").toList());
    }

    private void checkout() throws Exception {
        section("5. Checkout: printed books and e-books");
        Order ann = buy("ann", false, CartItem.of(TIDE_PB), CartItem.of(ORCHARD_EB));
        describe(ann);
        System.out.println("  " + notifier.last("ann"));
        refused("Ann buys the e-book again", () -> buy("ann", false, CartItem.of(ORCHARD_EB)));
        Order bob = buy("bob", false, CartItem.of(BREAD_HC), CartItem.of(DRAGONS_EB));
        System.out.println("Bob: 32.00 hardcover + 4.99 e-book -> shipping " + bob.shipping() + " (e-books do not count toward free shipping), charged " + bob.checkoutCharged());
        List<Object> tabs = race(() -> tryBuy("cy", CartItem.of(HARVEST_EB)), () -> tryBuy("cy", CartItem.of(HARVEST_EB)));
        System.out.println("Cy buys the same e-book in two tabs at once: " + tabs.stream().filter(Order.class::isInstance).count()
                + " order and " + tabs.stream().filter(String.class::isInstance).count() + " refusal (the licence claim), charged " + payments.charged("cy"));
        buy("dee", false, new CartItem(TIDE_PB, 1));
        List<Callable<Object>> shoppers = new ArrayList<>();
        for (int i = 0; i < 8; i++) {
            String customer = "s" + i;
            shoppers.add(() -> tryBuy(customer, CartItem.of(TIDE_PB)));
        }
        List<Object> lastCopy = race(shoppers.toArray(Callable[]::new));
        StockLevel tide = store.orders.stock(TIDE_PB);
        System.out.println("Eight shoppers race for the last Glass Tide paperback: " + lastCopy.stream().filter(Order.class::isInstance).count()
                + " gets it; now " + tide.onHand() + " on hand, " + tide.reserved() + " promised, " + tide.available() + " available");
        refused("Eve's cart (1 Orchard paperback, 5 Glass Tide paperbacks, 1 e-book)",
                () -> buy("eve", false, CartItem.of(ORCHARD_PB), new CartItem(TIDE_PB, 5), CartItem.of(DRAGONS_EB)));
        System.out.println("  after the failure: Orchard paperback reserved " + store.orders.stock(ORCHARD_PB).reserved()
                + ", e-book claim kept: " + store.library.license("eve", DRAGONS_EB).isPresent());
        payments.decline("fay", "insufficient funds");
        refused("Fay's card", () -> buy("fay", false, CartItem.of(STARS_PB)));
        payments.approve("fay");
        List<CartItem> cart = List.of(CartItem.of(STARS_PB));
        Order first = store.orders.checkout("fay-key-1", "fay", cart, false);
        Order retry = store.orders.checkout("fay-key-1", "fay", cart, false);
        System.out.println("Fay retries with the same key: same order " + (first == retry) + " (" + first.id() + "), charged once: " + payments.charged("fay"));
    }

    private void backorders() {
        section("6. Backorders: a strict queue");
        Order ann = buy("gil", true, new CartItem(TIDE_PB, 2));
        Order bob = buy("hal", true, CartItem.of(TIDE_PB));
        System.out.println("Glass Tide paperback is sold out. Gil backorders 2 (" + ann.line(TIDE_PB).status() + ", #"
                + store.orders.queuePosition(ann.id(), TIDE_PB) + "), Hal backorders 1 (#" + store.orders.queuePosition(bob.id(), TIDE_PB) + ")");
        store.orders.receiveStock(TIDE_PB, 1);
        System.out.println("1 copy arrives: Gil needs 2 and Hal may not jump ahead, so the copy is held: Gil " + ann.line(TIDE_PB).status() + ", Hal " + bob.line(TIDE_PB).status());
        refused("Ivy, who did not accept a backorder", () -> buy("ivy", false, CartItem.of(TIDE_PB)));
        store.orders.receiveStock(TIDE_PB, 1);
        System.out.println("A 2nd copy: Gil " + ann.line(TIDE_PB).status() + ", Hal #" + store.orders.queuePosition(bob.id(), TIDE_PB));
        System.out.println("  " + notifier.last("gil"));
        Order dee = store.orders.ordersOf("dee").getFirst();
        Money refund = store.orders.cancel(dee.id(), TIDE_PB);
        System.out.println("Dee cancels: refunded " + refund + " (book + shipping, as it was the only printed line); Hal " + bob.line(TIDE_PB).status());
    }

    private void preorders() {
        section("7. Preorders");
        store.orders.receiveStock(WINTER_HC, 2);
        Order jo = buy("jo", false, CartItem.of(WINTER_HC), CartItem.of(WINTER_EB));
        System.out.println("Winter of Gears is out on " + RELEASE_DAY + ". " + notifier.last("jo"));
        clock.advance(Duration.ofDays(1));
        store.catalog.changePrice(WINTER_EB, money("9.99"));
        clock.advance(Duration.ofDays(1));
        store.catalog.changePrice(WINTER_EB, money("14.99"));
        System.out.println("The e-book drops to 9.99, then rises to 14.99");
        Order kit = buy("kit", false, CartItem.of(WINTER_HC));
        Order lou = buy("lou", false, CartItem.of(WINTER_HC));
        payments.decline("kit", "card expired");
        clock.advance(Duration.between(clock.instant(), RELEASE_DAY.atStartOfDay(ZoneOffset.UTC).toInstant().plusSeconds(120)));
        Order max = buy("max", false, CartItem.of(WINTER_HC));
        System.out.println("00:02 on release day, before the release job: Max's order is " + max.line(WINTER_HC).status());
        int processed = store.orders.releaseDue();
        System.out.println("Release job: " + processed + " preorder lines processed in the order placed (2 hardcovers in stock; Kit's card is declined)");
        for (Order order : List.of(jo, kit, lou, max)) {
            for (OrderLine line : order.lines()) {
                System.out.println("  " + order.customerId() + ": " + line.describe() + " -> " + line.status()
                        + (line.unitPrice() == null || line.status() == com.lld.bookstore.order.LineStatus.CANCELLED ? "" : " at " + line.unitPrice()));
            }
        }
        System.out.println("  " + notifier.messages("jo").stream().filter(m -> m.contains("e-book) is out")).findFirst().orElseThrow());
        System.out.println("  " + notifier.last("kit"));
        payments.approve("kit");
    }

    private void ebooks() throws Exception {
        section("8. E-books: devices, signed links, returns");
        Library library = store.library;
        for (int i = 1; i <= 5; i++) {
            library.registerDevice("ann", "ann-device-" + i);
        }
        refused("A sixth device", () -> library.registerDevice("ann", "ann-device-6"));
        library.removeDevice("ann", "ann-device-4");
        library.removeDevice("ann", "ann-device-5");
        refused("A third removal within 30 days", () -> library.removeDevice("ann", "ann-device-3"));
        String link = library.downloadLink("ann", ORCHARD_EB, "ann-device-1");
        System.out.println("Signed link: " + link.substring(0, 40) + "... (key id, claims, HMAC-SHA256)");
        System.out.println("Downloaded: " + library.redeem(link).watermark());
        refused("The same link again", () -> library.redeem(link));
        String[] parts = library.downloadLink("ann", ORCHARD_EB, "ann-device-1").split("\\.");
        refused("A link with an altered signature", () -> library.redeem(parts[0] + "." + parts[1] + "." + (parts[2].charAt(0) == 'A' ? 'B' : 'A') + parts[2].substring(1)));
        String old = library.downloadLink("ann", ORCHARD_EB, "ann-device-1");
        library.signer().rotate();
        System.out.println("After a key rotation a link signed just before still works: " + library.redeem(old).isbn());
        String stale = library.downloadLink("ann", ORCHARD_EB, "ann-device-1");
        clock.advance(Duration.ofMinutes(6));
        refused("A link six minutes old", () -> library.redeem(stale));
        Order nia = buy("nia", false, CartItem.of(DRAGONS_EB));
        System.out.println("Nia returns an e-book never downloaded: refunded " + store.orders.returnEbook(nia.id(), DRAGONS_EB));
        int exactlyOne = 0;
        for (int i = 0; i < 10; i++) {
            String customer = "racer" + i;
            Order order = buy(customer, false, CartItem.of(DRAGONS_EB));
            library.registerDevice(customer, customer + "-reader");
            String racing = library.downloadLink(customer, DRAGONS_EB, customer + "-reader");
            List<Object> outcome = race(() -> attempt(() -> store.orders.returnEbook(order.id(), DRAGONS_EB)), () -> attempt(() -> library.redeem(racing)));
            boolean returnedIt = outcome.get(0).equals("ok");
            boolean downloadedIt = outcome.get(1).equals("ok");
            exactlyOne += returnedIt != downloadedIt ? 1 : 0;
        }
        System.out.println("10 races between a return and a download of the same e-book: exactly one side won in " + exactlyOne + " of 10");
        store.withdraw(ORCHARD_EB);
        System.out.println("The Orchard e-book is withdrawn: Ann still owns it (" + library.owns("ann", ORCHARD_EB) + ") and can download it: "
                + library.redeem(library.downloadLink("ann", ORCHARD_EB, "ann-device-1")).isbn());
        refused("A new buyer", () -> buy("oz", false, CartItem.of(ORCHARD_EB)));
    }

    private void alerts() {
        section("9. Alerts");
        store.alerts.watchPrice("pam", ORCHARD_HC, money("20.00"));
        store.catalog.changePrice(ORCHARD_HC, money("22.00"));
        store.catalog.changePrice(ORCHARD_HC, money("19.50"));
        store.catalog.changePrice(ORCHARD_HC, money("18.00"));
        System.out.println("Pam watches the Orchard hardcover for 20.00; prices 22.00, 19.50, 18.00 -> " + notifier.messages("pam"));
        buy("ray", false, new CartItem(CAFE_PB, 10));
        for (int i = 1; i <= 5; i++) {
            store.alerts.watchStock("w" + i, CAFE_PB);
        }
        store.orders.receiveStock(CAFE_PB, 2);
        System.out.println("Café Stories is sold out and 5 people wait; 2 copies arrive -> told: "
                + IntStream.rangeClosed(1, 5).mapToObj(i -> "w" + i).filter(c -> !notifier.messages(c).isEmpty()).toList()
                + "; still waiting: " + store.alerts.stockWatchers(CAFE_PB));
        System.out.println("  " + notifier.last("w1"));
    }

    private void randomLoad() throws Exception {
        section("10. Random load, then every scrubber");
        List<Isbn> editions = List.of(ORCHARD_HC, ORCHARD_PB, HARVEST_HC, HARVEST_EB, WINTER_HC, WINTER_EB, TIDE_PB, TIDE_EB,
                STARS_PB, CAFE_PB, BREAD_HC, DRAGONS_PB, DRAGONS_EB);
        List<Isbn> printed = List.of(ORCHARD_HC, ORCHARD_PB, HARVEST_HC, WINTER_HC, TIDE_PB, STARS_PB, CAFE_PB, BREAD_HC, DRAGONS_PB);
        ExecutorService pool = Executors.newFixedThreadPool(8);
        CountDownLatch start = new CountDownLatch(1);
        List<Future<Throwable>> outcomes = new ArrayList<>();
        for (int w = 0; w < 8; w++) {
            int worker = w;
            outcomes.add(pool.submit(() -> {
                Random random = new Random(worker);
                try {
                    start.await();
                    for (int step = 0; step < 400; step++) {
                        String customer = "load" + random.nextInt(10);
                        try {
                            switch (random.nextInt(6)) {
                                case 0, 1 -> buy(customer, random.nextBoolean(), new CartItem(editions.get(random.nextInt(editions.size())), 1));
                                case 2 -> store.orders.receiveStock(printed.get(random.nextInt(printed.size())), 1 + random.nextInt(2));
                                case 3 -> {
                                    List<Order> mine = store.orders.ordersOf(customer);
                                    if (!mine.isEmpty()) {
                                        Order order = mine.get(random.nextInt(mine.size()));
                                        store.orders.cancel(order.id(), order.lines().getFirst().isbn());
                                    }
                                }
                                case 4 -> {
                                    List<Order> mine = store.orders.ordersOf(customer);
                                    if (!mine.isEmpty()) {
                                        store.orders.ship(mine.get(random.nextInt(mine.size())).id());
                                    }
                                }
                                default -> {
                                    store.ratings.submit(customer, "W-TIDE", 1 + random.nextInt(5), null);
                                    store.search.refresh();
                                    store.search.search(SearchQuery.of("tide").filter(Facet.FORMAT, "Paperback"));
                                }
                            }
                        } catch (BookstoreException refused) {
                            // a refusal is a normal answer
                        }
                    }
                    return null;
                } catch (Throwable unexpected) {
                    return unexpected;
                }
            }));
        }
        start.countDown();
        boolean clean = true;
        for (Future<Throwable> outcome : outcomes) {
            clean &= outcome.get() == null;
        }
        pool.shutdown();
        store.search.refresh();
        System.out.println("8 threads x 400 random steps finished without an unexpected error: " + clean);
        System.out.println("Money taken equals the processor's books: " + payments.net().equals(store.orders.netTaken()));
        List<String> problems = store.check();
        System.out.println("Scrubbers (stock, queues, licences, payments, ratings, co-purchases, search index): "
                + (problems.isEmpty() ? "no problems" : problems));
    }

    // ---- helpers ----

    private void seed() {
        addWork("W-ORCHARD", "The Clockwork Orchard", "Ada Quill", new Series("Orchard Cycle", 1), "Fiction/Fantasy/Epic Fantasy",
                "An orphan inherits an orchard of clockwork trees that bear brass fruit.");
        addEdition(ORCHARD_HC, "W-ORCHARD", Format.HARDCOVER, "24.99", RELEASED);
        addEdition(ORCHARD_PB, "W-ORCHARD", Format.PAPERBACK, "12.99", RELEASED);
        addEdition(ORCHARD_EB, "W-ORCHARD", Format.EBOOK, "9.99", RELEASED);
        addWork("W-HARVEST", "The Iron Harvest", "Ada Quill", new Series("Orchard Cycle", 2), "Fiction/Fantasy/Epic Fantasy",
                "The brass fruit ripens into war machines.");
        addEdition(HARVEST_HC, "W-HARVEST", Format.HARDCOVER, "26.99", RELEASED);
        addEdition(HARVEST_EB, "W-HARVEST", Format.EBOOK, "11.99", RELEASED);
        addWork("W-WINTER", "Winter of Gears", "Ada Quill", new Series("Orchard Cycle", 3), "Fiction/Fantasy/Epic Fantasy",
                "The final frost stops every gear.");
        addEdition(WINTER_HC, "W-WINTER", Format.HARDCOVER, "27.99", RELEASE_DAY);
        addEdition(WINTER_EB, "W-WINTER", Format.EBOOK, "12.99", RELEASE_DAY);
        addWork("W-TIDE", "The Glass Tide", "Milo Fenwick", null, "Fiction/Mystery", "A detective follows footprints that vanish at the waterline.");
        addEdition(TIDE_PB, "W-TIDE", Format.PAPERBACK, "8.99", RELEASED);
        addEdition(TIDE_EB, "W-TIDE", Format.EBOOK, "6.99", RELEASED);
        addEdition(isbn(10), "W-TIDE", Format.AUDIOBOOK, "19.99", RELEASED);
        addWork("W-STARS", "Cartographers of the Dark", "Rhea Okafor", null, "Fiction/Science Fiction", "Mapmakers chart the space between stars.");
        addEdition(STARS_PB, "W-STARS", Format.PAPERBACK, "14.99", RELEASED);
        addEdition(isbn(12), "W-STARS", Format.EBOOK, "7.99", RELEASED);
        addWork("W-CAFE", "Café Stories", "Inès Morel", null, "Fiction/Literary", "Twelve stories told across one café table.");
        addEdition(CAFE_PB, "W-CAFE", Format.PAPERBACK, "11.50", RELEASED);
        addEdition(isbn(14), "W-CAFE", Format.EBOOK, "6.00", RELEASED);
        addWork("W-BREAD", "Slow Bread", "Tomas Lind", null, "Nonfiction/Cooking", "Sourdough and patience.");
        addEdition(BREAD_HC, "W-BREAD", Format.HARDCOVER, "32.00", RELEASED);
        addWork("W-DRAGONS", "A Field Guide to Dragons", "Pell Arden", null, "Fiction/Fantasy/Urban Fantasy",
                "Spot a dragon in the city, from sewer wyrms to clockwork drakes.");
        addEdition(DRAGONS_PB, "W-DRAGONS", Format.PAPERBACK, "9.50", RELEASED);
        addEdition(DRAGONS_EB, "W-DRAGONS", Format.EBOOK, "4.99", RELEASED);
        addWork("W-EMPIRE", "Rivers of Empire", "Hana Sato", null, "Nonfiction/History", "How rivers drew the borders of nations.");
        addEdition(isbn(18), "W-EMPIRE", Format.HARDCOVER, "55.00", RELEASED);
        addEdition(isbn(19), "W-EMPIRE", Format.PAPERBACK, "18.00", RELEASED);
        addWork("W-CLOCKS", "Clocks and Clockmakers", "Owen Brask", null, "Nonfiction/History", "Six centuries of keeping time.");
        addEdition(isbn(20), "W-CLOCKS", Format.HARDCOVER, "45.00", RELEASED);
        for (Isbn isbn : List.of(ORCHARD_HC, ORCHARD_PB, HARVEST_HC, STARS_PB, CAFE_PB, BREAD_HC, DRAGONS_PB, isbn(18), isbn(19), isbn(20))) {
            store.orders.receiveStock(isbn, 10);
        }
        store.orders.receiveStock(TIDE_PB, 3);
        store.search.refresh();
        System.out.println("Catalog: " + store.catalog.works().size() + " works in " + store.catalog.editions().size()
                + " editions; indexed " + store.search.liveDocuments() + " works");
    }

    private void addWork(String id, String title, String author, Series series, String category, String description) {
        store.catalog.addWork(new Work(id, title, List.of(author), series, category, id.equals("W-CAFE") ? "fr" : "en", description));
    }

    private void addEdition(Isbn isbn, String workId, Format format, String price, LocalDate releaseDate) {
        store.catalog.addEdition(new Edition(isbn, workId, format, money(price), releaseDate, false));
    }

    private Order buy(String customer, boolean backorder, CartItem... items) {
        return store.orders.checkout("key-" + keys.incrementAndGet(), customer, List.of(items), backorder);
    }

    private Object tryBuy(String customer, CartItem item) {
        try {
            return buy(customer, false, item);
        } catch (BookstoreException refused) {
            return refused.getMessage();
        }
    }

    private static Object attempt(Runnable action) {
        try {
            action.run();
            return "ok";
        } catch (BookstoreException refused) {
            return refused.getMessage();
        }
    }

    private SearchResult find(SearchQuery query) {
        store.search.refresh();
        return store.search.search(query);
    }

    private void describe(Order order) {
        System.out.println(order.customerId() + "'s order " + order.id() + ": charged " + order.checkoutCharged()
                + " (shipping " + order.shipping() + ")");
        for (OrderLine line : order.lines()) {
            System.out.println("  " + line.describe() + ": " + line.unitPrice() + " + tax " + line.tax() + " -> " + line.status());
        }
    }

    private static void show(String label, SearchResult result) {
        System.out.println(label + ": " + result.titles());
    }

    private static String counts(SearchResult result, Facet facet) {
        return result.facets().getOrDefault(facet, List.of()).stream()
                .map(c -> c.value() + "=" + c.count() + (c.selected() ? "*" : "")).collect(Collectors.joining(", "));
    }

    private static List<String> titles(List<Recommendation> recommendations) {
        return recommendations.stream().map(Recommendation::title).toList();
    }

    private static void refused(String what, Runnable action) {
        try {
            action.run();
            System.out.println(what + ": accepted (unexpected)");
        } catch (RuntimeException e) {
            System.out.println(what + ": refused - " + e.getMessage());
        }
    }

    @SafeVarargs
    private static List<Object> race(Callable<Object>... tasks) throws Exception {
        ExecutorService pool = Executors.newFixedThreadPool(tasks.length);
        CountDownLatch start = new CountDownLatch(1);
        try {
            List<Future<Object>> futures = new ArrayList<>();
            for (Callable<Object> task : tasks) {
                futures.add(pool.submit(() -> {
                    start.await();
                    return task.call();
                }));
            }
            start.countDown();
            List<Object> results = new ArrayList<>();
            for (Future<Object> future : futures) {
                results.add(future.get());
            }
            return results;
        } finally {
            pool.shutdownNow();
        }
    }

    private static void section(String title) {
        System.out.println();
        System.out.println("=== " + title + " ===");
    }

    private static Isbn isbn(int n) {
        return new Isbn(Isbn.withCheckDigit("978%09d".formatted(n)));
    }

    private static Money money(String amount) {
        return Money.of(amount);
    }

    /** A clock that moves only when told to. */
    private static final class DemoClock extends Clock {
        private volatile Instant now;

        DemoClock(Instant start) {
            now = start;
        }

        synchronized void advance(Duration duration) {
            now = now.plus(duration);
        }

        @Override
        public ZoneId getZone() {
            return ZoneOffset.UTC;
        }

        @Override
        public Clock withZone(ZoneId zone) {
            return this;
        }

        @Override
        public Instant instant() {
            return now;
        }
    }

    /** An in-memory card processor, idempotent by key. */
    private static final class DemoPayments implements PaymentGateway {
        private final Map<String, Charge> byKey = new ConcurrentHashMap<>();
        private final Map<String, Money> taken = new ConcurrentHashMap<>();
        private final Map<String, String> customers = new ConcurrentHashMap<>();
        private final Map<String, Money> refunds = new ConcurrentHashMap<>();
        private final Map<String, String> declined = new ConcurrentHashMap<>();
        private final AtomicInteger sequence = new AtomicInteger();

        void decline(String customerId, String reason) {
            declined.put(customerId, reason);
        }

        void approve(String customerId) {
            declined.remove(customerId);
        }

        @Override
        public Charge charge(String key, String customerId, Money amount) {
            return byKey.computeIfAbsent(key, k -> {
                if (declined.containsKey(customerId)) {
                    return new Charge(null, false, declined.get(customerId));
                }
                String id = "CH-" + sequence.incrementAndGet();
                taken.put(id, amount);
                customers.put(id, customerId);
                return new Charge(id, true, null);
            });
        }

        @Override
        public void refund(String key, String chargeId, Money amount) {
            refunds.putIfAbsent(key, amount);
        }

        Money charged(String customerId) {
            return taken.entrySet().stream().filter(e -> customers.get(e.getKey()).equals(customerId))
                    .map(Map.Entry::getValue).reduce(Money.ZERO, Money::plus);
        }

        Money net() {
            Money refunded = refunds.values().stream().reduce(Money.ZERO, Money::plus);
            return taken.values().stream().reduce(Money.ZERO, Money::plus).minus(refunded);
        }
    }

    /** Keeps every message per customer. */
    private static final class DemoNotifier implements Notifier {
        private final Map<String, List<String>> messages = new ConcurrentHashMap<>();

        @Override
        public void notify(String customerId, String message) {
            messages.computeIfAbsent(customerId, c -> new CopyOnWriteArrayList<>()).add(message);
        }

        List<String> messages(String customerId) {
            return List.copyOf(messages.getOrDefault(customerId, List.of()));
        }

        String last(String customerId) {
            List<String> all = messages(customerId);
            return all.isEmpty() ? "(nothing)" : all.getLast();
        }
    }
}
