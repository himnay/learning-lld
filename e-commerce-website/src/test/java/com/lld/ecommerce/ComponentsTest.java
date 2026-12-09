package com.lld.ecommerce;

import com.lld.ecommerce.OutOfStockException.Shortage;
import com.lld.ecommerce.events.DomainEvent;
import com.lld.ecommerce.events.InMemoryBus;
import com.lld.ecommerce.events.Inbox;
import com.lld.ecommerce.events.Outbox;
import com.lld.ecommerce.events.OutboxEvent;
import com.lld.ecommerce.events.OutboxRelay;
import com.lld.ecommerce.flashsale.ShardedCounter;
import com.lld.ecommerce.flashsale.TokenBucket;
import com.lld.ecommerce.inventory.Allocation;
import com.lld.ecommerce.inventory.FewestShipments;
import com.lld.ecommerce.inventory.InventoryService;
import com.lld.ecommerce.inventory.LineRequest;
import com.lld.ecommerce.inventory.NearestFirst;
import com.lld.ecommerce.inventory.ReservationExpiredException;
import com.lld.ecommerce.inventory.ReservationStatus;
import com.lld.ecommerce.inventory.ReservationView;
import com.lld.ecommerce.inventory.StockView;
import com.lld.ecommerce.inventory.Warehouse;
import com.lld.ecommerce.model.Location;
import com.lld.ecommerce.model.Money;
import com.lld.ecommerce.support.FlakyBus;
import com.lld.ecommerce.support.MutableClock;
import com.lld.ecommerce.support.TestShop;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.stream.Stream;

import static com.lld.ecommerce.support.TestShop.AUSTIN;
import static com.lld.ecommerce.support.TestShop.BOSTON;
import static com.lld.ecommerce.support.TestShop.DENVER;
import static com.lld.ecommerce.support.TestShop.SEATTLE;
import static com.lld.ecommerce.support.TestShop.START;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.assertj.core.api.Assertions.catchThrowable;
import static org.assertj.core.api.Assertions.within;

class ComponentsTest {

    private static final Location RENO = new Location("Reno", 39.5296, -119.8138);
    private static final Location DALLAS = new Location("Dallas", 32.7767, -96.7970);
    private static final Location NEWARK = new Location("Newark", 40.7357, -74.1724);
    private static final Warehouse WEST = new Warehouse("WEST", "Reno", RENO);
    private static final Warehouse CENTRAL = new Warehouse("CENTRAL", "Dallas", DALLAS);
    private static final Warehouse EAST = new Warehouse("EAST", "Newark", NEWARK);
    private static final Duration HOLD = Duration.ofMinutes(15);

    @Test
    @DisplayName("Money is exact to the cent, prints with separators, and refuses fractions of a cent")
    void moneyIsExact() {
        // Given
        Money dime = Money.of("0.10");
        Money twentyCents = Money.of("0.20");

        // When
        Money sum = dime.plus(twentyCents);

        // Then
        assertThat(sum).isEqualTo(Money.of("0.30"));
        assertThat(Money.of("24.99").times(3)).isEqualTo(Money.of("74.97"));
        assertThat(Money.of("1234.5")).hasToString("1,234.50");
        assertThat(Money.ZERO.minus(Money.of("5"))).hasToString("-5.00");
        assertThatThrownBy(() -> Money.of("1.005")).isInstanceOf(ArithmeticException.class);
    }

    @Test
    @DisplayName("Distances are great-circle kilometres, the same both ways")
    void distancesAreGreatCircles() {
        // When
        double renoToNewark = RENO.distanceKm(NEWARK);

        // Then
        assertThat(renoToNewark).isCloseTo(3838.2, within(0.5));
        assertThat(NEWARK.distanceKm(RENO)).isCloseTo(renoToNewark, within(1e-9));
        assertThat(RENO.distanceKm(RENO)).isZero();
    }

    @Test
    @DisplayName("Nearest first sends every unit from the closest warehouse that has it, even if that means two parcels")
    void nearestFirstSplitsByDistance() {
        // Given
        Map<String, Map<Warehouse, Integer>> stock = Map.of("LAMP", Map.of(WEST, 5, EAST, 5), "CABLE", Map.of(EAST, 20));
        List<LineRequest> lines = List.of(new LineRequest("LAMP", 1), new LineRequest("CABLE", 1));

        // When
        List<Allocation> split = new NearestFirst().allocate(lines, stock, SEATTLE).orElseThrow();

        // Then
        assertThat(split).containsExactly(new Allocation("LAMP", "WEST", 1), new Allocation("CABLE", "EAST", 1));
    }

    @Test
    @DisplayName("Fewest shipments sends the same order in one parcel, from the one warehouse that has both items")
    void fewestShipmentsPrefersOneParcel() {
        // Given
        Map<String, Map<Warehouse, Integer>> stock = Map.of("LAMP", Map.of(WEST, 5, EAST, 5), "CABLE", Map.of(EAST, 20));
        List<LineRequest> lines = List.of(new LineRequest("LAMP", 1), new LineRequest("CABLE", 1));

        // When
        List<Allocation> split = new FewestShipments().allocate(lines, stock, SEATTLE).orElseThrow();

        // Then
        assertThat(split).containsExactly(new Allocation("LAMP", "EAST", 1), new Allocation("CABLE", "EAST", 1));
    }

    @Test
    @DisplayName("Fewest shipments finds the smallest set of warehouses exactly, where the greedy rule settles for one more")
    void theExactSearchBeatsGreedy() {
        // Given
        Warehouse big = new Warehouse("BIG", "Big", DALLAS);
        Warehouse left = new Warehouse("LEFT", "Left", RENO);
        Warehouse right = new Warehouse("RIGHT", "Right", NEWARK);
        Map<String, Map<Warehouse, Integer>> stock = Map.of(
                "A", Map.of(big, 1, left, 1), "B", Map.of(big, 1, right, 1), "C", Map.of(big, 1, left, 1),
                "D", Map.of(big, 1, right, 1), "E", Map.of(left, 1), "F", Map.of(right, 1));
        List<LineRequest> lines = Stream.of("A", "B", "C", "D", "E", "F").map(sku -> new LineRequest(sku, 1)).toList();

        // When
        List<Allocation> exact = new FewestShipments().allocate(lines, stock, DENVER).orElseThrow();
        List<Allocation> greedy = new FewestShipments(0).allocate(lines, stock, DENVER).orElseThrow();

        // Then
        assertThat(exact).extracting(Allocation::warehouseId).containsOnly("LEFT", "RIGHT");
        assertThat(greedy).extracting(Allocation::warehouseId).containsOnly("BIG", "LEFT", "RIGHT");
    }

    @Test
    @DisplayName("Three chairs split over the two warehouses that have them, and four cannot be had at all")
    void linesSplitOnlyWhenTheyMust() {
        // Given
        Map<String, Map<Warehouse, Integer>> stock = Map.of("CHAIR", Map.of(CENTRAL, 2, EAST, 1));

        // When
        List<Allocation> three = new FewestShipments().allocate(List.of(new LineRequest("CHAIR", 3)), stock, AUSTIN).orElseThrow();
        Optional<List<Allocation>> fourNearest = new NearestFirst().allocate(List.of(new LineRequest("CHAIR", 4)), stock, AUSTIN);
        Optional<List<Allocation>> fourFewest = new FewestShipments().allocate(List.of(new LineRequest("CHAIR", 4)), stock, AUSTIN);

        // Then
        assertThat(three).containsExactly(new Allocation("CHAIR", "CENTRAL", 2), new Allocation("CHAIR", "EAST", 1));
        assertThat(fourNearest).isEmpty();
        assertThat(fourFewest).isEmpty();
    }

    @Test
    @DisplayName("A reservation of several products is all or nothing, and its refusal names every short product")
    void reservationsAreAllOrNothing() {
        // Given
        InventoryService inventory = new InventoryService(new MutableClock(START), new FewestShipments());
        inventory.addWarehouse("EAST", "Newark", NEWARK);
        inventory.receive("LAMP", "EAST", 5);
        inventory.receive("CABLE", "EAST", 20);
        List<LineRequest> lines = List.of(new LineRequest("LAMP", 6), new LineRequest("CABLE", 2), new LineRequest("HEADSET", 1));

        // When
        Throwable refused = catchThrowable(() -> inventory.reserve("r1", lines, BOSTON, HOLD, null));

        // Then
        assertThat(refused).isInstanceOf(OutOfStockException.class)
                .hasMessage("Not enough stock: LAMP (6 wanted, 5 left), HEADSET (1 wanted, 0 left)");
        assertThat(((OutOfStockException) refused).shortages()).extracting(Shortage::sku).containsExactly("LAMP", "HEADSET");
        assertThat(inventory.available("CABLE")).isEqualTo(20);
        assertThat(inventory.findReservation("r1")).isEmpty();
    }

    @Test
    @DisplayName("A hold lasts until the sweeper reclaims it; a reclaimed hold cannot be committed, but can be taken again")
    void holdsExpireLazily() {
        // Given
        MutableClock clock = new MutableClock(START);
        InventoryService inventory = new InventoryService(clock, new FewestShipments());
        inventory.addWarehouse("EAST", "Newark", NEWARK);
        inventory.receive("LAMP", "EAST", 5);
        inventory.reserve("r1", List.of(new LineRequest("LAMP", 3)), BOSTON, HOLD, null);
        clock.advance(Duration.ofMinutes(16));

        // When
        ReservationStatus beforeSweep = inventory.reservation("r1").status();
        int expired = inventory.expireReservations();
        int availableAfterSweep = inventory.available("LAMP");
        Throwable late = catchThrowable(() -> inventory.commit("r1"));
        inventory.renew("r1", HOLD);
        ReservationView committed = inventory.commit("r1");
        inventory.ship("r1", "LAMP", "EAST", 3);

        // Then
        assertThat(beforeSweep).isEqualTo(ReservationStatus.ACTIVE);
        assertThat(expired).isEqualTo(1);
        assertThat(availableAfterSweep).isEqualTo(5);
        assertThat(late).isInstanceOf(ReservationExpiredException.class);
        assertThat(committed.status()).isEqualTo(ReservationStatus.COMMITTED);
        assertThat(committed.expiresAt()).isNull();
        assertThat(inventory.stock("LAMP", "EAST")).isEqualTo(new StockView("LAMP", "EAST", 2, 0));
        assertThat(inventory.check()).isEmpty();
    }

    @Test
    @DisplayName("A pool sets units aside: ordinary reservations cannot touch them until the pool gives them back")
    void poolsSetStockAside() {
        // Given
        InventoryService inventory = new InventoryService(new MutableClock(START), new FewestShipments());
        inventory.addWarehouse("WEST", "Reno", RENO);
        inventory.addWarehouse("EAST", "Newark", NEWARK);
        inventory.receive("CONSOLE", "WEST", 10);
        inventory.receive("CONSOLE", "EAST", 10);
        inventory.reservePool("sale-1", "CONSOLE", 15);

        // When
        Throwable tooMany = catchThrowable(() -> inventory.reserve("r1", List.of(new LineRequest("CONSOLE", 6)), BOSTON, HOLD, null));
        inventory.releaseFromPool("sale-1", 10);

        // Then
        assertThat(tooMany).isInstanceOf(OutOfStockException.class).hasMessage("Not enough stock: CONSOLE (6 wanted, 5 left)");
        assertThat(inventory.available("CONSOLE")).isEqualTo(15);
        assertThat(inventory.poolUnits("sale-1")).isEqualTo(5);
        assertThat(inventory.check()).isEmpty();
    }

    @Test
    @DisplayName("A sharded counter hands out exactly its units to many threads at once, and never goes below zero")
    void aShardedCounterNeverOversells() throws Exception {
        // Given
        ShardedCounter counter = new ShardedCounter(100, 8);
        AtomicInteger taken = new AtomicInteger();

        // When
        TestShop.race(16, worker -> {
            for (int i = 0; i < 50; i++) {
                if (counter.tryTake(worker + i) >= 0) {
                    taken.incrementAndGet();
                }
            }
            return null;
        });
        boolean emptyAfterRace = counter.isEmpty();
        counter.giveBack(3);
        int drained = counter.drain();

        // Then
        assertThat(taken).hasValue(100);
        assertThat(emptyAfterRace).isTrue();
        assertThat(drained).isEqualTo(1);
        assertThat(counter.total()).isZero();
        assertThat(counter.tryTake(0)).isEqualTo(-1);
    }

    @Test
    @DisplayName("A token bucket allows a burst, then one attempt per refill period, and never banks more than its capacity")
    void aTokenBucketLimitsBursts() {
        // Given
        Instant start = START;
        TokenBucket bucket = new TokenBucket(3, Duration.ofSeconds(1), start);

        // When
        List<Boolean> burst = Stream.generate(() -> bucket.tryTake(start)).limit(4).toList();
        boolean afterOneSecond = bucket.tryTake(start.plusSeconds(1));
        boolean againAtOnce = bucket.tryTake(start.plusSeconds(1));
        List<Boolean> afterAMinute = Stream.generate(() -> bucket.tryTake(start.plusSeconds(61))).limit(4).toList();

        // Then
        assertThat(burst).containsExactly(true, true, true, false);
        assertThat(afterOneSecond).isTrue();
        assertThat(againAtOnce).isFalse();
        assertThat(afterAMinute).containsExactly(true, true, true, false);
    }

    @Test
    @DisplayName("When the bus refuses an event, that order's later events wait for it, while other orders carry on")
    void theRelayKeepsEachAggregateInOrder() {
        // Given
        Outbox outbox = new Outbox(new MutableClock(START));
        List<String> received = new ArrayList<>();
        InMemoryBus bus = new InMemoryBus();
        bus.subscribe(event -> received.add(event.aggregateId() + " v" + event.version()));
        FlakyBus flaky = new FlakyBus(bus);
        OutboxRelay relay = new OutboxRelay(outbox, flaky, event -> {
        });
        outbox.append("A", 1, delivered("A"));
        outbox.append("B", 1, delivered("B"));
        outbox.append("A", 2, delivered("A"));
        outbox.append("B", 2, delivered("B"));
        flaky.failNext(1);

        // When
        int first = relay.publishPending();
        int second = relay.publishPending();

        // Then
        assertThat(first).isEqualTo(2);
        assertThat(second).isEqualTo(2);
        assertThat(received).containsExactly("B v1", "B v2", "A v1", "A v2");
        assertThat(outbox.pending()).isEmpty();
    }

    @Test
    @DisplayName("An inbox passes each event on once, drops copies, and refuses an event that jumps ahead of its predecessor")
    void theInboxDropsCopiesAndRefusesGaps() {
        // Given
        List<Long> handled = new ArrayList<>();
        Inbox inbox = new Inbox("test", event -> handled.add(event.version()));
        OutboxEvent v1 = new OutboxEvent(1, "A", 1, delivered("A"), START);
        OutboxEvent v2 = new OutboxEvent(2, "A", 2, delivered("A"), START);

        // When
        Throwable early = catchThrowable(() -> inbox.handle(v2));
        inbox.handle(v1);
        inbox.handle(v1);
        inbox.handle(v2);

        // Then
        assertThat(early).isInstanceOf(IllegalStateException.class).hasMessageContaining("before version 1");
        assertThat(handled).containsExactly(1L, 2L);
        assertThat(inbox.duplicatesIgnored()).isEqualTo(1);
    }

    @Test
    @DisplayName("A relay that dies after publishing but before marking sends the event again, and the inbox drops the copy")
    void aRelayCrashMeansAtLeastOnce() {
        // Given
        Outbox outbox = new Outbox(new MutableClock(START));
        List<String> handled = new ArrayList<>();
        Inbox inbox = new Inbox("test", event -> handled.add(event.toString()));
        InMemoryBus bus = new InMemoryBus();
        bus.subscribe(inbox);
        AtomicBoolean crashed = new AtomicBoolean();
        OutboxRelay relay = new OutboxRelay(outbox, bus, event -> {
            if (crashed.compareAndSet(false, true)) {
                throw new IllegalStateException("The relay died");
            }
        });
        outbox.append("A", 1, delivered("A"));

        // When
        Throwable crash = catchThrowable(relay::publishPending);
        int republished = relay.publishPending();

        // Then
        assertThat(crash).hasMessage("The relay died");
        assertThat(republished).isEqualTo(1);
        assertThat(handled).containsExactly("#1 ShipmentDelivered A v1");
        assertThat(inbox.duplicatesIgnored()).isEqualTo(1);
    }

    private static DomainEvent delivered(String orderId) {
        return new DomainEvent.ShipmentDelivered(orderId, "ann", orderId + "-S1");
    }
}
