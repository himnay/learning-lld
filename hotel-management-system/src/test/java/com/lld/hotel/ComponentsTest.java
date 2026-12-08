package com.lld.hotel;

import com.lld.hotel.booking.RoomAssigner;
import com.lld.hotel.housekeeping.Housekeeping;
import com.lld.hotel.inventory.RoomInventory;
import com.lld.hotel.model.DateRange;
import com.lld.hotel.model.Feature;
import com.lld.hotel.model.Money;
import com.lld.hotel.model.Room;
import com.lld.hotel.model.RoomStatus;
import com.lld.hotel.model.RoomType;
import com.lld.hotel.payment.PaymentDeclinedException;
import com.lld.hotel.payment.SimulatedPaymentGateway;
import com.lld.hotel.pricing.CancellationPolicy;
import com.lld.hotel.pricing.CancellationPolicy.NoCharge;
import com.lld.hotel.pricing.CancellationPolicy.PercentOfStay;
import com.lld.hotel.pricing.CancellationPolicy.Tier;
import com.lld.hotel.pricing.CancellationPolicy.WholeStay;
import com.lld.hotel.pricing.LongStayRule;
import com.lld.hotel.pricing.NightContext;
import com.lld.hotel.pricing.OccupancyRule;
import com.lld.hotel.pricing.PricingEngine;
import com.lld.hotel.pricing.Quote;
import com.lld.hotel.pricing.RatePlan;
import com.lld.hotel.pricing.SeasonRule;
import com.lld.hotel.pricing.WeekendRule;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.time.DayOfWeek;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.MonthDay;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.stream.IntStream;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.assertj.core.api.Assertions.within;

class ComponentsTest {

    private static final RoomType DOUBLE = new RoomType("DBL", "Double", 2, Money.of("100.00"), 1);

    @Test
    @DisplayName("A stay's nights run from check-in up to but not including check-out, so back-to-back stays do not overlap")
    void nightsExcludeTheCheckOutDate() {
        // Given
        DateRange stay = DateRange.of("2026-03-05", "2026-03-07");

        // When
        List<LocalDate> nights = stay.nights();

        // Then
        assertThat(nights).containsExactly(LocalDate.parse("2026-03-05"), LocalDate.parse("2026-03-06"));
        assertThat(stay.nightCount()).isEqualTo(2);
        assertThat(stay.overlaps(DateRange.of("2026-03-07", "2026-03-08"))).isFalse();
        assertThat(stay.overlaps(DateRange.of("2026-03-06", "2026-03-09"))).isTrue();
        assertThatThrownBy(() -> DateRange.of("2026-03-07", "2026-03-07"))
                .hasMessage("Check-out must be after check-in");
    }

    @Test
    @DisplayName("Availability is set by the tightest night, and a stay is reserved for all its nights or none")
    void theTightestNightDecidesAndReservationsAreAllOrNothing() {
        // Given
        RoomInventory inventory = inventory(2, 0);
        inventory.tryReserve(DateRange.of("2026-03-06", "2026-03-07"));
        inventory.tryReserve(DateRange.of("2026-03-06", "2026-03-07"));

        // When
        boolean reserved = inventory.tryReserve(DateRange.of("2026-03-05", "2026-03-08"));

        // Then
        assertThat(reserved).isFalse();
        assertThat(inventory.available(DateRange.of("2026-03-05", "2026-03-08"))).isZero();
        assertThat(inventory.sold(LocalDate.parse("2026-03-05"))).isZero();
        assertThat(inventory.sold(LocalDate.parse("2026-03-07"))).isZero();
        assertThat(inventory.available(DateRange.of("2026-03-07", "2026-03-09"))).isEqualTo(2);
    }

    @Test
    @DisplayName("Overbooking sells a share beyond the rooms, but reservations that must be real rooms never use it")
    void overbookingAllowanceVersusPhysicalRooms() {
        // Given
        RoomInventory inventory = inventory(10, 10);
        DateRange night = DateRange.of("2026-03-05", "2026-03-06");
        IntStream.range(0, 10).forEach(i -> inventory.tryReserve(night));

        // When
        boolean physical = inventory.tryReservePhysical(night);
        boolean eleventh = inventory.tryReserve(night);
        boolean twelfth = inventory.tryReserve(night);

        // Then
        assertThat(physical).isFalse();
        assertThat(eleventh).isTrue();
        assertThat(twelfth).isFalse();
        assertThat(inventory.occupancy(LocalDate.parse("2026-03-05"))).isCloseTo(1.1, within(1e-9));
    }

    @Test
    @DisplayName("Moving a stay frees the old nights and takes the new ones in one step, or changes nothing")
    void movesAreAtomic() {
        // Given
        RoomInventory inventory = inventory(1, 0);
        DateRange booked = DateRange.of("2026-03-05", "2026-03-07");
        DateRange shiftedByADay = DateRange.of("2026-03-06", "2026-03-08");
        inventory.tryReserve(booked);
        inventory.tryReserve(DateRange.of("2026-03-09", "2026-03-10"));

        // When
        boolean shifted = inventory.move(booked, shiftedByADay);
        boolean blocked = inventory.move(shiftedByADay, DateRange.of("2026-03-08", "2026-03-10"));

        // Then
        assertThat(shifted).isTrue();
        assertThat(blocked).isFalse();
        assertThat(inventory.sold(LocalDate.parse("2026-03-05"))).isZero();
        assertThat(inventory.sold(LocalDate.parse("2026-03-06"))).isEqualTo(1);
        assertThat(inventory.sold(LocalDate.parse("2026-03-07"))).isEqualTo(1);
        assertThat(inventory.sold(LocalDate.parse("2026-03-08"))).isZero();
    }

    @Test
    @DisplayName("Taking a room out of order shrinks what can be sold and reports the nights already sold beyond the rooms left")
    void outOfOrderRoomsReportOversoldNights() {
        // Given
        RoomInventory inventory = inventory(2, 0);
        inventory.tryReserve(DateRange.of("2026-03-05", "2026-03-06"));
        inventory.tryReserve(DateRange.of("2026-03-05", "2026-03-07"));

        // When
        List<LocalDate> oversold = inventory.takeOutOfOrder(DateRange.of("2026-03-05", "2026-03-08"));

        // Then
        assertThat(oversold).containsExactly(LocalDate.parse("2026-03-05"));
        assertThat(inventory.available(DateRange.of("2026-03-07", "2026-03-08"))).isEqualTo(1);

        // When
        inventory.returnToService(DateRange.of("2026-03-05", "2026-03-08"));

        // Then
        assertThat(inventory.available(DateRange.of("2026-03-07", "2026-03-08"))).isEqualTo(2);
    }

    @Test
    @DisplayName("Each night is priced on its own: season, weekend, demand and long-stay rules apply in order, then tax")
    void nightsArePricedOneByOneThroughTheRules() {
        // Given
        PricingEngine engine = new PricingEngine(List.of(
                new SeasonRule(MonthDay.of(7, 1), MonthDay.of(8, 31), 30),
                new WeekendRule(Set.of(DayOfWeek.FRIDAY, DayOfWeek.SATURDAY), 20),
                new OccupancyRule(List.of(new OccupancyRule.Step(50, 10), new OccupancyRule.Step(80, 25))),
                new LongStayRule(7, 10)), 10);
        DateRange summerWeek = DateRange.of("2026-07-02", "2026-07-09");

        // When
        Quote quote = engine.price(DOUBLE, summerWeek, RatePlan.FLEXIBLE,
                night -> night.getDayOfWeek() == DayOfWeek.SATURDAY ? 0.9 : 0.2);

        // Then
        // Thursday: 100 + 30% season = 130.00, - 10% long stay = 117.00
        assertThat(quote.night(LocalDate.parse("2026-07-02")).rate()).isEqualTo(Money.of("117.00"));
        // Friday: 130.00 + 20% weekend = 156.00, - 10% = 140.40
        assertThat(quote.night(LocalDate.parse("2026-07-03")).rate()).isEqualTo(Money.of("140.40"));
        // Saturday: 156.00 + 25% demand (90% sold) = 195.00, - 10% = 175.50
        assertThat(quote.night(LocalDate.parse("2026-07-04")).rate()).isEqualTo(Money.of("175.50"));
        assertThat(quote.night(LocalDate.parse("2026-07-04")).tax()).isEqualTo(Money.of("17.55"));
        assertThat(quote.rooms()).isEqualTo(Money.of("900.90"));
        assertThat(quote.total()).isEqualTo(Money.of("990.99"));
    }

    @Test
    @DisplayName("Tax is rounded per night, so the nights posted to the folio add up exactly to the quoted total")
    void taxIsRoundedPerNight() {
        // Given
        RoomType oddRate = new RoomType("ODD", "Odd", 2, Money.of("99.95"), 1);
        PricingEngine engine = new PricingEngine(List.of(), 10);

        // When
        Quote quote = engine.price(oddRate, DateRange.of("2026-03-03", "2026-03-05"), RatePlan.FLEXIBLE, night -> 0);

        // Then
        assertThat(quote.night(LocalDate.parse("2026-03-03")).tax()).isEqualTo(Money.of("10.00"));
        assertThat(quote.tax()).isEqualTo(Money.of("20.00"));
        assertThat(quote.rooms().percent(10)).isEqualTo(Money.of("19.99"));
        assertThat(quote.totalFor(quote.stay().nights())).isEqualTo(quote.total());
    }

    @Test
    @DisplayName("A season can run over the new year, and demand pricing uses the highest step the night has reached")
    void seasonsWrapAroundTheNewYearAndDemandUsesTheHighestStep() {
        // Given
        SeasonRule festive = new SeasonRule(MonthDay.of(12, 20), MonthDay.of(1, 5), 25);
        OccupancyRule demand = new OccupancyRule(List.of(new OccupancyRule.Step(50, 10), new OccupancyRule.Step(80, 25)));
        Money base = Money.of("100.00");

        // When / Then
        assertThat(festive.apply(night("2026-12-31", 0), base)).isEqualTo(Money.of("125.00"));
        assertThat(festive.apply(night("2027-01-05", 0), base)).isEqualTo(Money.of("125.00"));
        assertThat(festive.apply(night("2027-01-06", 0), base)).isEqualTo(base);
        assertThat(festive.apply(night("2026-12-19", 0), base)).isEqualTo(base);
        assertThat(demand.apply(night("2026-03-05", 0.49), base)).isEqualTo(base);
        assertThat(demand.apply(night("2026-03-05", 0.5), base)).isEqualTo(Money.of("110.00"));
        assertThat(demand.apply(night("2026-03-05", 0.95), base)).isEqualTo(Money.of("125.00"));
    }

    @Test
    @DisplayName("Flexible bookings cancel free with at least 48 hours' notice, then cost the first night; tiers can be anything")
    void cancellationTiers() {
        // Given
        Quote quote = new PricingEngine(List.of(), 10)
                .price(DOUBLE, DateRange.of("2026-03-06", "2026-03-08"), RatePlan.FLEXIBLE, night -> 0);
        Instant arrival = Instant.parse("2026-03-06T15:00:00Z");
        Instant twoDaysBefore = arrival.minus(Duration.ofHours(48));
        CancellationPolicy flexible = CancellationPolicy.flexible();
        CancellationPolicy tiered = new CancellationPolicy("Tiered",
                List.of(new Tier(Duration.ofDays(2), new PercentOfStay(25)), new Tier(Duration.ofDays(7), new NoCharge())),
                new WholeStay());

        // When / Then
        assertThat(flexible.penalty(twoDaysBefore, arrival, quote)).isEqualTo(Money.ZERO);
        assertThat(flexible.penalty(twoDaysBefore.plusSeconds(1), arrival, quote)).isEqualTo(Money.of("110.00"));
        assertThat(flexible.penalty(arrival.plus(Duration.ofHours(1)), arrival, quote)).isEqualTo(Money.of("110.00"));
        assertThat(flexible.maxPenalty(quote)).isEqualTo(Money.of("110.00"));
        assertThat(CancellationPolicy.nonRefundable().penalty(arrival.minus(Duration.ofDays(30)), arrival, quote))
                .isEqualTo(Money.of("220.00"));
        assertThat(tiered.penalty(arrival.minus(Duration.ofDays(8)), arrival, quote)).isEqualTo(Money.ZERO);
        assertThat(tiered.penalty(arrival.minus(Duration.ofDays(3)), arrival, quote)).isEqualTo(Money.of("55.00"));
        assertThat(tiered.penalty(arrival.minus(Duration.ofDays(1)), arrival, quote)).isEqualTo(Money.of("220.00"));
    }

    @Test
    @DisplayName("Of many desks grabbing the same room at once exactly one gets it, and only its own guest can leave it")
    void roomsChangeByCompareAndSet() {
        // Given
        Room room = new Room("101", 1, DOUBLE, Set.of());
        CountDownLatch start = new CountDownLatch(1);
        AtomicInteger winners = new AtomicInteger();
        try (ExecutorService pool = Executors.newVirtualThreadPerTaskExecutor()) {
            for (int i = 0; i < 50; i++) {
                String bookingId = "B" + i;
                pool.submit(() -> {
                    start.await();
                    if (room.occupy(bookingId)) {
                        winners.incrementAndGet();
                    }
                    return null;
                });
            }

            // When
            start.countDown();
        }

        // Then
        assertThat(winners).hasValue(1);
        String occupant = room.occupant();
        assertThat(room.vacate("someone-else")).isFalse();
        assertThat(room.takeOutOfOrder()).isFalse();
        assertThat(room.vacate(occupant)).isTrue();
        assertThat(room.status()).isEqualTo(RoomStatus.VACANT_DIRTY);
        assertThat(room.occupy("B99")).isFalse();
    }

    @Test
    @DisplayName("Housekeeping cleans the most urgent room first, the longest waiting among equals, and skips rooms gone out of order")
    void housekeepingPicksTheMostUrgentRoom() {
        // Given
        RoomType suite = new RoomType("STE", "Suite", 4, Money.of("250.00"), 2);
        Housekeeping housekeeping = new Housekeeping();
        Room broken = dirty(new Room("103", 1, DOUBLE, Set.of()));
        Room suiteRoom = dirty(new Room("201", 2, suite, Set.of()));
        Room first = dirty(new Room("101", 1, DOUBLE, Set.of()));
        Room second = dirty(new Room("102", 1, DOUBLE, Set.of()));
        List.of(broken, suiteRoom, first, second).forEach(housekeeping::needsCleaning);
        broken.takeOutOfOrder();

        // When
        Optional<Room> mostUrgent = housekeeping.startNext("Rosa", Map.of("DBL", 2));
        Optional<Room> next = housekeeping.startNext("Ivo", Map.of("DBL", 2));
        Optional<Room> last = housekeeping.startNext("Rosa", Map.of());

        // Then
        assertThat(mostUrgent).contains(first);
        assertThat(next).contains(second);
        assertThat(last).contains(suiteRoom);
        assertThat(housekeeping.queue()).isEmpty();
        assertThat(housekeeping.attendantFor("101")).contains("Rosa");

        // When
        housekeeping.finish(first);

        // Then
        assertThat(first.status()).isEqualTo(RoomStatus.VACANT_CLEAN);
        assertThatThrownBy(() -> housekeeping.finish(first)).hasMessage("Room 101 is not being cleaned");
    }

    @Test
    @DisplayName("Room assignment meets the most preferences it can, then takes the lowest room number")
    void roomAssignerRanksByPreferences() {
        // Given
        Room plain = new Room("101", 1, DOUBLE, Set.of());
        Room view = new Room("102", 1, DOUBLE, Set.of(Feature.SEA_VIEW));
        Room viewAndBath = new Room("103", 1, DOUBLE, Set.of(Feature.SEA_VIEW, Feature.BATHTUB));
        List<Room> clean = List.of(viewAndBath, view, plain);
        RoomAssigner assigner = RoomAssigner.preferencesFirst();

        // When / Then
        assertThat(assigner.rank(clean, Set.of(Feature.SEA_VIEW, Feature.BATHTUB))).containsExactly(viewAndBath, view, plain);
        assertThat(assigner.rank(clean, Set.of(Feature.SEA_VIEW))).containsExactly(view, viewAndBath, plain);
        assertThat(assigner.rank(clean, Set.of())).containsExactly(plain, view, viewAndBath);
    }

    @Test
    @DisplayName("The payment gateway acts once per key, refuses a key reused for another request, and forgets declines")
    void paymentsAreIdempotent() {
        // Given
        SimulatedPaymentGateway gateway = new SimulatedPaymentGateway();
        gateway.decline("card-bad");

        // When
        String first = gateway.charge("B1/checkout", "card-1", Money.of("50.00"));
        String retry = gateway.charge("B1/checkout", "card-1", Money.of("50.00"));

        // Then
        assertThat(retry).isEqualTo(first);
        assertThat(gateway.netCharged("card-1")).isEqualTo(Money.of("50.00"));
        assertThatThrownBy(() -> gateway.charge("B1/checkout", "card-1", Money.of("60.00")))
                .hasMessageContaining("already used for a different request");
        assertThatThrownBy(() -> gateway.charge("B2/checkout", "card-bad", Money.of("10.00")))
                .isInstanceOf(PaymentDeclinedException.class);
        assertThat(gateway.charge("B2/checkout", "card-2", Money.of("10.00"))).isNotNull();

        // When
        String hold = gateway.authorize("B3/guarantee-1", "card-1", Money.of("110.00"));
        gateway.capture(hold, Money.of("40.00"));
        gateway.refund("B3/refund", hold, Money.of("40.00"));
        gateway.refund("B3/refund", hold, Money.of("40.00"));

        // Then
        assertThat(gateway.netCharged("card-1")).isEqualTo(Money.of("50.00"));
        assertThatThrownBy(() -> gateway.capture(hold, Money.of("50.00")))
                .hasMessage("Cannot capture a payment that is CAPTURED");
    }

    @Test
    @DisplayName("Money is exact cents: percentages round half up and negative amounts print with a minus sign")
    void moneyIsExact() {
        // When / Then
        assertThat(Money.of("99.95").percent(10)).isEqualTo(Money.of("10.00"));
        assertThat(Money.of("120.00").adjustedBy(-12)).isEqualTo(Money.of("105.60"));
        assertThat(Money.of("10.05").minus(Money.of("20.10"))).hasToString("-10.05");
        assertThatThrownBy(() -> Money.of("1.001")).isInstanceOf(IllegalArgumentException.class);
    }

    private static RoomInventory inventory(int rooms, int overbookingPercent) {
        RoomInventory inventory = new RoomInventory(DOUBLE, overbookingPercent);
        IntStream.range(0, rooms).forEach(i -> inventory.addRoom());
        return inventory;
    }

    private static NightContext night(String date, double occupancy) {
        return new NightContext(DOUBLE, LocalDate.parse(date), occupancy, 1);
    }

    private static Room dirty(Room room) {
        room.occupy("guest");
        room.vacate("guest");
        return room;
    }
}
