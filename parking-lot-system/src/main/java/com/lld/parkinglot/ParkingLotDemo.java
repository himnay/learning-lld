package com.lld.parkinglot;

import com.lld.parkinglot.exception.ParkingException;
import com.lld.parkinglot.model.ParkingFloor;
import com.lld.parkinglot.model.Receipt;
import com.lld.parkinglot.model.SpotType;
import com.lld.parkinglot.model.Ticket;
import com.lld.parkinglot.model.Vehicle;
import com.lld.parkinglot.model.VehicleType;
import com.lld.parkinglot.observer.DisplayBoard;
import com.lld.parkinglot.payment.GatewayPaymentProcessor;
import com.lld.parkinglot.payment.PaymentMode;
import com.lld.parkinglot.service.EntranceGate;
import com.lld.parkinglot.service.ExitGate;
import com.lld.parkinglot.service.ParkingLot;
import com.lld.parkinglot.strategy.pricing.HourlyPricingStrategy;
import com.lld.parkinglot.strategy.pricing.SurgePricingDecorator;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicInteger;

public final class ParkingLotDemo {

    public static void main(String[] args) throws InterruptedException {
        DemoClock clock = new DemoClock(Instant.parse("2026-01-05T08:00:00Z"));
        List<ParkingFloor> floors = List.of(
                ParkingFloor.of(0, Map.of(SpotType.MOTORCYCLE, 2, SpotType.COMPACT, 4, SpotType.LARGE, 1, SpotType.EV, 1)),
                ParkingFloor.of(1, Map.of(SpotType.MOTORCYCLE, 2, SpotType.COMPACT, 4, SpotType.LARGE, 1)));

        ParkingLot lot = ParkingLot.builder("Downtown")
                .clock(clock)
                .pricingStrategy(new SurgePricingDecorator(HourlyPricingStrategy.standard(),
                        () -> ParkingFloor.occupancyOf(floors)))
                .paymentProcessor(new GatewayPaymentProcessor(PaymentMode.CARD, amount -> true))
                .addFloor(floors.get(0))
                .addFloor(floors.get(1))
                .build();
        DisplayBoard board = new DisplayBoard(floors);
        lot.addListener(board);

        EntranceGate entrance = new EntranceGate("E1", lot);
        ExitGate exit = new ExitGate("X1", lot);

        Ticket car = entrance.issueTicket(new Vehicle("KA-01-AB-1234", VehicleType.CAR));
        Ticket bike = entrance.issueTicket(new Vehicle("KA-02-XY-9", VehicleType.MOTORCYCLE));
        Ticket ev = entrance.issueTicket(new Vehicle("KA-03-EV-7", VehicleType.ELECTRIC_CAR));
        System.out.println("Issued: " + car + ", " + bike + ", " + ev);
        System.out.print(board.render());

        try {
            entrance.issueTicket(new Vehicle("ka-01-ab-1234 ", VehicleType.CAR));
        } catch (ParkingException e) {
            System.out.println("Rejected duplicate entry: " + e.getMessage());
        }

        clock.advance(Duration.ofMinutes(150));
        System.out.println("Quote after 2h30m: " + exit.scan(car.id()));
        Receipt receipt = exit.pay(car.id(), PaymentMode.CARD);
        Receipt retried = exit.pay(car.id(), PaymentMode.CARD);
        System.out.println("Paid " + receipt.amount() + " ref=" + receipt.paymentReference()
                + " | retry returns same receipt: " + (receipt == retried));

        // 40 cars race through 4 entry gates for the remaining bays.
        AtomicInteger parked = new AtomicInteger();
        AtomicInteger rejected = new AtomicInteger();
        try (ExecutorService gates = Executors.newVirtualThreadPerTaskExecutor()) {
            for (int i = 0; i < 40; i++) {
                String plate = "RUSH-" + i;
                gates.submit(() -> {
                    try {
                        lot.park(new Vehicle(plate, VehicleType.CAR));
                        parked.incrementAndGet();
                    } catch (ParkingException e) {
                        rejected.incrementAndGet();
                    }
                });
            }
        }
        System.out.printf("Rush hour: parked=%d rejected=%d occupancy=%.0f%%%n",
                parked.get(), rejected.get(), lot.occupancy() * 100);
        clock.advance(Duration.ofHours(1));
        System.out.println("Surge quote for the bike after 3h30m at high occupancy: " + exit.scan(bike.id()));
        System.out.print(board.render());
    }

    /** Minimal controllable clock so the demo can fast-forward time. */
    private static final class DemoClock extends Clock {
        private volatile Instant now;

        DemoClock(Instant start) {
            this.now = start;
        }

        void advance(Duration duration) {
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
