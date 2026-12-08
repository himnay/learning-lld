package com.lld.parkinglot;

import com.lld.parkinglot.exception.ParkingFullException;
import com.lld.parkinglot.exception.PaymentFailedException;
import com.lld.parkinglot.exception.VehicleAlreadyParkedException;
import com.lld.parkinglot.model.ParkingFloor;
import com.lld.parkinglot.model.Receipt;
import com.lld.parkinglot.model.SpotType;
import com.lld.parkinglot.model.Ticket;
import com.lld.parkinglot.model.TicketStatus;
import com.lld.parkinglot.model.Vehicle;
import com.lld.parkinglot.model.VehicleType;
import com.lld.parkinglot.observer.DisplayBoard;
import com.lld.parkinglot.payment.GatewayPaymentProcessor;
import com.lld.parkinglot.payment.PaymentMode;
import com.lld.parkinglot.service.ParkingLot;
import com.lld.parkinglot.strategy.allocation.LeastOccupiedFloorStrategy;
import com.lld.parkinglot.support.MutableClock;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.math.BigDecimal;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class ParkingLotTest {

    private MutableClock clock;
    private GatewayPaymentProcessor card;

    @BeforeEach
    void setUp() {
        clock = new MutableClock(Instant.parse("2026-03-01T09:00:00Z"));
        card = new GatewayPaymentProcessor(PaymentMode.CARD, amount -> true);
    }

    private ParkingLot.Builder lotWith(Map<SpotType, Integer> layout) {
        return ParkingLot.builder("test").clock(clock).paymentProcessor(card).addFloor(ParkingFloor.of(0, layout));
    }

    @Test
    @DisplayName("Motorcycle takes smallest fitting spot first")
    void motorcycleTakesSmallestFittingSpotFirst() {
        ParkingLot lot = lotWith(Map.of(SpotType.MOTORCYCLE, 1, SpotType.COMPACT, 1, SpotType.LARGE, 1)).build();

        Ticket first = lot.park(new Vehicle("M-1", VehicleType.MOTORCYCLE));
        Ticket second = lot.park(new Vehicle("M-2", VehicleType.MOTORCYCLE));

        assertThat(first.spot().type()).isEqualTo(SpotType.MOTORCYCLE);
        assertThat(second.spot().type()).isEqualTo(SpotType.COMPACT);
    }

    @Test
    @DisplayName("Truck is rejected when no large spot is free")
    void truckIsRejectedWhenNoLargeSpotIsFree() {
        ParkingLot lot = lotWith(Map.of(SpotType.COMPACT, 3, SpotType.LARGE, 1)).build();
        lot.park(new Vehicle("T-1", VehicleType.TRUCK));

        assertThatThrownBy(() -> lot.park(new Vehicle("T-2", VehicleType.TRUCK)))
                .isInstanceOf(ParkingFullException.class);
    }

    @Test
    @DisplayName("Same vehicle cannot enter twice")
    void sameVehicleCannotEnterTwice() {
        ParkingLot lot = lotWith(Map.of(SpotType.COMPACT, 2)).build();
        lot.park(new Vehicle("KA-01", VehicleType.CAR));

        assertThatThrownBy(() -> lot.park(new Vehicle(" ka-01 ", VehicleType.CAR)))
                .isInstanceOf(VehicleAlreadyParkedException.class);
        assertThat(lot.floors().get(0).available(SpotType.COMPACT)).isEqualTo(1);
    }

    @Test
    @DisplayName("Checkout charges per started hour and is idempotent")
    void checkoutChargesPerStartedHourAndIsIdempotent() {
        ParkingLot lot = lotWith(Map.of(SpotType.COMPACT, 1)).build();
        Ticket ticket = lot.park(new Vehicle("KA-01", VehicleType.CAR));
        clock.advance(Duration.ofMinutes(150));

        assertThat(lot.quote(ticket.id())).isEqualByComparingTo("60.00");
        Receipt first = lot.checkout(ticket.id(), PaymentMode.CARD);
        Receipt retry = lot.checkout(ticket.id(), PaymentMode.CARD);

        assertThat(retry).isSameAs(first);
        assertThat(card.chargeCount()).isEqualTo(1);
        assertThat(ticket.status()).isEqualTo(TicketStatus.PAID);
        assertThat(lot.floors().get(0).available(SpotType.COMPACT)).isEqualTo(1);
        assertThat(lot.park(new Vehicle("KA-01", VehicleType.CAR))).isNotNull(); // can come back later
    }

    @Test
    @DisplayName("Declined payment keeps ticket active so driver can retry")
    void declinedPaymentKeepsTicketActiveSoDriverCanRetry() {
        GatewayPaymentProcessor declining = new GatewayPaymentProcessor(PaymentMode.CARD, amount -> false);
        ParkingLot lot = ParkingLot.builder("test").clock(clock).paymentProcessor(declining)
                .addFloor(ParkingFloor.of(0, Map.of(SpotType.COMPACT, 1))).build();
        Ticket ticket = lot.park(new Vehicle("KA-01", VehicleType.CAR));
        clock.advance(Duration.ofHours(2));

        assertThatThrownBy(() -> lot.checkout(ticket.id(), PaymentMode.CARD))
                .isInstanceOf(PaymentFailedException.class);
        assertThat(ticket.status()).isEqualTo(TicketStatus.ACTIVE);

        Receipt receipt = lot.checkout(ticket.id(), PaymentMode.CASH);
        assertThat(receipt.paymentMode()).isEqualTo(PaymentMode.CASH);
        assertThat(receipt.amount()).isEqualByComparingTo("40.00");
    }

    @Test
    @DisplayName("Lost ticket pays at least the flat penalty")
    void lostTicketPaysAtLeastTheFlatPenalty() {
        ParkingLot lot = lotWith(Map.of(SpotType.COMPACT, 1)).build();
        lot.park(new Vehicle("KA-01", VehicleType.CAR));
        clock.advance(Duration.ofHours(1));

        Receipt receipt = lot.checkoutLostTicket("ka-01", PaymentMode.CARD);

        assertThat(receipt.amount()).isEqualByComparingTo("500.00");
        assertThat(lot.activeTicketCount()).isZero();
    }

    @Test
    @DisplayName("Display board follows park and exit events")
    void displayBoardFollowsParkAndExitEvents() {
        ParkingLot lot = lotWith(Map.of(SpotType.COMPACT, 2)).build();
        DisplayBoard board = new DisplayBoard(lot.floors());
        lot.addListener(board);

        Ticket ticket = lot.park(new Vehicle("KA-01", VehicleType.CAR));
        assertThat(board.freeSpots(0, SpotType.COMPACT)).isEqualTo(1);

        lot.checkout(ticket.id(), PaymentMode.CASH);
        assertThat(board.freeSpots(0, SpotType.COMPACT)).isEqualTo(2);
    }

    @Test
    @DisplayName("Least occupied floor strategy spreads load across floors")
    void leastOccupiedFloorStrategySpreadsLoadAcrossFloors() {
        ParkingLot lot = ParkingLot.builder("test").clock(clock)
                .allocationStrategy(new LeastOccupiedFloorStrategy())
                .addFloor(ParkingFloor.of(0, Map.of(SpotType.COMPACT, 2)))
                .addFloor(ParkingFloor.of(1, Map.of(SpotType.COMPACT, 2)))
                .build();

        Ticket a = lot.park(new Vehicle("A", VehicleType.CAR));
        Ticket b = lot.park(new Vehicle("B", VehicleType.CAR));

        assertThat(a.spot().floor()).isNotEqualTo(b.spot().floor());
    }

    @Test
    @DisplayName("Tariff change only affects cars that enter after it")
    void tariffChangeOnlyAffectsCarsThatEnterAfterIt() {
        ParkingLot lot = lotWith(Map.of(SpotType.COMPACT, 2)).build();
        Ticket early = lot.park(new Vehicle("EARLY", VehicleType.CAR));
        lot.updatePricingStrategy((type, entry, exit) -> new BigDecimal("999.00"));
        Ticket late = lot.park(new Vehicle("LATE", VehicleType.CAR));
        clock.advance(Duration.ofHours(2));

        assertThat(lot.checkout(early.id(), PaymentMode.CASH).amount()).isEqualByComparingTo("40.00");
        assertThat(lot.checkout(late.id(), PaymentMode.CASH).amount()).isEqualByComparingTo("999.00");
    }

    @Test
    @DisplayName("Out of service spot is skipped until repaired")
    void outOfServiceSpotIsSkippedUntilRepaired() {
        ParkingLot lot = lotWith(Map.of(SpotType.COMPACT, 2)).build();
        DisplayBoard board = new DisplayBoard(lot.floors());
        lot.addListener(board);
        Ticket occupying = lot.park(new Vehicle("A", VehicleType.CAR)); // takes F0-C1

        lot.markSpotOutOfService(0, "F0-C2");                          // free bay -> blocked now
        assertThatThrownBy(() -> lot.park(new Vehicle("B", VehicleType.CAR)))
                .isInstanceOf(ParkingFullException.class);

        lot.markSpotOutOfService(0, "F0-C1");                          // occupied bay -> blocked on exit
        lot.checkout(occupying.id(), PaymentMode.CASH);
        assertThat(lot.floors().get(0).available(SpotType.COMPACT)).isZero();
        assertThat(board.freeSpots(0, SpotType.COMPACT)).isZero();

        lot.returnSpotToService(0, "F0-C2");
        assertThat(lot.park(new Vehicle("B", VehicleType.CAR)).spot().id()).isEqualTo("F0-C2");
        assertThat(board.freeSpots(0, SpotType.COMPACT)).isZero();
    }

    @Test
    @DisplayName("Concurrent entries never share a spot")
    void concurrentEntriesNeverShareASpot() throws Exception {
        ParkingLot lot = lotWith(Map.of(SpotType.COMPACT, 25, SpotType.LARGE, 25)).build();
        int attempts = 200;
        CountDownLatch startGun = new CountDownLatch(1);
        List<Future<Ticket>> futures = new ArrayList<>();

        try (ExecutorService pool = Executors.newVirtualThreadPerTaskExecutor()) {
            for (int i = 0; i < attempts; i++) {
                String plate = "CAR-" + i;
                futures.add(pool.submit(() -> {
                    startGun.await();
                    try {
                        return lot.park(new Vehicle(plate, VehicleType.CAR));
                    } catch (ParkingFullException e) {
                        return null;
                    }
                }));
            }
            startGun.countDown();
        }

        List<Ticket> issued = new ArrayList<>();
        for (Future<Ticket> f : futures) {
            issued.add(f.get());
        }
        List<Ticket> winners = issued.stream().filter(Objects::nonNull).toList();
        assertThat(winners).hasSize(50);
        assertThat(winners.stream().map(t -> t.spot().id()).distinct()).hasSize(50);
        assertThat(lot.floors().get(0).totalAvailable()).isZero();
    }
}
