package com.lld.bookstore.support;

import com.lld.bookstore.Bookstore;
import com.lld.bookstore.catalog.Edition;
import com.lld.bookstore.catalog.Series;
import com.lld.bookstore.catalog.Work;
import com.lld.bookstore.model.Format;
import com.lld.bookstore.model.Isbn;
import com.lld.bookstore.model.Money;
import com.lld.bookstore.order.CartItem;
import com.lld.bookstore.order.Order;
import com.lld.bookstore.search.SearchQuery;
import com.lld.bookstore.search.SearchResult;

import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneOffset;
import java.util.Arrays;
import java.util.List;
import java.util.Random;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * A store with ten works across fiction and nonfiction, most in several formats, and ten copies of every printed
 * edition except the scarce Glass Tide paperback (3) and the unreleased Winter of Gears hardcover (none yet).
 */
public final class TestStore {

    public static final Instant START = Instant.parse("2026-03-02T10:00:00Z");
    public static final LocalDate RELEASED = LocalDate.parse("2025-03-02");
    public static final LocalDate RELEASE_DAY = LocalDate.parse("2026-03-12");

    public static final Isbn ORCHARD_HC = isbn(1);
    public static final Isbn ORCHARD_PB = isbn(2);
    public static final Isbn ORCHARD_EB = isbn(3);
    public static final Isbn HARVEST_HC = isbn(4);
    public static final Isbn HARVEST_EB = isbn(5);
    public static final Isbn WINTER_HC = isbn(6);
    public static final Isbn WINTER_EB = isbn(7);
    public static final Isbn TIDE_PB = isbn(8);
    public static final Isbn TIDE_EB = isbn(9);
    public static final Isbn TIDE_AUDIO = isbn(10);
    public static final Isbn STARS_PB = isbn(11);
    public static final Isbn STARS_EB = isbn(12);
    public static final Isbn CAFE_PB = isbn(13);
    public static final Isbn CAFE_EB = isbn(14);
    public static final Isbn BREAD_HC = isbn(15);
    public static final Isbn DRAGONS_PB = isbn(16);
    public static final Isbn DRAGONS_EB = isbn(17);
    public static final Isbn EMPIRE_HC = isbn(18);
    public static final Isbn EMPIRE_PB = isbn(19);
    public static final Isbn CLOCKS_HC = isbn(20);

    public final MutableClock clock = new MutableClock(START);
    public final FakePayments payments = new FakePayments();
    public final RecordingNotifier notifier = new RecordingNotifier();
    public final Bookstore store = new Bookstore(clock, ZoneOffset.UTC, payments, notifier, new Random(7));
    private final AtomicInteger keys = new AtomicInteger();

    public TestStore() {
        work("W-ORCHARD", "The Clockwork Orchard", "Ada Quill", new Series("Orchard Cycle", 1), "Fiction/Fantasy/Epic Fantasy", "en",
                "An orphan inherits an orchard of clockwork trees that bear brass fruit.");
        edition(ORCHARD_HC, "W-ORCHARD", Format.HARDCOVER, "24.99", RELEASED);
        edition(ORCHARD_PB, "W-ORCHARD", Format.PAPERBACK, "12.99", RELEASED);
        edition(ORCHARD_EB, "W-ORCHARD", Format.EBOOK, "9.99", RELEASED);
        work("W-HARVEST", "The Iron Harvest", "Ada Quill", new Series("Orchard Cycle", 2), "Fiction/Fantasy/Epic Fantasy", "en",
                "The brass fruit ripens into war machines.");
        edition(HARVEST_HC, "W-HARVEST", Format.HARDCOVER, "26.99", RELEASED);
        edition(HARVEST_EB, "W-HARVEST", Format.EBOOK, "11.99", RELEASED);
        work("W-WINTER", "Winter of Gears", "Ada Quill", new Series("Orchard Cycle", 3), "Fiction/Fantasy/Epic Fantasy", "en",
                "The final frost stops every gear.");
        edition(WINTER_HC, "W-WINTER", Format.HARDCOVER, "27.99", RELEASE_DAY);
        edition(WINTER_EB, "W-WINTER", Format.EBOOK, "12.99", RELEASE_DAY);
        work("W-TIDE", "The Glass Tide", "Milo Fenwick", null, "Fiction/Mystery", "en",
                "A detective follows footprints that vanish at the waterline.");
        edition(TIDE_PB, "W-TIDE", Format.PAPERBACK, "8.99", RELEASED);
        edition(TIDE_EB, "W-TIDE", Format.EBOOK, "6.99", RELEASED);
        edition(TIDE_AUDIO, "W-TIDE", Format.AUDIOBOOK, "19.99", RELEASED);
        work("W-STARS", "Cartographers of the Dark", "Rhea Okafor", null, "Fiction/Science Fiction", "en",
                "Mapmakers chart the space between stars.");
        edition(STARS_PB, "W-STARS", Format.PAPERBACK, "14.99", RELEASED);
        edition(STARS_EB, "W-STARS", Format.EBOOK, "7.99", RELEASED);
        work("W-CAFE", "Café Stories", "Inès Morel", null, "Fiction/Literary", "fr",
                "Twelve stories told across one café table.");
        edition(CAFE_PB, "W-CAFE", Format.PAPERBACK, "11.50", RELEASED);
        edition(CAFE_EB, "W-CAFE", Format.EBOOK, "6.00", RELEASED);
        work("W-BREAD", "Slow Bread", "Tomas Lind", null, "Nonfiction/Cooking", "en", "Sourdough and patience.");
        edition(BREAD_HC, "W-BREAD", Format.HARDCOVER, "32.00", RELEASED);
        work("W-DRAGONS", "A Field Guide to Dragons", "Pell Arden", null, "Fiction/Fantasy/Urban Fantasy", "en",
                "Spot a dragon in the city, from sewer wyrms to clockwork drakes.");
        edition(DRAGONS_PB, "W-DRAGONS", Format.PAPERBACK, "9.50", RELEASED);
        edition(DRAGONS_EB, "W-DRAGONS", Format.EBOOK, "4.99", RELEASED);
        work("W-EMPIRE", "Rivers of Empire", "Hana Sato", null, "Nonfiction/History", "en",
                "How rivers drew the borders of nations.");
        edition(EMPIRE_HC, "W-EMPIRE", Format.HARDCOVER, "55.00", RELEASED);
        edition(EMPIRE_PB, "W-EMPIRE", Format.PAPERBACK, "18.00", RELEASED);
        work("W-CLOCKS", "Clocks and Clockmakers", "Owen Brask", null, "Nonfiction/History", "en",
                "Six centuries of keeping time.");
        edition(CLOCKS_HC, "W-CLOCKS", Format.HARDCOVER, "45.00", RELEASED);
        for (Isbn isbn : List.of(ORCHARD_HC, ORCHARD_PB, HARVEST_HC, STARS_PB, CAFE_PB, BREAD_HC, DRAGONS_PB, EMPIRE_HC, EMPIRE_PB, CLOCKS_HC)) {
            store.orders.receiveStock(isbn, 10);
        }
        store.orders.receiveStock(TIDE_PB, 3);
        store.search.refresh();
    }

    public static Isbn isbn(int n) {
        return new Isbn(Isbn.withCheckDigit("978%09d".formatted(n)));
    }

    public void work(String id, String title, String author, Series series, String category, String language, String description) {
        store.catalog.addWork(new Work(id, title, List.of(author), series, category, language, description));
    }

    public void edition(Isbn isbn, String workId, Format format, String price, LocalDate releaseDate) {
        store.catalog.addEdition(new Edition(isbn, workId, format, Money.of(price), releaseDate, false));
    }

    /** Buys one copy of each edition, refusing backorders. */
    public Order buy(String customer, Isbn... isbns) {
        return store.orders.checkout(key(), customer, Arrays.stream(isbns).map(CartItem::of).toList(), false);
    }

    public Order buy(String customer, boolean allowBackorder, CartItem... items) {
        return store.orders.checkout(key(), customer, List.of(items), allowBackorder);
    }

    public String key() {
        return "key-" + keys.incrementAndGet();
    }

    public SearchResult search(SearchQuery query) {
        store.search.refresh();
        return store.search.search(query);
    }

    public SearchResult search(String text) {
        return search(SearchQuery.of(text).limit(20));
    }

    public void advance(Duration duration) {
        clock.advance(duration);
    }

    /** Moves the clock to five past midnight on release day; the release job has not run yet. */
    public void reachReleaseDay() {
        clock.advance(Duration.between(clock.instant(), RELEASE_DAY.atStartOfDay(ZoneOffset.UTC).toInstant().plusSeconds(300)));
    }

    /** Release day, and the release job has run. */
    public int release() {
        reachReleaseDay();
        return store.orders.releaseDue();
    }

    public static Money money(String amount) {
        return Money.of(amount);
    }
}
