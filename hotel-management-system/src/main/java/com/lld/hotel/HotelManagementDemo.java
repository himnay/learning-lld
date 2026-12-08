package com.lld.hotel;

import com.lld.hotel.booking.AuditReport;
import com.lld.hotel.booking.Booking;
import com.lld.hotel.booking.Cancellation;
import com.lld.hotel.booking.CheckInResult;
import com.lld.hotel.booking.Folio;
import com.lld.hotel.booking.HoldRequest;
import com.lld.hotel.booking.HotelService;
import com.lld.hotel.booking.HotelSettings;
import com.lld.hotel.booking.Notifier;
import com.lld.hotel.booking.Offer;
import com.lld.hotel.booking.Receipt;
import com.lld.hotel.booking.RoomAssigner;
import com.lld.hotel.model.DateRange;
import com.lld.hotel.model.Feature;
import com.lld.hotel.model.Guest;
import com.lld.hotel.model.Money;
import com.lld.hotel.model.RoomType;
import com.lld.hotel.payment.SimulatedPaymentGateway;
import com.lld.hotel.pricing.LongStayRule;
import com.lld.hotel.pricing.OccupancyRule;
import com.lld.hotel.pricing.PricingEngine;
import com.lld.hotel.pricing.Quote;
import com.lld.hotel.pricing.RatePlan;
import com.lld.hotel.pricing.SeasonRule;
import com.lld.hotel.pricing.WeekendRule;

import java.time.Clock;
import java.time.DayOfWeek;
import java.time.Instant;
import java.time.LocalDate;
import java.time.MonthDay;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.stream.Collectors;

/** Two days at a small seaside hotel, from the first search to an early departure. */
public final class HotelManagementDemo {

    private static final ZoneId LISBON = ZoneId.of("Europe/Lisbon");

    private HotelManagementDemo() {
    }

    public static void main(String[] args) throws Exception {
        DemoClock clock = new DemoClock("2026-03-02T09:00:00Z"); // Monday; Lisbon is on UTC in March
        SimulatedPaymentGateway payments = new SimulatedPaymentGateway();
        DemoNotifier notifier = new DemoNotifier();
        PricingEngine pricing = new PricingEngine(List.of(
                new SeasonRule(MonthDay.of(7, 1), MonthDay.of(8, 31), 30),
                new WeekendRule(Set.of(DayOfWeek.FRIDAY, DayOfWeek.SATURDAY), 20),
                new OccupancyRule(List.of(new OccupancyRule.Step(50, 10), new OccupancyRule.Step(80, 25))),
                new LongStayRule(7, 10)), 10);
        HotelService hotel = new HotelService(HotelSettings.defaults("Harbourlight Hotel", LISBON), clock, pricing,
                payments, notifier, RoomAssigner.preferencesFirst());
        hotel.addRoomType(new RoomType("DBL", "Double", 2, Money.of("100.00"), 1), 34);
        hotel.addRoomType(new RoomType("ACC", "Accessible Double", 2, Money.of("100.00"), 1), 0);
        hotel.addRoomType(new RoomType("STE", "Suite", 4, Money.of("250.00"), 2), 0);
        hotel.addRoom("101", 1, "DBL", Feature.QUIET);
        hotel.addRoom("102", 1, "DBL", Feature.SEA_VIEW);
        hotel.addRoom("103", 1, "DBL");
        hotel.addRoom("104", 1, "ACC");
        hotel.addRoom("201", 2, "STE", Feature.SEA_VIEW, Feature.BATHTUB);

        Guest mira = new Guest("G1", "Mira");
        Guest tomas = new Guest("G2", "Tomas");
        Guest pia = new Guest("G3", "Pia");
        Guest ola = new Guest("G4", "Ola");
        Guest noor = new Guest("G5", "Noor");
        Guest ivo = new Guest("G6", "Ivo");
        Guest ana = new Guest("G7", "Ana");
        Guest sam = new Guest("G8", "Sam");
        Guest kai = new Guest("G9", "Kai");
        Guest lena = new Guest("G10", "Lena");
        Guest raj = new Guest("G11", "Raj");
        DateRange thursdayToSaturday = DateRange.of("2026-03-05", "2026-03-07");
        DateRange weekend = DateRange.of("2026-03-06", "2026-03-08");
        DateRange monday = DateRange.of("2026-03-02", "2026-03-03");
        DateRange mondayToWednesday = DateRange.of("2026-03-02", "2026-03-04");
        DateRange tuesday = DateRange.of("2026-03-03", "2026-03-04");

        section("1. Monday 09:00 - search " + thursdayToSaturday + " for 2 guests");
        List<Offer> offers = hotel.search(thursdayToSaturday, 2, 1);
        for (Offer offer : offers) {
            System.out.printf("   %-18s %d left   %s%n", offer.type().name(), offer.roomsLeft(), offer.prices().stream()
                    .map(quote -> quote.plan().label() + " " + quote.total()).collect(Collectors.joining(" | ")));
        }
        Quote flexibleDouble = offers.stream().filter(offer -> offer.type().code().equals("DBL")).findFirst()
                .orElseThrow().prices().stream().filter(quote -> quote.plan() == RatePlan.FLEXIBLE).findFirst().orElseThrow();
        System.out.println("   Double, flexible, night by night: " + flexibleDouble.nights().entrySet().stream()
                .map(night -> night.getKey().getDayOfWeek() + " " + night.getValue().rate() + " + "
                        + night.getValue().tax() + " tax")
                .collect(Collectors.joining(", ")));
        System.out.println("   (the Doubles show 4 left: 3 rooms plus one sold ahead for the usual no-show)");

        section("2. Hold, retry and confirm");
        HoldRequest request = HoldRequest.of("web-7f3a", mira, "DBL", thursdayToSaturday, RatePlan.FLEXIBLE);
        Booking miraBooking = hotel.hold(request);
        Booking retried = hotel.hold(request);
        System.out.println("   Mira holds " + miraBooking.id() + " until " + miraBooking.holdExpiresAt()
                + "; her app retries after a timeout and gets " + retried.id() + " again");
        hotel.confirm(miraBooking.id(), "card-mira");
        System.out.println("   Card hold " + miraBooking.guaranteeAmount() + " (the most a late cancellation can cost),"
                + " charged so far " + payments.netCharged("card-mira"));
        Booking tomasBooking = hotel.hold(HoldRequest.of("app-19c2", tomas, "STE", weekend, RatePlan.NON_REFUNDABLE));
        hotel.confirm(tomasBooking.id(), "card-tomas");
        System.out.println("   Tomas takes the Suite non-refundable: charged " + payments.netCharged("card-tomas") + " now");
        Booking abandoned = hotel.hold(HoldRequest.of("web-0d11", pia, "DBL", thursdayToSaturday, RatePlan.FLEXIBLE));
        System.out.println("   Pia holds " + abandoned.id() + " and closes the tab without paying");

        section("3. Ten guests try to hold the last Accessible Double at the same moment");
        CountDownLatch start = new CountDownLatch(1);
        List<Future<Booking>> attempts = new ArrayList<>();
        try (ExecutorService pool = Executors.newVirtualThreadPerTaskExecutor()) {
            for (int i = 0; i < 10; i++) {
                HoldRequest attempt = HoldRequest.of("race-" + i, new Guest("R" + i, "Racer " + i), "ACC",
                        thursdayToSaturday, RatePlan.FLEXIBLE);
                attempts.add(pool.submit(() -> {
                    start.await();
                    return hotel.hold(attempt);
                }));
            }
            start.countDown();
        }
        long won = attempts.stream().filter(attempt -> attempt.state() == Future.State.SUCCESS).count();
        attempts.stream().filter(attempt -> attempt.state() == Future.State.SUCCESS).forEach(attempt ->
                notifier.quietly(() -> hotel.confirm(attempt.resultNow().id(), "card-racer")));
        String refusal = attempts.stream().filter(attempt -> attempt.state() == Future.State.FAILED)
                .map(attempt -> attempt.exceptionNow().getMessage()).findFirst().orElse("-");
        System.out.println("   " + won + " got it; " + (10 - won) + " were told \"" + refusal + "\"");

        section("4. Changing dates, and a free cancellation");
        hotel.changeDates(miraBooking.id(), weekend);
        System.out.println("   Mira's new card hold: " + miraBooking.guaranteeAmount() + " (a Friday night)");
        Booking olaBooking = hotel.confirm(hotel.hold(HoldRequest.of("web-5b80", ola, "DBL", weekend,
                RatePlan.FLEXIBLE)).id(), "card-ola");
        Cancellation olaCancel = hotel.cancel(olaBooking.id());
        System.out.println("   Ola cancels four days ahead: fee " + olaCancel.penalty() + ", card holds left "
                + payments.openHolds("card-ola"));

        section("5. Monday 15:00 - arrivals");
        notifier.quietly(() -> {
            confirm(hotel, HoldRequest.of("n", noor, "DBL", mondayToWednesday, RatePlan.FLEXIBLE).preferring(Feature.SEA_VIEW));
            confirm(hotel, HoldRequest.of("i", ivo, "DBL", monday, RatePlan.FLEXIBLE).preferring(Feature.QUIET));
            confirm(hotel, HoldRequest.of("a", ana, "DBL", monday, RatePlan.FLEXIBLE));
            confirm(hotel, HoldRequest.of("s", sam, "DBL", monday, RatePlan.NON_REFUNDABLE));
            confirm(hotel, HoldRequest.of("k", kai, "ACC", monday, RatePlan.FLEXIBLE));
            confirm(hotel, HoldRequest.of("l", lena, "DBL", tuesday, RatePlan.FLEXIBLE));
            confirm(hotel, HoldRequest.of("r", raj, "DBL", tuesday, RatePlan.FLEXIBLE));
        });
        clock.set("2026-03-02T15:00:00Z");
        Map<String, Booking> byGuest = hotel.bookings().stream()
                .collect(Collectors.toMap(booking -> booking.guest().name(), booking -> booking, (a, b) -> b));
        System.out.println("   Four Doubles are sold for tonight and there are three; the Suite is free tonight");
        for (String name : List.of("Noor", "Ivo", "Ana", "Sam")) {
            Booking booking = byGuest.get(name);
            System.out.println("   " + name + " (" + booking.preferences() + "): " + describe(hotel.checkIn(booking.id())));
        }
        hotel.postCharge(byGuest.get("Noor").id(), "Minibar", Money.of("8.50"));

        section("6. Monday 20:00 - a late cancellation");
        clock.set("2026-03-02T20:00:00Z");
        Cancellation late = hotel.cancel(byGuest.get("Raj").id());
        System.out.println("   Raj cancels 19 hours before arrival: fee " + late.penalty() + " (the first night)");

        section("7. Tuesday 02:00 - night audit closes Monday");
        clock.set("2026-03-03T02:00:00Z");
        AuditReport audit = hotel.runNightAudit();
        System.out.println("   Nights charged " + audit.nightsPosted() + ", holds expired " + audit.holdsExpired()
                + " (Pia's), no-shows " + audit.noShows() + " (Kai, charged " + payments.netCharged("card-"
                + byGuest.get("Kai").id()) + "), business date now " + hotel.businessDate());

        section("8. Tuesday 09:00 - an early arrival and housekeeping");
        clock.set("2026-03-03T09:00:00Z");
        hotel.checkOut(byGuest.get("Sam").id());
        hotel.checkOut(byGuest.get("Ivo").id());
        System.out.println("   Sam leaves the Suite, then Ivo leaves 101; to clean: " + hotel.cleaningQueue());
        System.out.println("   Lena arrives: " + describe(hotel.checkIn(byGuest.get("Lena").id())));
        String firstRoom = hotel.startCleaning("Rosa").orElseThrow();
        System.out.println("   Rosa is sent to " + firstRoom + " first: a guest is waiting for a Double,"
                + " although the Suite has waited longer");
        hotel.finishCleaning(firstRoom);
        System.out.println("   Lena is now in room " + byGuest.get("Lena").roomNumber());

        section("9. Tuesday 10:30 - Noor leaves a night early");
        clock.set("2026-03-03T10:30:00Z");
        LocalDate tonight = LocalDate.parse("2026-03-03");
        int soldBefore = hotel.sold("DBL", tonight);
        Receipt receipt = hotel.checkOut(byGuest.get("Noor").id());
        receipt.entries().forEach(entry -> System.out.println("   " + entry));
        System.out.println("   Paid at check-out " + receipt.paidAtCheckOut() + "; Doubles sold for tonight "
                + soldBefore + " -> " + hotel.sold("DBL", tonight) + " (the unused night is back on sale)");
        System.out.println("   Folio balance " + byGuest.get("Noor").folio().balance() + ", card holds left "
                + payments.openHolds("card-" + byGuest.get("Noor").id()));

        section("10. Reconciliation");
        Money taken = hotel.bookings().stream().map(Booking::cardToken).filter(Objects::nonNull).distinct()
                .map(payments::netCharged).reduce(Money.ZERO, Money::plus);
        Money recorded = hotel.bookings().stream()
                .map(booking -> booking.folio().total(Folio.Kind.PAYMENT).plus(booking.folio().total(Folio.Kind.REFUND)))
                .reduce(Money.ZERO, Money::plus).negate();
        System.out.println("   Money taken from cards " + taken + ", payments recorded in folios " + recorded
                + ": " + (taken.equals(recorded) ? "they match" : "MISMATCH"));
    }

    private static void confirm(HotelService hotel, HoldRequest request) {
        Booking booking = hotel.hold(request);
        hotel.confirm(booking.id(), "card-" + booking.id());
    }

    private static String describe(CheckInResult result) {
        return switch (result) {
            case CheckInResult.CheckedIn in -> "room " + in.roomNumber()
                    + (in.upgraded() ? ", upgraded to a " + in.roomType().name() + " at the price booked" : "");
            case CheckInResult.Waiting waiting -> "no room ready yet, number " + waiting.position() + " in line";
            case CheckInResult.Relocated relocated -> "relocated to " + relocated.hotel();
        };
    }

    private static void section(String title) {
        System.out.println();
        System.out.println(title);
    }

    private static final class DemoNotifier implements Notifier {

        private boolean quiet;

        void quietly(Runnable action) {
            quiet = true;
            try {
                action.run();
            } finally {
                quiet = false;
            }
        }

        @Override
        public void toGuest(Guest guest, String message) {
            if (!quiet) {
                System.out.println("   [to " + guest.name() + "] " + message);
            }
        }

        @Override
        public void toStaff(String message) {
            if (!quiet) {
                System.out.println("   [to staff] " + message);
            }
        }
    }

    private static final class DemoClock extends Clock {

        private volatile Instant now;

        DemoClock(String start) {
            now = Instant.parse(start);
        }

        void set(String instant) {
            now = Instant.parse(instant);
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
