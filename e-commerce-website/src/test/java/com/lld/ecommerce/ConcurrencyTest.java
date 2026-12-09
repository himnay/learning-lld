package com.lld.ecommerce;

import com.lld.ecommerce.checkout.CartLine;
import com.lld.ecommerce.checkout.CheckoutRequest;
import com.lld.ecommerce.checkout.CheckoutResult;
import com.lld.ecommerce.checkout.CheckoutStatus;
import com.lld.ecommerce.flashsale.ClaimView;
import com.lld.ecommerce.model.Location;
import com.lld.ecommerce.model.Money;
import com.lld.ecommerce.order.LineView;
import com.lld.ecommerce.order.OrderView;
import com.lld.ecommerce.order.ReturnView;
import com.lld.ecommerce.order.ShipmentStatus;
import com.lld.ecommerce.order.ShipmentView;
import com.lld.ecommerce.support.TestShop;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.time.Duration;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.SplittableRandom;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.atomic.AtomicInteger;

import static com.lld.ecommerce.support.TestShop.AUSTIN;
import static com.lld.ecommerce.support.TestShop.BOSTON;
import static com.lld.ecommerce.support.TestShop.CHICAGO;
import static com.lld.ecommerce.support.TestShop.DENVER;
import static com.lld.ecommerce.support.TestShop.SEATTLE;
import static org.assertj.core.api.Assertions.assertThat;

class ConcurrencyTest {

    private static final String[] SKUS = {"LAMP", "MUG", "CHAIR", "CABLE", "HEADSET", "CONSOLE"};
    private static final String[] WAREHOUSES = {"WEST", "CENTRAL", "EAST"};
    private static final Location[] PLACES = {SEATTLE, BOSTON, AUSTIN, DENVER, CHICAGO};

    @Test
    @DisplayName("Eight threads buying, claiming, packing, losing, shipping, cancelling, returning and sweeping at random keep every book balanced")
    void randomShoppingKeepsTheBooksBalanced() throws Exception {
        // Given
        TestShop t = new TestShop();
        t.shop.inventory.receive("MUG", "CENTRAL", 60);
        t.shop.inventory.receive("LAMP", "WEST", 20);
        t.shop.inventory.receive("CABLE", "EAST", 40);
        t.shop.inventory.receive("CHAIR", "WEST", 6);
        t.schedule("drop", 10, 1, Duration.ofHours(2));
        Map<String, Integer> received = new LinkedHashMap<>();
        for (String sku : SKUS) {
            received.put(sku, onHand(t, sku));
        }
        List<String> orderIds = new CopyOnWriteArrayList<>();
        AtomicInteger placed = new AtomicInteger();
        Map<String, Integer> writtenOff = new ConcurrentHashMap<>();

        // When
        List<Object> outcomes = TestShop.race(8, worker -> {
            SplittableRandom random = new SplittableRandom(2026 + worker);
            for (int step = 0; step < 150; step++) {
                try {
                    act(t, random, orderIds, placed, writtenOff);
                } catch (CommerceException refused) {
                    // refusals (sold out, too late to cancel, ...) are part of shopping
                }
            }
            return null;
        });
        t.clock.advance(Duration.ofHours(3));
        t.tick();
        t.tick();
        t.publish();

        // Then
        assertThat(outcomes).as("workers that stopped on an unexpected exception").containsOnlyNulls();
        assertThat(t.shop.check()).isEmpty();
        assertThat(placed.get()).isGreaterThan(40);
        List<OrderView> orders = orderIds.stream().map(t.shop.orders::order).toList();
        for (String sku : SKUS) {
            int shipped = 0;
            int restocked = 0;
            int net = 0;
            for (OrderView order : orders) {
                for (LineView line : order.lines()) {
                    if (line.sku().equals(sku)) {
                        shipped += line.shipped();
                        net += line.quantity() - line.cancelled() - line.returned();
                    }
                }
                restocked += order.returns().stream().filter(r -> r.sku().equals(sku) && r.restocked()).mapToInt(ReturnView::quantity).sum();
            }
            assertThat(onHand(t, sku)).as("units of %s on the shelves", sku)
                    .isEqualTo(received.get(sku) - shipped - writtenOff.getOrDefault(sku, 0) + restocked);
            assertThat(t.shop.ledger.unitsSold(sku)).as("net units of %s in the ledger", sku).isEqualTo(net);
        }
        assertThat(t.payments.captured()).isEqualTo(orders.stream().map(OrderView::captured).reduce(Money.ZERO, Money::plus));
        assertThat(t.payments.refunded()).isEqualTo(orders.stream().map(OrderView::refunded).reduce(Money.ZERO, Money::plus));
        Set<String> stillShipping = new HashSet<>();
        orders.stream().filter(o -> o.shipments().stream().anyMatch(s -> s.status() == ShipmentStatus.PENDING || s.status() == ShipmentStatus.PICKING))
                .forEach(o -> stillShipping.add(o.authorizationId()));
        assertThat(t.payments.openHoldIds()).isSubsetOf(stillShipping);
    }

    private static void act(TestShop t, SplittableRandom random, List<String> orderIds, AtomicInteger placed,
                            Map<String, Integer> writtenOff) {
        int roll = random.nextInt(100);
        String customer = "c" + random.nextInt(30);
        Location place = PLACES[random.nextInt(PLACES.length)];
        if (roll < 35) {
            List<CartLine> lines = new ArrayList<>();
            Set<String> chosen = new HashSet<>();
            for (int i = random.nextInt(1, 4); i > 0; i--) {
                String sku = SKUS[random.nextInt(SKUS.length)];
                if (chosen.add(sku)) {
                    lines.add(t.line(sku, random.nextInt(1, 3)));
                }
            }
            if (random.nextInt(10) == 0) {
                t.payments.declineNext(1);
            }
            record(t.shop.checkout.checkout(t.request(customer, place, lines.toArray(CartLine[]::new))), orderIds, placed);
        } else if (roll < 42) {
            ClaimView claim = t.shop.flashSales.claim("drop", customer);
            if (random.nextBoolean()) {
                CheckoutRequest request = t.requestWithClaim(customer, place, claim.id());
                record(t.shop.checkout.checkout(request), orderIds, placed);
            }
        } else if (roll < 88 && !orderIds.isEmpty()) {
            OrderView order = t.shop.orders.order(orderIds.get(random.nextInt(orderIds.size())));
            ShipmentView parcel = order.shipments().get(random.nextInt(order.shipments().size()));
            if (roll < 57) {
                t.shop.orders.startPicking(parcel.id());
            } else if (roll < 70) {
                t.shop.orders.ship(parcel.id(), "TRK-" + parcel.id());
            } else if (roll < 76) {
                t.shop.orders.deliver(parcel.id());
            } else if (roll < 78) {
                String sku = parcel.items().keySet().stream().findFirst().orElse("MUG");
                t.shop.orders.reportMissing(parcel.id(), sku, 1);
                writtenOff.merge(sku, 1, Integer::sum);
            } else {
                t.shop.orders.cancel(order.id(), order.lines().get(random.nextInt(order.lines().size())).sku(), 1);
            }
        } else if (roll < 94 && !orderIds.isEmpty()) {
            OrderView order = t.shop.orders.order(orderIds.get(random.nextInt(orderIds.size())));
            String sku = order.lines().get(random.nextInt(order.lines().size())).sku();
            ReturnView opened = t.shop.orders.requestReturn(order.id(), sku, 1, "random");
            t.shop.orders.receiveReturn(opened.id(), random.nextBoolean());
        } else {
            t.clock.advance(Duration.ofSeconds(20));
            t.tick();
        }
    }

    private static void record(CheckoutResult result, List<String> orderIds, AtomicInteger placed) {
        if (result.status() == CheckoutStatus.CONFIRMED) {
            orderIds.add(result.orderId());
            placed.incrementAndGet();
        }
    }

    private static int onHand(TestShop t, String sku) {
        int units = 0;
        for (String warehouse : WAREHOUSES) {
            units += t.shop.inventory.stock(sku, warehouse).onHand();
        }
        return units;
    }
}
