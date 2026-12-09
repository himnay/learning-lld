package com.lld.ecommerce.support;

import com.lld.ecommerce.Shop;
import com.lld.ecommerce.checkout.CartLine;
import com.lld.ecommerce.checkout.CheckoutRequest;
import com.lld.ecommerce.checkout.CheckoutResult;
import com.lld.ecommerce.checkout.SagaHooks;
import com.lld.ecommerce.checkout.SagaState;
import com.lld.ecommerce.flashsale.FlashSale;
import com.lld.ecommerce.model.Location;
import com.lld.ecommerce.model.Money;
import com.lld.ecommerce.order.OrderView;
import com.lld.ecommerce.order.ShipmentStatus;
import com.lld.ecommerce.order.ShipmentView;

import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.IntFunction;
import java.util.function.UnaryOperator;

/**
 * A small shop for tests. Warehouses in Reno (WEST), Dallas (CENTRAL) and Newark (EAST), and six products:
 * LAMP 24.99 (WEST 5, EAST 5), MUG 9.99 (10 in each), CHAIR 149.00 (CENTRAL 2, EAST 1), CABLE 7.49 (EAST 20),
 * HEADSET 59.00 (WEST 1) and CONSOLE 499.00 (WEST 10, EAST 10). Shipping 5.99 below 35.00.
 */
public final class TestShop {

    public static final Instant START = Instant.parse("2026-12-01T09:00:00Z");
    public static final Location SEATTLE = new Location("Seattle", 47.6062, -122.3321);
    public static final Location BOSTON = new Location("Boston", 42.3601, -71.0589);
    public static final Location AUSTIN = new Location("Austin", 30.2672, -97.7431);
    public static final Location DENVER = new Location("Denver", 39.7392, -104.9903);
    public static final Location CHICAGO = new Location("Chicago", 41.8781, -87.6298);

    public final MutableClock clock = new MutableClock(START);
    public final FakePayments payments = new FakePayments();
    public final RecordingNotifier notifier = new RecordingNotifier();
    public final Shop shop;
    public FlakyBus bus;
    private final AtomicInteger keys = new AtomicInteger();

    public TestShop() {
        this(builder -> builder);
    }

    public TestShop(UnaryOperator<Shop.Builder> configure) {
        shop = configure.apply(Shop.builder(clock, payments, notifier).bus(inner -> bus = new FlakyBus(inner))).build();
        shop.inventory.addWarehouse("WEST", "Reno", new Location("Reno", 39.5296, -119.8138));
        shop.inventory.addWarehouse("CENTRAL", "Dallas", new Location("Dallas", 32.7767, -96.7970));
        shop.inventory.addWarehouse("EAST", "Newark", new Location("Newark", 40.7357, -74.1724));
        product("LAMP", "Desk lamp", "24.99", "WEST", 5, "EAST", 5);
        product("MUG", "Coffee mug", "9.99", "WEST", 10, "CENTRAL", 10, "EAST", 10);
        product("CHAIR", "Office chair", "149.00", "CENTRAL", 2, "EAST", 1);
        product("CABLE", "USB-C cable", "7.49", "EAST", 20);
        product("HEADSET", "Headset", "59.00", "WEST", 1);
        product("CONSOLE", "Game console", "499.00", "WEST", 10, "EAST", 10);
    }

    private void product(String sku, String title, String price, Object... stock) {
        shop.catalog.add(sku, title, Money.of(price));
        for (int i = 0; i < stock.length; i += 2) {
            shop.inventory.receive(sku, (String) stock[i], (Integer) stock[i + 1]);
        }
    }

    /** A cart line at the price the catalog shows now. */
    public CartLine line(String sku, int quantity) {
        return new CartLine(sku, quantity, shop.catalog.product(sku).price());
    }

    public CheckoutRequest request(String customer, Location shipTo, CartLine... lines) {
        return new CheckoutRequest("k-" + keys.incrementAndGet(), customer, List.of(lines), shipTo);
    }

    public CheckoutRequest requestWithClaim(String customer, Location shipTo, String claimId, CartLine... lines) {
        return new CheckoutRequest("k-" + keys.incrementAndGet(), customer, List.of(lines), shipTo, claimId);
    }

    public CheckoutResult buy(String customer, Location shipTo, CartLine... lines) {
        return shop.checkout.checkout(request(customer, shipTo, lines));
    }

    public OrderView order(CheckoutResult result) {
        return shop.orders.order(result.orderId());
    }

    public OrderView placeOrder(String customer, Location shipTo, CartLine... lines) {
        return order(buy(customer, shipTo, lines));
    }

    /** A flash sale of consoles at 299.00, open from now. */
    public FlashSale schedule(String id, int units, int perCustomerLimit, Duration length) {
        FlashSale sale = new FlashSale(id, "CONSOLE", Money.of("299.00"), clock.instant(), clock.instant().plus(length),
                units, perCustomerLimit);
        shop.flashSales.schedule(sale);
        return sale;
    }

    /** Packs and ships a parcel. */
    public void ship(String shipmentId) {
        shop.orders.startPicking(shipmentId);
        shop.orders.ship(shipmentId, "TRK-" + shipmentId);
    }

    /** Ships every waiting parcel of the order and delivers every parcel on its way. */
    public void deliverAll(String orderId) {
        for (ShipmentView shipment : shop.orders.order(orderId).shipments()) {
            if (shipment.status() == ShipmentStatus.PENDING) {
                ship(shipment.id());
            }
            if (shop.orders.order(orderId).shipments().stream().anyMatch(s -> s.id().equals(shipment.id()) && s.status() == ShipmentStatus.SHIPPED)) {
                shop.orders.deliver(shipment.id());
            }
        }
    }

    /** Runs the relay until the outbox is empty (consumers append events of their own). */
    public void publish() {
        while (shop.relay.publishPending() > 0) {
            // keep going
        }
    }

    public void tick() {
        shop.tick();
    }

    public int available(String sku) {
        return shop.inventory.available(sku);
    }

    /** Saga hooks that make the server crash once, right after the saga records {@code state}. */
    public static SagaHooks crashOnce(SagaState state) {
        AtomicBoolean crashed = new AtomicBoolean();
        return (reached, checkoutId) -> {
            if (reached == state && crashed.compareAndSet(false, true)) {
                throw new IllegalStateException("The server crashed");
            }
        };
    }

    /**
     * Runs {@code tasks} tasks as nearly at once as threads allow, and returns each one's result, or the exception it
     * threw, in task order. Fails if they do not finish within a minute (a deadlock).
     */
    public static List<Object> race(int tasks, IntFunction<Object> task) throws InterruptedException {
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
        pool.shutdown();
        if (!pool.awaitTermination(60, TimeUnit.SECONDS)) {
            pool.shutdownNow();
            throw new AssertionError("The race did not finish within a minute");
        }
        List<Object> outcomes = new ArrayList<>();
        for (Future<Object> future : futures) {
            try {
                outcomes.add(future.get());
            } catch (ExecutionException failed) {
                throw new AssertionError(failed.getCause());
            }
        }
        return outcomes;
    }
}
