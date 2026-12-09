package com.lld.ecommerce;

import com.lld.ecommerce.checkout.CartLine;
import com.lld.ecommerce.checkout.CheckoutRequest;
import com.lld.ecommerce.checkout.CheckoutResult;
import com.lld.ecommerce.checkout.SagaState;
import com.lld.ecommerce.checkout.SagaView;
import com.lld.ecommerce.events.DomainEvent.OrderPlaced;
import com.lld.ecommerce.events.DomainEvent.ShipmentShipped;
import com.lld.ecommerce.events.MessageBus;
import com.lld.ecommerce.events.Notifier;
import com.lld.ecommerce.events.OutboxEvent;
import com.lld.ecommerce.flashsale.ClaimView;
import com.lld.ecommerce.flashsale.FlashSale;
import com.lld.ecommerce.inventory.Allocation;
import com.lld.ecommerce.inventory.FewestShipments;
import com.lld.ecommerce.inventory.LineRequest;
import com.lld.ecommerce.inventory.NearestFirst;
import com.lld.ecommerce.inventory.Warehouse;
import com.lld.ecommerce.model.Location;
import com.lld.ecommerce.model.Money;
import com.lld.ecommerce.order.LineView;
import com.lld.ecommerce.order.OrderStatus;
import com.lld.ecommerce.order.OrderView;
import com.lld.ecommerce.order.ReturnView;
import com.lld.ecommerce.order.ShipmentStatus;
import com.lld.ecommerce.order.ShipmentView;
import com.lld.ecommerce.payment.Authorization;
import com.lld.ecommerce.payment.Capture;
import com.lld.ecommerce.payment.PaymentGateway;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.SplittableRandom;
import java.util.TreeMap;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.IntFunction;
import java.util.stream.Collectors;
import java.util.stream.Stream;

/**
 * A walk through the shop: where orders ship from, the checkout saga, races for the last unit, idempotent retries,
 * payments in doubt, crash recovery, a flash sale, the transactional outbox, fulfilment, and the scrubbers.
 */
public final class ECommerceDemo {

    private static final String[] SKUS = {"LAMP", "MUG", "CHAIR", "CABLE", "HEADSET", "CONSOLE"};
    private static final String[] WAREHOUSES = {"WEST", "CENTRAL", "EAST"};
    private static final Location RENO = new Location("Reno", 39.5296, -119.8138);
    private static final Location DALLAS = new Location("Dallas", 32.7767, -96.7970);
    private static final Location NEWARK = new Location("Newark", 40.7357, -74.1724);
    private static final Location SEATTLE = new Location("Seattle", 47.6062, -122.3321);
    private static final Location BOSTON = new Location("Boston", 42.3601, -71.0589);
    private static final Location AUSTIN = new Location("Austin", 30.2672, -97.7431);
    private static final Location DENVER = new Location("Denver", 39.7392, -104.9903);
    private static final Location CHICAGO = new Location("Chicago", 41.8781, -87.6298);
    private static final Location[] PLACES = {SEATTLE, BOSTON, AUSTIN, DENVER, CHICAGO};

    private final DemoClock clock = new DemoClock(Instant.parse("2026-12-01T09:00:00Z"));
    private final DemoPayments payments = new DemoPayments();
    private final DemoNotifier notifier = new DemoNotifier();
    private final AtomicReference<SagaState> crashAt = new AtomicReference<>();
    private final AtomicBoolean crashRelay = new AtomicBoolean();
    private final Map<String, Integer> writtenOff = new ConcurrentHashMap<>();
    private final AtomicInteger keys = new AtomicInteger();
    private DemoBus bus;
    private final Shop shop = Shop.builder(clock, payments, notifier)
            .sagaHooks((state, checkoutId) -> {
                if (crashAt.compareAndSet(state, null)) {
                    throw new IllegalStateException("The server crashed");
                }
            })
            .bus(inner -> bus = new DemoBus(inner))
            .afterPublish(event -> {
                if (event.payload() instanceof ShipmentShipped && crashRelay.compareAndSet(true, false)) {
                    throw new IllegalStateException("The relay crashed");
                }
            })
            .build();
    private int sections;

    public static void main(String[] args) {
        new ECommerceDemo().run();
    }

    private ECommerceDemo() {
        shop.inventory.addWarehouse("WEST", "Reno", RENO);
        shop.inventory.addWarehouse("CENTRAL", "Dallas", DALLAS);
        shop.inventory.addWarehouse("EAST", "Newark", NEWARK);
        product("LAMP", "Desk lamp", "24.99", "WEST", 5, "EAST", 5);
        product("MUG", "Coffee mug", "9.99", "WEST", 10, "CENTRAL", 10, "EAST", 10);
        product("CHAIR", "Office chair", "149.00", "CENTRAL", 2, "EAST", 1);
        product("CABLE", "USB-C cable", "7.49", "EAST", 20);
        product("HEADSET", "Headset", "59.00", "WEST", 1);
        product("CONSOLE", "Game console", "499.00", "WEST", 10, "EAST", 10);
    }

    private void run() {
        whereOrdersShipFrom();
        checkout();
        racesPricesAndShortages();
        retriesDeclinesAndSilence();
        crashes();
        holdsThatRunOut();
        flashSale();
        outbox();
        fulfilment();
        everythingAtOnce();
    }

    private void whereOrdersShipFrom() {
        section("Where an order ships from: the nearest warehouse, or the fewest parcels");
        say("Kilometres from each city to the warehouses:");
        say("  %-8s %7s %7s %7s", "", "Reno", "Dallas", "Newark");
        for (Location city : List.of(SEATTLE, BOSTON, AUSTIN)) {
            say("  %-8s %,7.0f %,7.0f %,7.0f", city, city.distanceKm(RENO), city.distanceKm(DALLAS), city.distanceKm(NEWARK));
        }
        Warehouse west = shop.inventory.warehouse("WEST");
        Warehouse east = shop.inventory.warehouse("EAST");
        Map<String, Map<Warehouse, Integer>> stock = Map.of("LAMP", Map.of(west, 5, east, 5), "CABLE", Map.of(east, 20));
        List<LineRequest> lines = List.of(new LineRequest("LAMP", 1), new LineRequest("CABLE", 1));
        say("Seattle orders a lamp (in Reno and Newark) and a cable (only in Newark):");
        say("  nearest first:  %s", new NearestFirst().allocate(lines, stock, SEATTLE).orElseThrow());
        say("  fewest parcels: %s", new FewestShipments().allocate(lines, stock, SEATTLE).orElseThrow());
        say("Nearest first sends two parcels; fewest parcels sends one, from Newark. The shop uses fewest parcels.");

        Warehouse big = new Warehouse("BIG", "Big", DALLAS);
        Warehouse left = new Warehouse("LEFT", "Left", RENO);
        Warehouse right = new Warehouse("RIGHT", "Right", NEWARK);
        Map<String, Map<Warehouse, Integer>> spread = Map.of(
                "A", Map.of(big, 1, left, 1), "B", Map.of(big, 1, right, 1), "C", Map.of(big, 1, left, 1),
                "D", Map.of(big, 1, right, 1), "E", Map.of(left, 1), "F", Map.of(right, 1));
        List<LineRequest> six = Stream.of("A", "B", "C", "D", "E", "F").map(sku -> new LineRequest(sku, 1)).toList();
        say("Fewest parcels is set cover. BIG has A-D, LEFT has A, C, E and RIGHT has B, D, F; the order wants A-F:");
        say("  exact search (up to 12 warehouses): %s", warehouses(new FewestShipments().allocate(six, spread, DENVER).orElseThrow()));
        say("  greedy (beyond 12):                 %s", warehouses(new FewestShipments(0).allocate(six, spread, DENVER).orElseThrow()));
        say("Greedy takes BIG first because it covers the most, and then still needs both others.");
    }

    private void checkout() {
        section("Checkout: hold the stock, authorize the card, then place the order");
        CheckoutRequest annsCart = request("ann", BOSTON, line("LAMP", 2), line("MUG", 1));
        CheckoutResult ann = shop.checkout.checkout(annsCart);
        say("Ann (Boston), 2 lamps and a mug: %s, %s with free shipping, %s", ann.orderId(), ann.total(), parcels(order(ann)));
        shop.checkout.saga(annsCart.checkoutId()).history().forEach(entry -> say("  %s", entry));
        CheckoutResult bob = buy("bob", AUSTIN, line("CHAIR", 3));
        say("Bob (Austin), 3 chairs: Dallas has 2 and Newark 1, so %s ships as %s", bob.orderId(), parcels(order(bob)));
        CheckoutResult cy = buy("cy", SEATTLE, line("LAMP", 1), line("CABLE", 1));
        say("Cy (Seattle), a lamp and a cable: 32.48 is under 35.00, so 5.99 shipping makes %s; %s", cy.total(), parcels(order(cy)));
        publish();
        say("Ann's email: %s", notifier.last("ann"));
    }

    private void racesPricesAndShortages() {
        section("One headset and sixteen shoppers; prices that moved; carts that cannot be filled");
        int holdsBefore = payments.authorizations();
        List<Object> outcomes = race(16, i -> buy("racer" + i, DENVER, line("HEADSET", 1)));
        say("Sixteen shoppers buy the last headset at the same moment: %d order, and %s",
                outcomes.stream().filter(CheckoutResult.class::isInstance).count(), refusals(outcomes));
        say("Reno now has %d on hand, %d of it reserved; card holds placed: %d (the losers never reached payment)",
                shop.inventory.stock("HEADSET", "WEST").onHand(), shop.inventory.stock("HEADSET", "WEST").reserved(),
                payments.authorizations() - holdsBefore);

        CartLine lampSeen = line("LAMP", 1);
        CartLine mugSeen = line("MUG", 1);
        shop.catalog.changePrice("LAMP", Money.of("27.99"));
        shop.catalog.changePrice("MUG", Money.of("8.99"));
        try {
            buy("dan", CHICAGO, lampSeen);
        } catch (PriceChangedException e) {
            say("Dan's cart shows the lamp at 24.99, but it now costs 27.99: \"%s\"", e.getMessage());
            CheckoutResult dan = buy("dan", CHICAGO, new CartLine("LAMP", 1, e.newPrices().get("LAMP")));
            say("Dan accepts the new price: %s for %s", dan.orderId(), dan.total());
        }
        CheckoutResult eve = buy("eve", CHICAGO, mugSeen, line("CABLE", 4));
        say("Eve's cart shows the mug at 9.99; it fell to 8.99 and she pays that: %s, mug at %s",
                eve.orderId(), order(eve).line("MUG").unitPrice());
        shop.catalog.changePrice("LAMP", Money.of("24.99"));
        shop.catalog.changePrice("MUG", Money.of("9.99"));
        refused("Fay asks for 2 mugs, a chair and a headset", () -> buy("fay", AUSTIN, line("MUG", 2), line("CHAIR", 1), line("HEADSET", 1)));
        say("Every short line is named at once, and Fay's mugs were never held: %d mugs available", shop.inventory.available("MUG"));
    }

    private void retriesDeclinesAndSilence() {
        section("Retries, a declined card, and a card provider that goes quiet");
        CheckoutRequest gilsCart = request("gil", BOSTON, line("MUG", 2), line("CABLE", 3));
        int holdsBefore = payments.authorizations();
        List<Object> retries = race(5, i -> shop.checkout.checkout(gilsCart));
        say("Gil's browser sends the same checkout 5 times at once: orders %s, card holds %d",
                retries.stream().map(r -> ((CheckoutResult) r).orderId()).distinct().toList(), payments.authorizations() - holdsBefore);
        refused("Gil sends the same key with a different cart",
                () -> shop.checkout.checkout(new CheckoutRequest(gilsCart.checkoutId(), "gil", List.of(line("MUG", 5)), BOSTON)));

        payments.declineNext(1);
        refused("Hal's card is declined for a console", () -> buy("hal", BOSTON, line("CONSOLE", 1)));
        say("Consoles available afterwards: %d of 20 (the hold was released at once)", shop.inventory.available("CONSOLE"));

        payments.timeOutNext(1, true);
        int beforeIvy = payments.authorizations();
        CheckoutRequest ivysCart = request("ivy", BOSTON, line("LAMP", 1));
        CheckoutResult ivy = shop.checkout.checkout(ivysCart);
        say("Ivy's payment times out (the provider did place the hold, but the answer was lost): %s, \"%s\"",
                ivy.status(), ivy.message());
        clock.advance(Duration.ofMinutes(2));
        shop.tick();
        SagaView ivysSaga = shop.checkout.saga(ivysCart.checkoutId());
        say("Two minutes later the recovery job asks again with the same key: %s after %d attempts, %d hold placed",
                ivysSaga.state(), ivysSaga.authorizationAttempts(), payments.authorizations() - beforeIvy);
        say("Ivy's email: %s", notifier.last("ivy"));

        payments.timeOutNext(100, false);
        CheckoutRequest josCart = request("jo", BOSTON, line("CONSOLE", 1));
        shop.checkout.checkout(josCart);
        for (int i = 0; i < 3; i++) {
            clock.advance(Duration.ofMinutes(2));
            shop.tick();
        }
        SagaView josSaga = shop.checkout.saga(josCart.checkoutId());
        say("The provider stays silent for Jo: after %d attempts the saga is %s and the console is free again (%d available)",
                josSaga.authorizationAttempts(), josSaga.state(), shop.inventory.available("CONSOLE"));
        payments.timeOutNext(0, false);
        clock.advance(Duration.ofMinutes(2));
        shop.tick();
        say("The provider answers again: the saga is %s, every hold for Jo is released (%s open), and Jo is told:",
                shop.checkout.saga(josCart.checkoutId()).state(), payments.openHoldsOf("jo"));
        say("  %s", notifier.last("jo"));
    }

    private void crashes() {
        section("A server that dies mid-checkout: recovery undoes the early steps and finishes the late ones");
        crashAt.set(SagaState.RESERVED);
        CheckoutRequest kimsCart = request("kim", BOSTON, line("CONSOLE", 2));
        try {
            shop.checkout.checkout(kimsCart);
        } catch (IllegalStateException crash) {
            say("Kim's checkout: \"%s\" right after holding 2 consoles; %d available", crash.getMessage(), shop.inventory.available("CONSOLE"));
        }
        clock.advance(Duration.ofMinutes(2));
        shop.tick();
        say("Recovery finds the saga untouched for a minute and undoes it: %s, %d consoles available",
                shop.checkout.saga(kimsCart.checkoutId()).state(), shop.inventory.available("CONSOLE"));
        say("  Kim is told: %s", notifier.last("kim"));

        crashAt.set(SagaState.AUTHORIZED);
        int holdsBefore = payments.authorizations();
        CheckoutRequest leesCart = request("lee", BOSTON, line("MUG", 3));
        try {
            shop.checkout.checkout(leesCart);
        } catch (IllegalStateException crash) {
            say("Lee's checkout: \"%s\" right after the card was authorized", crash.getMessage());
        }
        clock.advance(Duration.ofMinutes(2));
        shop.tick();
        SagaView lee = shop.checkout.saga(leesCart.checkoutId());
        say("Recovery moves it forward instead: %s, order %s, %d card hold", lee.state(), lee.orderId(),
                payments.authorizations() - holdsBefore);
        say("Lee retries the checkout and gets the same order: %s", shop.checkout.checkout(leesCart).orderId());
    }

    private void holdsThatRunOut() {
        section("Holds that run out: expiry is lazy, the sweeper makes it real");
        shop.inventory.reserve("cart-demo", List.of(new LineRequest("CABLE", 3)), BOSTON, Duration.ofMinutes(15), null);
        say("A 15-minute hold on 3 cables: %d available", shop.inventory.available("CABLE"));
        clock.advance(Duration.ofMinutes(16));
        say("16 minutes later, before the sweeper runs: still %s, %d available (a late commit would still win)",
                shop.inventory.reservation("cart-demo").status().label(), shop.inventory.available("CABLE"));
        shop.inventory.expireReservations();
        say("The sweeper runs: %s, %d available", shop.inventory.reservation("cart-demo").status().label(), shop.inventory.available("CABLE"));
        refused("Committing it now", () -> shop.inventory.commit("cart-demo"));
    }

    private void flashSale() {
        section("A flash sale: 100 consoles at 299.00, and 2,000 fans");
        shop.inventory.receive("CONSOLE", "EAST", 200);
        int ordinaryBefore = shop.inventory.available("CONSOLE");
        Instant start = clock.instant();
        shop.flashSales.schedule(new FlashSale("drop", "CONSOLE", Money.of("299.00"), start, start.plus(Duration.ofHours(1)), 100, 1));
        say("The sale sets 100 consoles aside: ordinary stock goes from %d to %d", ordinaryBefore, shop.inventory.available("CONSOLE"));

        List<Object> taps = race(10, i -> shop.flashSales.claim("drop", "mo"));
        say("Mo taps Buy 10 times at once: %d claim; %s", taps.stream().filter(ClaimView.class::isInstance).count(), refusals(taps));
        List<Object> rush = race(2000, i -> shop.flashSales.claim("drop", "fan" + i));
        List<ClaimView> claims = new ArrayList<>(claims(taps));
        claims.addAll(claims(rush));
        say("2,000 fans press Buy at once: %d claims; %s", claims(rush).size(), refusals(rush));
        say("The count lives in %d shards updated by compare-and-set, so the fans never queue on one lock; unclaimed: %d",
                shop.settings.saleShards(), shop.flashSales.sale("drop").unclaimed());

        int paid = 0;
        for (ClaimView claim : claims.subList(0, 60)) {
            buyWithClaim(claim);
            paid++;
        }
        say("%d claimants pay at 299.00; 40 walk away", paid);
        clock.advance(Duration.ofMinutes(5));
        shop.tick();
        say("Five minutes later their claims expire and the units go back to the sale: %d unclaimed", shop.flashSales.sale("drop").unclaimed());
        List<Object> late = race(100, i -> shop.flashSales.claim("drop", "late" + i));
        List<ClaimView> lateClaims = claims(late);
        say("100 latecomers try: %d claims; %s", lateClaims.size(), refusals(late));
        for (ClaimView claim : lateClaims.subList(0, 25)) {
            buyWithClaim(claim);
        }
        say("25 of them pay; 15 do not");
        clock.advance(Duration.ofHours(1));
        shop.tick();
        long saleOrders = allOrders().stream().filter(o -> o.lines().stream().anyMatch(LineView::flashSale)).count();
        say("The sale ends and the unpaid units go back to ordinary stock: %d orders at 299.00, ordinary stock %d (was %d)",
                saleOrders, shop.inventory.available("CONSOLE"), ordinaryBefore);
        refused("Mo tries one more time", () -> shop.flashSales.claim("drop", "mo"));
    }

    private void outbox() {
        section("The outbox: an outage and a relay crash lose nothing and double nothing");
        publish();
        CheckoutResult nia = buy("nia", SEATTLE, line("LAMP", 1), line("CABLE", 1));
        publish();
        bus.down = true;
        order(nia).shipments().forEach(parcel -> ship(parcel.id()));
        int sent = shop.relay.publishPending();
        say("Newark is out of lamps, so Nia's order comes as %s", parcels(order(nia)));
        say("The message bus is down while both parcels ship: the relay sends %d events and %d wait in the outbox",
                sent, shop.outbox.pending().size());
        bus.down = false;
        publish();
        say("The bus is back and they go out in order, each parcel charged as it shipped: %s", payments.log(order(nia).authorizationId()));

        CheckoutResult oz = buy("oz", BOSTON, line("LAMP", 2));
        publish();
        crashRelay.set(true);
        ship(order(oz).shipments().getFirst().id());
        try {
            shop.relay.publishPending();
        } catch (IllegalStateException crash) {
            say("The relay publishes Oz's ShipmentShipped, then dies before marking it sent (\"%s\")", crash.getMessage());
        }
        int duplicates = shop.duplicatesIgnored();
        publish();
        say("It restarts and publishes the event again: %d consumers ignore the copy. Oz's card: %s",
                shop.duplicatesIgnored() - duplicates, payments.log(order(oz).authorizationId()));
        say("Oz's emails about the parcel: %s", notifier.all("oz").stream().filter(m -> m.startsWith("Parcel")).toList());
        say("The sales ledger, built from events alone (net units per product): %s", shop.ledger.all());
    }

    private void fulfilment() {
        section("Fulfilment: packing, missing items, cancellations, charges and returns");
        shop.inventory.receive("LAMP", "EAST", 10);
        CheckoutResult pat = buy("pat", BOSTON, line("LAMP", 2), line("MUG", 1));
        String patsParcel = order(pat).shipments().getFirst().id();
        shop.orders.startPicking(patsParcel);
        OrderView patAfter = missing(patsParcel, "LAMP", 1);
        publish();
        say("Newark gets 10 lamps; packing Pat's order it finds only one of two. The other is written off and sent from Reno:");
        say("  %s", parcels(patAfter));
        say("  Pat is told: %s", notifier.last("pat"));
        OrderView headset = allOrders().stream()
                .filter(o -> o.lines().stream().anyMatch(l -> l.sku().equals("HEADSET"))).findFirst().orElseThrow();
        shop.orders.startPicking(headset.shipments().getFirst().id());
        missing(headset.shipments().getFirst().id(), "HEADSET", 1);
        publish();
        say("The headset sold in section 3 cannot be found either, and there is no other. Its buyer is told:");
        say("  %s", notifier.last(headset.customerId()));

        List<OrderView> mugs = new ArrayList<>();
        for (int i = 0; i < 20; i++) {
            mugs.add(order(buy("mug" + i, CHICAGO, line("MUG", 1))));
        }
        int bothWon = 0;
        for (OrderView order : mugs) {
            String parcel = order.shipments().getFirst().id();
            List<Object> pair = race(2, i -> i == 0 ? shop.orders.startPicking(parcel) : shop.orders.cancelAll(order.id()));
            bothWon += pair.stream().noneMatch(CommerceException.class::isInstance) ? 1 : 0;
        }
        long cancelled = mugs.stream().filter(o -> shop.orders.order(o.id()).status() == OrderStatus.CANCELLED).count();
        say("20 customers cancel at the moment the warehouse starts packing their mug: one side wins each time "
                + "(cancelled + packed = %d, both = %d)", cancelled + mugs.stream().filter(o -> shop.orders.order(o.id())
                .shipments().getFirst().status() == ShipmentStatus.PICKING).count(), bothWon);

        CheckoutResult quinn = buy("quinn", CHICAGO, line("CABLE", 5));
        shop.orders.cancel(quinn.orderId(), "CABLE", 2);
        ship(order(quinn).shipments().getFirst().id());
        publish();
        say("Quinn cancels 2 of 5 cables before packing; shipping charges %s for the other 3 and releases the rest of the hold",
                order(quinn).captured());

        OrderView ann = shop.orders.forCheckout("web-ann-1").orElseThrow();
        ship(ann.shipments().getFirst().id());
        shop.orders.deliver(ann.shipments().getFirst().id());
        int newarkLamps = shop.inventory.stock("LAMP", "EAST").onHand();
        clock.advance(Duration.ofDays(10));
        ReturnView lamp = shop.orders.requestReturn(ann.id(), "LAMP", 1, "too bright");
        shop.orders.receiveReturn(lamp.id(), true);
        ReturnView mug = shop.orders.requestReturn(ann.id(), "MUG", 1, "arrived chipped");
        shop.orders.receiveReturn(mug.id(), false);
        publish();
        say("Ann returns a lamp and a chipped mug after 10 days: refunded %s; the lamp goes back on Newark's shelf (%d -> %d), the mug does not",
                shop.orders.order(ann.id()).refunded(), newarkLamps, shop.inventory.stock("LAMP", "EAST").onHand());
        clock.advance(Duration.ofDays(21));
        refused("Ann returns the other lamp on day 31", () -> shop.orders.requestReturn(ann.id(), "LAMP", 1, "changed my mind"));

        OrderView bob = shop.orders.forCheckout("web-bob-2").orElseThrow();
        ship(bob.shipmentFrom("CENTRAL").id());
        publish();
        payments.expire(bob.authorizationId());
        ship(bob.shipmentFrom("EAST").id());
        publish();
        say("Bob's Dallas parcel is charged; his card hold then expires, so the Newark parcel's charge fails: %s owed",
                shop.orders.order(bob.id()).unpaid());
        say("  Bob is told: %s", notifier.last("bob"));
        shop.orders.deliver(bob.shipmentFrom("CENTRAL").id());
        clock.advance(Duration.ofDays(1));
        shop.orders.deliver(bob.shipmentFrom("EAST").id());
        ReturnView chair = shop.orders.requestReturn(bob.id(), "CHAIR", 1, "too big");
        shop.orders.receiveReturn(chair.id(), true);
        publish();
        say("Bob returns a chair, which comes from the newest parcel, the unpaid one: nothing to refund, %s owed now", shop.orders.order(bob.id()).unpaid());
        say("  Bob is told: %s", notifier.last("bob"));
    }

    private void everythingAtOnce() {
        section("Everything at once: 8 threads shop, pack, lose, ship, cancel and return at random");
        shop.inventory.receive("MUG", "CENTRAL", 60);
        shop.inventory.receive("LAMP", "WEST", 20);
        shop.inventory.receive("CABLE", "EAST", 40);
        Map<String, Integer> before = received();
        List<String> orderIds = new CopyOnWriteArrayList<>();
        AtomicInteger operations = new AtomicInteger();
        List<Object> workers = race(8, worker -> {
            SplittableRandom random = new SplittableRandom(2026 + worker);
            for (int step = 0; step < 150; step++) {
                try {
                    act(random, orderIds);
                } catch (CommerceException refused) {
                    // sold out, too late to cancel, nothing delivered yet: refusals are part of shopping
                }
                operations.incrementAndGet();
            }
            return null;
        });
        clock.advance(Duration.ofHours(1));
        shop.tick();
        publish();
        say("%,d operations, %d unexpected failures", operations.get(), workers.stream().filter(w -> w != null).count());
        List<String> problems = shop.check();
        say("Scrubbers (stock = holds, parcels = reservations, money = parcels, claims = pool): %s",
                problems.isEmpty() ? "no problems" : problems);
        say("Units received = on hand + shipped - restocked + written off, for every product: %s", before.equals(received()) ? "yes" : before + " vs " + received());
        List<OrderView> orders = allOrders();
        Money captured = orders.stream().map(OrderView::captured).reduce(Money.ZERO, Money::plus);
        Money refunded = orders.stream().map(OrderView::refunded).reduce(Money.ZERO, Money::plus);
        say("Card provider's captures and refunds match the orders': %s",
                captured.equals(payments.captured()) && refunded.equals(payments.refunded()) ? "yes" : "no");
        Set<String> stillShipping = orders.stream().filter(o -> o.shipments().stream()
                        .anyMatch(s -> s.status() == ShipmentStatus.PENDING || s.status() == ShipmentStatus.PICKING))
                .map(OrderView::authorizationId).collect(Collectors.toSet());
        say("Every open card hold belongs to an order with parcels still to ship: %s",
                stillShipping.containsAll(payments.openHoldIds()) ? "yes" : "no");
        Map<String, Integer> net = new TreeMap<>();
        for (OrderView order : orders) {
            for (LineView line : order.lines()) {
                net.merge(line.sku(), line.quantity() - line.cancelled() - line.returned(), Integer::sum);
            }
        }
        say("The sales ledger agrees with the orders unit for unit: %s", net.equals(shop.ledger.all()) ? "yes" : net + " vs " + shop.ledger.all());
    }

    private void act(SplittableRandom random, List<String> orderIds) {
        int roll = random.nextInt(100);
        String customer = "c" + random.nextInt(30);
        if (roll < 35) {
            List<CartLine> lines = new ArrayList<>();
            Set<String> chosen = new HashSet<>();
            for (int i = random.nextInt(1, 4); i > 0; i--) {
                String sku = SKUS[random.nextInt(SKUS.length)];
                if (chosen.add(sku)) {
                    lines.add(line(sku, random.nextInt(1, 3)));
                }
            }
            CheckoutResult result = buy(customer, PLACES[random.nextInt(PLACES.length)], lines.toArray(CartLine[]::new));
            orderIds.add(result.orderId());
        } else if (roll < 90 && !orderIds.isEmpty()) {
            OrderView order = shop.orders.order(orderIds.get(random.nextInt(orderIds.size())));
            ShipmentView parcel = order.shipments().get(random.nextInt(order.shipments().size()));
            if (roll < 52) {
                shop.orders.startPicking(parcel.id());
            } else if (roll < 66) {
                shop.orders.ship(parcel.id(), "TRK-" + parcel.id());
            } else if (roll < 74) {
                shop.orders.deliver(parcel.id());
            } else if (roll < 77) {
                missing(parcel.id(), parcel.items().keySet().stream().findFirst().orElse("MUG"), 1);
            } else if (roll < 84) {
                shop.orders.cancel(order.id(), order.lines().get(random.nextInt(order.lines().size())).sku(), 1);
            } else {
                ReturnView opened = shop.orders.requestReturn(order.id(), order.lines().get(random.nextInt(order.lines().size())).sku(), 1, "random");
                shop.orders.receiveReturn(opened.id(), random.nextBoolean());
            }
        } else {
            clock.advance(Duration.ofSeconds(20));
            shop.tick();
        }
    }

    // ---- helpers ----

    private void product(String sku, String title, String price, Object... stock) {
        shop.catalog.add(sku, title, Money.of(price));
        for (int i = 0; i < stock.length; i += 2) {
            shop.inventory.receive(sku, (String) stock[i], (Integer) stock[i + 1]);
        }
    }

    private CartLine line(String sku, int quantity) {
        return new CartLine(sku, quantity, shop.catalog.product(sku).price());
    }

    private CheckoutRequest request(String customer, Location shipTo, CartLine... lines) {
        return new CheckoutRequest("web-" + customer + "-" + keys.incrementAndGet(), customer, List.of(lines), shipTo);
    }

    private CheckoutResult buy(String customer, Location shipTo, CartLine... lines) {
        return shop.checkout.checkout(request(customer, shipTo, lines));
    }

    private void buyWithClaim(ClaimView claim) {
        shop.checkout.checkout(new CheckoutRequest("web-" + claim.customerId() + "-" + keys.incrementAndGet(),
                claim.customerId(), List.of(), BOSTON, claim.id()));
    }

    private OrderView order(CheckoutResult result) {
        return shop.orders.order(result.orderId());
    }

    private OrderView missing(String parcel, String sku, int units) {
        OrderView after = shop.orders.reportMissing(parcel, sku, units);
        writtenOff.merge(sku, units, Integer::sum);
        return after;
    }

    private void ship(String shipmentId) {
        shop.orders.startPicking(shipmentId);
        shop.orders.ship(shipmentId, "TRK-" + shipmentId);
    }

    /** Runs the relay until the outbox is empty: consumers append events of their own. */
    private void publish() {
        while (shop.relay.publishPending() > 0) {
            // keep going
        }
    }

    /** Every order ever placed, found from the published OrderPlaced events. */
    private List<OrderView> allOrders() {
        publish();
        return shop.outbox.published().stream().filter(event -> event.payload() instanceof OrderPlaced)
                .map(OutboxEvent::aggregateId).distinct().map(shop.orders::order).toList();
    }

    /** Per product: on hand + shipped - restocked + written off, which only receiving stock may change. */
    private Map<String, Integer> received() {
        Map<String, Integer> units = new TreeMap<>();
        List<OrderView> orders = allOrders();
        for (String sku : SKUS) {
            int total = writtenOff.getOrDefault(sku, 0);
            for (String warehouse : WAREHOUSES) {
                total += shop.inventory.stock(sku, warehouse).onHand();
            }
            for (OrderView order : orders) {
                total += order.lines().stream().filter(l -> l.sku().equals(sku)).mapToInt(LineView::shipped).sum();
                total -= order.returns().stream().filter(r -> r.sku().equals(sku) && r.restocked()).mapToInt(ReturnView::quantity).sum();
            }
            units.put(sku, total);
        }
        return units;
    }

    private static String parcels(OrderView order) {
        return order.shipments().stream().filter(s -> s.status() != ShipmentStatus.CANCELLED)
                .map(s -> s.id() + " from " + s.warehouseId() + " " + s.items()).collect(Collectors.joining(", "));
    }

    private static List<String> warehouses(List<Allocation> allocations) {
        return allocations.stream().map(Allocation::warehouseId).distinct().sorted().toList();
    }

    private static List<ClaimView> claims(List<Object> outcomes) {
        return outcomes.stream().filter(ClaimView.class::isInstance).map(ClaimView.class::cast).toList();
    }

    /** The refusals among the outcomes, counted by message. */
    private static String refusals(List<Object> outcomes) {
        Map<String, Long> counts = outcomes.stream().filter(Throwable.class::isInstance)
                .collect(Collectors.groupingBy(o -> ((Throwable) o).getMessage(), TreeMap::new, Collectors.counting()));
        return counts.isEmpty() ? "no refusals" : counts.entrySet().stream()
                .map(e -> String.format(Locale.ENGLISH, "%,d told \"%s\"", e.getValue(), e.getKey())).collect(Collectors.joining(", "));
    }

    /** Runs the tasks as nearly at once as threads allow; returns each result, or the exception it threw, in task order. */
    private static List<Object> race(int tasks, IntFunction<Object> task) {
        ExecutorService pool = Executors.newFixedThreadPool(Math.min(tasks, 32));
        CountDownLatch start = new CountDownLatch(1);
        List<Future<Object>> futures = new ArrayList<>();
        for (int i = 0; i < tasks; i++) {
            int index = i;
            futures.add(pool.submit(() -> {
                start.await();
                try {
                    return task.apply(index);
                } catch (RuntimeException refused) {
                    return refused;
                }
            }));
        }
        start.countDown();
        List<Object> outcomes = new ArrayList<>();
        try {
            for (Future<Object> future : futures) {
                outcomes.add(future.get());
            }
        } catch (InterruptedException | ExecutionException e) {
            throw new IllegalStateException(e);
        } finally {
            pool.shutdown();
        }
        return outcomes;
    }

    private void section(String title) {
        System.out.printf("%n== %d. %s ==%n", ++sections, title);
    }

    private static void say(String format, Object... args) {
        System.out.println("  " + String.format(Locale.ENGLISH, format, args));
    }

    private static void refused(String what, Runnable action) {
        try {
            action.run();
            say("%s: allowed", what);
        } catch (RuntimeException e) {
            say("%s: refused, \"%s\"", what, e.getMessage());
        }
    }

    /**
     * A card provider: approves unless told to decline, answers a repeated key with its first answer, keeps each hold
     * with what was captured, released and refunded, and can time out before acting or after acting.
     */
    private static final class DemoPayments implements PaymentGateway {

        private static final class Hold {
            final String customerId;
            final Money amount;
            final List<String> log = new ArrayList<>();
            Money captured = Money.ZERO;
            Money refunded = Money.ZERO;
            boolean voided;
            boolean expired;

            Hold(String customerId, Money amount) {
                this.customerId = customerId;
                this.amount = amount;
            }

            Money open() {
                return voided ? Money.ZERO : amount.minus(captured);
            }
        }

        private final Map<String, Authorization> answers = new HashMap<>();
        private final Map<String, Hold> holds = new LinkedHashMap<>();
        private final Map<String, Capture> captures = new HashMap<>();
        private final Set<String> settledKeys = new HashSet<>();
        private int captureIds;
        private int declines;
        private int timeOuts;
        private boolean afterActing;

        @Override
        public synchronized Authorization authorize(String key, String customerId, Money amount) {
            if (timeOuts > 0 && !afterActing) {
                timeOuts--;
                throw new IllegalStateException("The card provider timed out");
            }
            Authorization answer = answers.get(key);
            if (answer == null) {
                if (declines > 0) {
                    declines--;
                    answer = Authorization.decline("insufficient funds");
                } else {
                    String id = "AUTH-" + (holds.size() + 1);
                    Hold hold = new Hold(customerId, amount);
                    hold.log.add("held " + amount);
                    holds.put(id, hold);
                    answer = Authorization.approve(id);
                }
                answers.put(key, answer);
            }
            if (timeOuts > 0) {
                timeOuts--;
                throw new IllegalStateException("The card provider's answer was lost");
            }
            return answer;
        }

        @Override
        public synchronized Capture capture(String key, String authorizationId, Money amount) {
            Capture known = captures.get(key);
            if (known != null) {
                return known;
            }
            Hold hold = holds.get(authorizationId);
            Capture result;
            if (hold == null || hold.voided) {
                result = Capture.failure("the hold was released");
            } else if (hold.expired) {
                result = Capture.failure("the authorization expired");
            } else if (hold.captured.plus(amount).compareTo(hold.amount) > 0) {
                result = Capture.failure("more than the hold");
            } else {
                hold.captured = hold.captured.plus(amount);
                hold.log.add("captured " + amount);
                result = Capture.success("CAP-" + ++captureIds);
            }
            captures.put(key, result);
            return result;
        }

        @Override
        public synchronized void voidAuthorization(String key, String authorizationId) {
            Hold hold = holds.get(authorizationId);
            if (settledKeys.add(key) && hold != null && !hold.voided) {
                hold.log.add("released " + hold.open());
                hold.voided = true;
            }
        }

        @Override
        public synchronized void refund(String key, String authorizationId, Money amount) {
            if (settledKeys.contains(key)) {
                return;
            }
            Hold hold = holds.get(authorizationId);
            if (hold == null || hold.refunded.plus(amount).compareTo(hold.captured) > 0) {
                throw new IllegalStateException("A refund of " + amount + " is more than was captured on " + authorizationId);
            }
            settledKeys.add(key);
            hold.refunded = hold.refunded.plus(amount);
            hold.log.add("refunded " + amount);
        }

        synchronized void declineNext(int count) {
            declines = count;
        }

        synchronized void timeOutNext(int count, boolean afterActing) {
            this.timeOuts = count;
            this.afterActing = afterActing;
        }

        synchronized void expire(String authorizationId) {
            holds.get(authorizationId).expired = true;
        }

        synchronized int authorizations() {
            return holds.size();
        }

        synchronized List<String> log(String authorizationId) {
            return List.copyOf(holds.get(authorizationId).log);
        }

        synchronized Money openHoldsOf(String customerId) {
            return holds.values().stream().filter(h -> h.customerId.equals(customerId)).map(Hold::open).reduce(Money.ZERO, Money::plus);
        }

        synchronized Set<String> openHoldIds() {
            Set<String> open = new HashSet<>();
            holds.forEach((id, hold) -> {
                if (hold.open().isPositive()) {
                    open.add(id);
                }
            });
            return open;
        }

        synchronized Money captured() {
            return holds.values().stream().map(h -> h.captured).reduce(Money.ZERO, Money::plus);
        }

        synchronized Money refunded() {
            return holds.values().stream().map(h -> h.refunded).reduce(Money.ZERO, Money::plus);
        }
    }

    /** Keeps each customer's emails, in order. */
    private static final class DemoNotifier implements Notifier {

        private final Map<String, List<String>> messages = new ConcurrentHashMap<>();

        @Override
        public void send(String customerId, String message) {
            messages.computeIfAbsent(customerId, c -> new CopyOnWriteArrayList<>()).add(message);
        }

        List<String> all(String customerId) {
            return List.copyOf(messages.getOrDefault(customerId, List.of()));
        }

        String last(String customerId) {
            List<String> all = all(customerId);
            return all.isEmpty() ? "(none)" : all.getLast();
        }
    }

    /** A message bus that can be switched off, as in an outage. */
    private static final class DemoBus implements MessageBus {

        private final MessageBus inner;
        private volatile boolean down;

        DemoBus(MessageBus inner) {
            this.inner = inner;
        }

        @Override
        public void publish(OutboxEvent event) {
            if (down) {
                throw new IllegalStateException("The message bus is unavailable");
            }
            inner.publish(event);
        }
    }

    /** A clock the demo moves by hand, to show what happens minutes or days later. */
    private static final class DemoClock extends Clock {

        private volatile Instant now;

        DemoClock(Instant start) {
            this.now = start;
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
}
