package com.lld.hotel;

import com.lld.hotel.booking.AuditReport;
import com.lld.hotel.booking.Booking;
import com.lld.hotel.booking.BookingStatus;
import com.lld.hotel.booking.Cancellation;
import com.lld.hotel.booking.CheckInResult;
import com.lld.hotel.booking.Folio;
import com.lld.hotel.booking.GroupRequest;
import com.lld.hotel.booking.HoldRequest;
import com.lld.hotel.booking.HotelService;
import com.lld.hotel.booking.HotelSettings;
import com.lld.hotel.booking.Offer;
import com.lld.hotel.booking.Receipt;
import com.lld.hotel.booking.RoomAssigner;
import com.lld.hotel.model.DateRange;
import com.lld.hotel.model.Feature;
import com.lld.hotel.model.Guest;
import com.lld.hotel.model.Money;
import com.lld.hotel.model.RoomStatus;
import com.lld.hotel.model.RoomType;
import com.lld.hotel.payment.SimulatedPaymentGateway;
import com.lld.hotel.pricing.OccupancyRule;
import com.lld.hotel.pricing.PricingEngine;
import com.lld.hotel.pricing.Quote;
import com.lld.hotel.pricing.RatePlan;
import com.lld.hotel.pricing.WeekendRule;
import com.lld.hotel.support.FlakyPayments;
import com.lld.hotel.support.MutableClock;
import com.lld.hotel.support.RecordingNotifier;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.time.DayOfWeek;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Random;
import java.util.Set;
import java.util.TreeSet;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.stream.IntStream;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.assertj.core.api.Assertions.catchThrowable;

class HotelServiceTest {

    private static final ZoneId LISBON = ZoneId.of("Europe/Lisbon");
    /** Monday 2 March 2026, 10:00 in Lisbon, which is on UTC until the clocks change on 29 March. */
    private static final Instant MONDAY_MORNING = Instant.parse("2026-03-02T10:00:00Z");
    private static final LocalDate MONDAY = LocalDate.parse("2026-03-02");
    private static final LocalDate TUESDAY = MONDAY.plusDays(1);
    private static final LocalDate WEDNESDAY = MONDAY.plusDays(2);
    private static final DateRange MONDAY_NIGHT = new DateRange(MONDAY, TUESDAY);
    private static final DateRange THURSDAY_TO_SATURDAY = DateRange.of("2026-03-05", "2026-03-07");
    private static final DateRange WEEKEND = DateRange.of("2026-03-06", "2026-03-08");
    private static final Guest MIRA = new Guest("G1", "Mira Okafor");
    private static final Guest NOOR = new Guest("G2", "Noor Haddad");

    private final MutableClock clock = new MutableClock(MONDAY_MORNING);
    private final SimulatedPaymentGateway payments = new SimulatedPaymentGateway();
    private final FlakyPayments flaky = new FlakyPayments(payments);
    private final RecordingNotifier notifier = new RecordingNotifier();
    private final AtomicInteger requests = new AtomicInteger();
    private HotelService hotel;

    @BeforeEach
    void setUp() {
        hotel = newHotel(0);
    }

    @Test
    @DisplayName("Search lists the room types that sleep the party with rooms on every night, cheapest first, priced night by night")
    void searchListsTypesThatFitCheapestFirst() {
        // When
        List<Offer> offers = hotel.search(THURSDAY_TO_SATURDAY, 2, 1);

        // Then
        assertThat(offers).extracting(offer -> offer.type().code()).containsExactly("ACC", "DBL", "STE");
        Offer doubles = offers.get(1);
        assertThat(doubles.roomsLeft()).isEqualTo(3);
        assertThat(doubles.prices()).extracting(Quote::plan).containsExactly(RatePlan.NON_REFUNDABLE, RatePlan.FLEXIBLE);
        Quote flexible = doubles.prices().get(1);
        assertThat(flexible.night(LocalDate.parse("2026-03-05")).rate()).isEqualTo(Money.of("100.00"));
        assertThat(flexible.night(LocalDate.parse("2026-03-06")).rate()).isEqualTo(Money.of("120.00"));
        assertThat(flexible.total()).isEqualTo(Money.of("242.00"));
        assertThat(doubles.cheapest().total()).isEqualTo(Money.of("212.96"));
        assertThat(hotel.search(THURSDAY_TO_SATURDAY, 3, 1)).extracting(offer -> offer.type().code())
                .containsExactly("STE");
        assertThat(hotel.search(THURSDAY_TO_SATURDAY, 2, 2)).extracting(offer -> offer.type().code())
                .containsExactly("DBL");
    }

    @Test
    @DisplayName("A hold takes a room and locks its price while demand pushes later prices up; confirming holds the card without charging it")
    void aHoldLocksTheRoomAndPriceAndConfirmingGuaranteesIt() {
        // Given
        Booking first = hold("DBL", THURSDAY_TO_SATURDAY, RatePlan.FLEXIBLE);
        Booking second = hold("DBL", THURSDAY_TO_SATURDAY, RatePlan.FLEXIBLE);
        Booking third = hold("DBL", THURSDAY_TO_SATURDAY, RatePlan.FLEXIBLE);

        // When
        hotel.confirm(first.id(), "card-1");
        hotel.confirm(first.id(), "card-1");

        // Then
        assertThat(first.status()).isEqualTo(BookingStatus.CONFIRMED);
        assertThat(first.quote().total()).isEqualTo(Money.of("242.00"));
        assertThat(second.quote().total()).isEqualTo(Money.of("242.00"));
        assertThat(third.quote().total()).isEqualTo(Money.of("266.20")); // two of three sold: demand adds 10%
        assertThat(hotel.roomsLeft("DBL", THURSDAY_TO_SATURDAY)).isZero();
        assertThat(first.guaranteeAmount()).isEqualTo(Money.of("110.00"));
        assertThat(payments.openHolds("card-1")).isEqualTo(1);
        assertThat(payments.netCharged("card-1")).isEqualTo(Money.ZERO);
        assertThat(notifier.guestMessages()).containsExactly(
                "Mira Okafor: Booking B1001 confirmed: Double, 2026-03-05 to 2026-03-07, 242.00 (Flexible)");
    }

    @Test
    @DisplayName("A non-refundable stay is 12% cheaper and is charged in full when confirmed")
    void nonRefundableStaysArePaidUpFront() {
        // Given
        Booking booking = hold("DBL", WEEKEND, RatePlan.NON_REFUNDABLE);

        // When
        hotel.confirm(booking.id(), "card-1");

        // Then
        assertThat(booking.quote().total()).isEqualTo(Money.of("232.32"));
        assertThat(payments.netCharged("card-1")).isEqualTo(Money.of("232.32"));
        assertThat(payments.openHolds("card-1")).isZero();
        assertThat(booking.folio().balance()).isEqualTo(Money.of("-232.32"));
    }

    @Test
    @DisplayName("An unconfirmed hold lapses after 10 minutes, swept or not, and its room goes back on sale")
    void holdsExpireAndReleaseTheirRoom() {
        // Given
        Booking first = hold("DBL", WEEKEND, RatePlan.FLEXIBLE);
        clock.advance(Duration.ofMinutes(5));
        Booking second = hold("DBL", WEEKEND, RatePlan.FLEXIBLE);

        // When
        clock.advance(Duration.ofMinutes(5));
        int expired = hotel.expireHolds();

        // Then
        assertThat(expired).isEqualTo(1);
        assertThat(first.status()).isEqualTo(BookingStatus.EXPIRED);
        assertThat(second.status()).isEqualTo(BookingStatus.HELD);
        assertThat(hotel.roomsLeft("DBL", WEEKEND)).isEqualTo(2);
        assertThatThrownBy(() -> hotel.confirm(first.id(), "card-1"))
                .hasMessage("Your hold has expired; please search again");

        // When
        clock.advance(Duration.ofMinutes(5));
        Throwable late = catchThrowable(() -> hotel.confirm(second.id(), "card-2"));

        // Then
        assertThat(late).hasMessage("Your hold has expired; please search again");
        assertThat(second.status()).isEqualTo(BookingStatus.EXPIRED);
        assertThat(hotel.roomsLeft("DBL", WEEKEND)).isEqualTo(3);
        assertThat(payments.openHolds("card-2")).isZero();
    }

    @Test
    @DisplayName("A confirmation racing a cancellation of the same hold always ends cancelled, the room freed once and no card hold left")
    void confirmationAndCancellationOfOneHoldNeverInterleave() {
        // Given
        List<BookingStatus> outcomes = new ArrayList<>();
        List<Integer> roomsLeft = new ArrayList<>();
        List<Long> cardHoldsLeft = new ArrayList<>();

        // When
        for (int round = 0; round < 30; round++) {
            Booking booking = hold("DBL", WEEKEND, RatePlan.FLEXIBLE);
            CountDownLatch start = new CountDownLatch(1);
            try (ExecutorService pool = Executors.newVirtualThreadPerTaskExecutor()) {
                pool.submit(() -> {
                    start.await();
                    return hotel.confirm(booking.id(), card(booking));
                });
                pool.submit(() -> {
                    start.await();
                    return hotel.cancel(booking.id());
                });
                start.countDown();
            }
            outcomes.add(booking.status());
            roomsLeft.add(hotel.roomsLeft("DBL", WEEKEND));
            cardHoldsLeft.add(payments.openHolds(card(booking)));
        }

        // Then
        assertThat(outcomes).containsOnly(BookingStatus.CANCELLED);
        assertThat(roomsLeft).containsOnly(3);
        assertThat(cardHoldsLeft).containsOnly(0L);
    }

    @Test
    @DisplayName("Retrying a hold with the same key returns the same booking and takes one room, even when the retries arrive together")
    void retriedHoldsAreIdempotent() {
        // Given
        HoldRequest request = HoldRequest.of("k-1", MIRA, "DBL", WEEKEND, RatePlan.FLEXIBLE);
        CountDownLatch start = new CountDownLatch(1);
        List<Future<Booking>> attempts = new ArrayList<>();

        // When
        try (ExecutorService pool = Executors.newVirtualThreadPerTaskExecutor()) {
            for (int i = 0; i < 10; i++) {
                attempts.add(pool.submit(() -> {
                    start.await();
                    return hotel.hold(request);
                }));
            }
            start.countDown();
        }

        // Then
        assertThat(attempts).extracting(attempt -> attempt.resultNow().id()).containsOnly("B1001");
        assertThat(hotel.roomsLeft("DBL", WEEKEND)).isEqualTo(2);
        assertThatThrownBy(() -> hotel.hold(HoldRequest.of("k-1", MIRA, "DBL", THURSDAY_TO_SATURDAY, RatePlan.FLEXIBLE)))
                .hasMessage("Request k-1 was already used for a different booking");
    }

    @Test
    @DisplayName("A refused hold is not remembered, so the same request succeeds once a room frees up")
    void refusedHoldsCanBeRetried() {
        // Given
        Booking taken = confirmed("ACC", WEEKEND, RatePlan.FLEXIBLE);
        HoldRequest request = HoldRequest.of("k-2", NOOR, "ACC", WEEKEND, RatePlan.FLEXIBLE);

        // When
        Throwable full = catchThrowable(() -> hotel.hold(request));

        // Then
        assertThat(full).hasMessage("Sorry, no Accessible Double is left for 2026-03-06 to 2026-03-08");

        // When
        hotel.cancel(taken.id());
        Booking retried = hotel.hold(request);

        // Then
        assertThat(retried.status()).isEqualTo(BookingStatus.HELD);
        assertThat(retried.guest()).isEqualTo(NOOR);
    }

    @Test
    @DisplayName("Fifty guests holding the last three Doubles at the same moment: exactly three get one and no night is oversold")
    void theLastRoomsGoToExactlyAsManyGuestsAsThereAreRooms() {
        // Given
        CountDownLatch start = new CountDownLatch(1);
        List<Future<Booking>> attempts = new ArrayList<>();

        // When
        try (ExecutorService pool = Executors.newVirtualThreadPerTaskExecutor()) {
            for (int i = 0; i < 50; i++) {
                HoldRequest request = HoldRequest.of("race-" + i, MIRA, "DBL", THURSDAY_TO_SATURDAY, RatePlan.FLEXIBLE);
                attempts.add(pool.submit(() -> {
                    start.await();
                    return hotel.hold(request);
                }));
            }
            start.countDown();
        }

        // Then
        assertThat(attempts).filteredOn(attempt -> attempt.state() == Future.State.SUCCESS).hasSize(3);
        assertThat(attempts).filteredOn(attempt -> attempt.state() == Future.State.FAILED)
                .extracting(attempt -> attempt.exceptionNow().getMessage())
                .containsOnly("Sorry, no Double is left for 2026-03-05 to 2026-03-07");
        assertThat(hotel.sold("DBL", LocalDate.parse("2026-03-05"))).isEqualTo(3);
        assertThat(hotel.sold("DBL", LocalDate.parse("2026-03-06"))).isEqualTo(3);
    }

    @Test
    @DisplayName("A declined card leaves the booking on hold, and another card can confirm it")
    void aDeclinedCardKeepsTheHold() {
        // Given
        payments.decline("card-bad");
        Booking booking = hold("DBL", WEEKEND, RatePlan.FLEXIBLE);

        // When
        Throwable declined = catchThrowable(() -> hotel.confirm(booking.id(), "card-bad"));

        // Then
        assertThat(declined).hasMessage("Your card was declined; please use another card");
        assertThat(booking.status()).isEqualTo(BookingStatus.HELD);

        // When
        hotel.confirm(booking.id(), "card-good");

        // Then
        assertThat(booking.status()).isEqualTo(BookingStatus.CONFIRMED);
        assertThat(payments.openHolds("card-good")).isEqualTo(1);
    }

    @Test
    @DisplayName("Cancelling is free with 48 hours' notice, costs the first night after that, and returns nothing on a non-refundable stay")
    void cancellationsFollowTheRatePlansPolicy() {
        // Given
        Booking prepaid = confirmed("DBL", WEEKEND, RatePlan.NON_REFUNDABLE);
        Booking early = confirmed("DBL", WEEKEND, RatePlan.FLEXIBLE);
        Booking late = confirmed("DBL", WEEKEND, RatePlan.FLEXIBLE);
        Instant deadline = Instant.parse("2026-03-04T15:00:00Z"); // 48 hours before 15:00 on Friday in Lisbon

        // When
        clock.set(deadline);
        Cancellation free = hotel.cancel(early.id());
        clock.set(deadline.plusSeconds(1));
        Cancellation charged = hotel.cancel(late.id());
        Cancellation kept = hotel.cancel(prepaid.id());
        Cancellation again = hotel.cancel(late.id());

        // Then
        assertThat(free).isEqualTo(new Cancellation(Money.ZERO, Money.ZERO));
        assertThat(payments.state(early.guaranteeId())).isEqualTo(SimulatedPaymentGateway.State.VOIDED);
        assertThat(charged.penalty()).isEqualTo(Money.of("145.20")); // its first night, priced when two of three were sold
        assertThat(again).isEqualTo(charged);
        assertThat(payments.netCharged(card(late))).isEqualTo(Money.of("145.20"));
        assertThat(late.folio().balance()).isEqualTo(Money.ZERO);
        assertThat(kept).isEqualTo(new Cancellation(Money.of("232.32"), Money.ZERO));
        assertThat(payments.netCharged(card(prepaid))).isEqualTo(Money.of("232.32"));
        assertThat(hotel.roomsLeft("DBL", WEEKEND)).isEqualTo(3);
    }

    @Test
    @DisplayName("A flexible booking moves to new dates at today's prices in one step, or stays exactly as it was")
    void changingDatesIsAtomic() {
        // Given
        DateRange wednesday = DateRange.of("2026-03-04", "2026-03-05");
        DateRange fullMonday = DateRange.of("2026-03-09", "2026-03-10");
        Booking booking = confirmed("DBL", wednesday, RatePlan.FLEXIBLE);
        String firstCardHold = booking.guaranteeId();
        IntStream.range(0, 3).forEach(i -> confirmed("DBL", fullMonday, RatePlan.FLEXIBLE));

        // When
        hotel.changeDates(booking.id(), WEEKEND);

        // Then
        assertThat(booking.stay()).isEqualTo(WEEKEND);
        assertThat(booking.quote().total()).isEqualTo(Money.of("264.00"));
        assertThat(booking.guaranteeAmount()).isEqualTo(Money.of("132.00"));
        assertThat(payments.state(firstCardHold)).isEqualTo(SimulatedPaymentGateway.State.VOIDED);
        assertThat(payments.openHolds(card(booking))).isEqualTo(1);
        assertThat(hotel.roomsLeft("DBL", wednesday)).isEqualTo(3);
        assertThat(hotel.roomsLeft("DBL", WEEKEND)).isEqualTo(2);

        // When
        Throwable full = catchThrowable(() -> hotel.changeDates(booking.id(), DateRange.of("2026-03-08", "2026-03-10")));

        // Then
        assertThat(full).hasMessage("Sorry, no Double is free for 2026-03-08 to 2026-03-10; your booking is unchanged");
        assertThat(booking.stay()).isEqualTo(WEEKEND);
        assertThat(payments.openHolds(card(booking))).isEqualTo(1);
        assertThat(hotel.roomsLeft("DBL", WEEKEND)).isEqualTo(2);
    }

    @Test
    @DisplayName("Re-pricing a date change leaves the booking's own nights out of the demand count, so it never pays a surcharge it causes")
    void aDateChangeIsNotChargedForItsOwnDemand() {
        // Given
        Booking booking = confirmed("DBL", THURSDAY_TO_SATURDAY, RatePlan.FLEXIBLE);
        confirmed("DBL", THURSDAY_TO_SATURDAY, RatePlan.FLEXIBLE);

        // When
        hotel.changeDates(booking.id(), WEEKEND);

        // Then
        // Friday has two of three Doubles sold, one of them this booking: 33% without it, so no 10% surcharge.
        assertThat(booking.quote().night(LocalDate.parse("2026-03-06")).rate()).isEqualTo(Money.of("120.00"));
        assertThat(booking.quote().total()).isEqualTo(Money.of("264.00"));
    }

    @Test
    @DisplayName("Non-refundable bookings cannot change dates, and flexible ones only while cancelling would still be free")
    void dateChangeRules() {
        // Given
        Booking prepaid = confirmed("DBL", WEEKEND, RatePlan.NON_REFUNDABLE);
        Booking flexible = confirmed("DBL", WEEKEND, RatePlan.FLEXIBLE);
        clock.set(Instant.parse("2026-03-04T16:00:00Z"));

        // When / Then
        assertThatThrownBy(() -> hotel.changeDates(prepaid.id(), THURSDAY_TO_SATURDAY))
                .hasMessage("Non-refundable bookings cannot be changed");
        assertThatThrownBy(() -> hotel.changeDates(flexible.id(), THURSDAY_TO_SATURDAY))
                .hasMessage("Changes are free only while free cancellation applies; please call the hotel");
    }

    @Test
    @DisplayName("A group is held all or nothing: if one room type runs short, the rooms already taken for it are given back")
    void groupsAreHeldAllOrNothing() {
        // Given
        GroupRequest family = GroupRequest.of("group-1", MIRA, THURSDAY_TO_SATURDAY, RatePlan.FLEXIBLE,
                Map.of("DBL", 2, "STE", 1));
        GroupRequest tooMany = GroupRequest.of("group-2", NOOR, THURSDAY_TO_SATURDAY, RatePlan.FLEXIBLE,
                Map.of("DBL", 1, "STE", 1));

        // When
        List<Booking> held = hotel.holdGroup(family);
        Throwable refused = catchThrowable(() -> hotel.holdGroup(tooMany));

        // Then
        assertThat(held).extracting(Booking::groupId).containsOnly("G1");
        assertThat(held).extracting(booking -> booking.stayType().code()).containsExactly("DBL", "DBL", "STE");
        assertThat(held).extracting(booking -> booking.quote().total())
                .containsExactly(Money.of("242.00"), Money.of("242.00"), Money.of("605.00"));
        assertThat(refused).hasMessage("Sorry, there are not enough Suite rooms for the group; nothing was held");
        assertThat(hotel.roomsLeft("DBL", THURSDAY_TO_SATURDAY)).isEqualTo(1);
        assertThat(hotel.roomsLeft("STE", THURSDAY_TO_SATURDAY)).isZero();
    }

    @Test
    @DisplayName("Check-in gives each guest a clean room of the booked type that meets their wishes, and asking again changes nothing")
    void checkInAssignsRoomsByPreference() {
        // Given
        Booking seaView = confirmedPreferring("DBL", MONDAY_NIGHT, Feature.SEA_VIEW);
        Booking quiet = confirmedPreferring("DBL", MONDAY_NIGHT, Feature.QUIET);
        Booking anyRoom = confirmed("DBL", MONDAY_NIGHT, RatePlan.FLEXIBLE);
        Booking tomorrow = confirmed("DBL", new DateRange(TUESDAY, WEDNESDAY), RatePlan.FLEXIBLE);
        Booking unconfirmed = hold("STE", MONDAY_NIGHT, RatePlan.FLEXIBLE);

        // When
        CheckInResult first = hotel.checkIn(seaView.id());
        CheckInResult second = hotel.checkIn(quiet.id());
        CheckInResult third = hotel.checkIn(anyRoom.id());

        // Then
        assertThat(first).isEqualTo(new CheckInResult.CheckedIn("102", seaView.stayType(), false));
        assertThat(second).isEqualTo(new CheckInResult.CheckedIn("101", quiet.stayType(), false));
        assertThat(third).isEqualTo(new CheckInResult.CheckedIn("103", anyRoom.stayType(), false));
        assertThat(hotel.checkIn(seaView.id())).isEqualTo(first);
        assertThat(hotel.room("102").occupant()).isEqualTo(seaView.id());
        assertThat(hotel.room("102").status()).isEqualTo(RoomStatus.OCCUPIED);
        assertThatThrownBy(() -> hotel.checkIn(tomorrow.id())).hasMessage("Your stay starts on 2026-03-03");
        assertThatThrownBy(() -> hotel.checkIn(unconfirmed.id()))
                .hasMessage("Booking B1005 is on hold and cannot be checked in");
        assertThatThrownBy(() -> hotel.cancel(seaView.id()))
                .hasMessage("Booking B1001 is checked in and cannot be cancelled");
    }

    @Test
    @DisplayName("A guest who arrives before any Double is ready waits; housekeeping cleans a Double first and the guest gets it at once")
    void arrivingGuestsWaitForTheFirstRoomHousekeepingFinishes() {
        // Given
        Booking leavingQuietRoom = confirmedPreferring("DBL", MONDAY_NIGHT, Feature.QUIET);
        Booking stayingOn = confirmedPreferring("DBL", new DateRange(MONDAY, WEDNESDAY), Feature.SEA_VIEW);
        Booking leavingLate = confirmed("DBL", MONDAY_NIGHT, RatePlan.FLEXIBLE);
        Booking suiteGuest = confirmed("STE", MONDAY_NIGHT, RatePlan.FLEXIBLE);
        confirmed("STE", new DateRange(TUESDAY, WEDNESDAY), RatePlan.FLEXIBLE);
        Booking arriving = hotel.confirm(hotel.hold(
                HoldRequest.of("noor", NOOR, "DBL", new DateRange(TUESDAY, WEDNESDAY), RatePlan.FLEXIBLE)).id(), "card-noor");
        List.of(leavingQuietRoom, stayingOn, leavingLate, suiteGuest).forEach(booking -> hotel.checkIn(booking.id()));
        hotel.runNightAudit();
        hotel.checkOut(suiteGuest.id());
        hotel.checkOut(leavingQuietRoom.id());

        // When
        CheckInResult early = hotel.checkIn(arriving.id());
        Optional<String> firstToClean = hotel.startCleaning("Rosa");
        hotel.finishCleaning("101");

        // Then
        assertThat(early).isEqualTo(new CheckInResult.Waiting(1));
        assertThat(notifier.staffMessages()).contains("Noor Haddad is waiting for a Double");
        assertThat(firstToClean).contains("101"); // ahead of the suite that has been dirty longer
        assertThat(arriving.status()).isEqualTo(BookingStatus.CHECKED_IN);
        assertThat(arriving.roomNumber()).isEqualTo("101");
        assertThat(notifier.guestMessages())
                .contains("Noor Haddad: Your room 101 is ready; please collect your key at the front desk");
        assertThat(hotel.waitingFor("DBL")).isEmpty();
        assertThat(hotel.startCleaning("Ivo")).contains("201");
    }

    @Test
    @DisplayName("When no Double is free the guest is upgraded to a Suite at the Double price, but only into a Suite spare on every night")
    void freeUpgradesUseOnlySpareRoomsOfTheBetterType() {
        // Given
        Booking first = confirmed("DBL", MONDAY_NIGHT, RatePlan.FLEXIBLE);
        Booking second = confirmed("DBL", MONDAY_NIGHT, RatePlan.FLEXIBLE);
        Booking third = confirmed("DBL", MONDAY_NIGHT, RatePlan.FLEXIBLE);
        List<LocalDate> oversold = hotel.takeRoomOutOfOrder("103", WEDNESDAY);
        hotel.checkIn(first.id());
        hotel.checkIn(second.id());

        // When
        CheckInResult result = hotel.checkIn(third.id());

        // Then
        assertThat(oversold).containsExactly(MONDAY);
        assertThat(notifier.staffMessages())
                .contains("Double is sold beyond its rooms on [2026-03-02] while room 103 is out of order");
        assertThat(result).isEqualTo(new CheckInResult.CheckedIn("201", third.stayType(), true));
        assertThat(third.upgraded()).isTrue();
        assertThat(third.bookedType().code()).isEqualTo("DBL");
        assertThat(third.quote().total()).isEqualTo(Money.of("121.00"));
        assertThat(hotel.sold("STE", MONDAY)).isEqualTo(1);
        assertThat(hotel.sold("DBL", MONDAY)).isEqualTo(2);
    }

    @Test
    @DisplayName("An overbooked hotel relocates the last guest to arrive when every room is taken, pays for it and refunds the stay")
    void theLastArrivalIsRelocatedWhenTheHotelIsOversold() {
        // Given
        hotel = newHotel(34); // three Doubles, four may be sold
        Booking first = confirmed("DBL", MONDAY_NIGHT, RatePlan.FLEXIBLE);
        Booking second = confirmed("DBL", MONDAY_NIGHT, RatePlan.FLEXIBLE);
        Booking third = confirmed("DBL", MONDAY_NIGHT, RatePlan.FLEXIBLE);
        Booking fourth = confirmed("DBL", MONDAY_NIGHT, RatePlan.NON_REFUNDABLE);
        confirmed("STE", MONDAY_NIGHT, RatePlan.FLEXIBLE);
        List.of(first, second, third).forEach(booking -> hotel.checkIn(booking.id()));

        // When
        CheckInResult result = hotel.checkIn(fourth.id());

        // Then
        assertThat(result).isEqualTo(new CheckInResult.Relocated("the partner hotel nearby"));
        assertThat(fourth.status()).isEqualTo(BookingStatus.RELOCATED);
        assertThat(payments.netCharged(card(fourth))).isEqualTo(Money.ZERO);
        assertThat(hotel.sold("DBL", MONDAY)).isEqualTo(3);
        assertThat(notifier.guestMessages()).anyMatch(message -> message.contains("we have no room for you tonight"));
        assertThat(notifier.staffMessages()).contains("Relocated booking B1004 to the partner hotel nearby");
    }

    @Test
    @DisplayName("Three desks checking in three guests at the same moment always hand out three different rooms")
    void simultaneousCheckInsNeverShareARoom() {
        // Given
        List<Set<String>> roomsPerRound = new ArrayList<>();

        // When
        for (int round = 0; round < 20; round++) {
            hotel = newHotel(0);
            List<Booking> guests = IntStream.range(0, 3)
                    .mapToObj(i -> confirmed("DBL", MONDAY_NIGHT, RatePlan.FLEXIBLE))
                    .toList();
            CountDownLatch start = new CountDownLatch(1);
            List<Future<CheckInResult>> desks = new ArrayList<>();
            try (ExecutorService pool = Executors.newVirtualThreadPerTaskExecutor()) {
                for (Booking guest : guests) {
                    desks.add(pool.submit(() -> {
                        start.await();
                        return hotel.checkIn(guest.id());
                    }));
                }
                start.countDown();
            }
            Set<String> rooms = new TreeSet<>();
            desks.forEach(desk -> rooms.add(((CheckInResult.CheckedIn) desk.resultNow()).roomNumber()));
            roomsPerRound.add(rooms);
        }

        // Then
        assertThat(roomsPerRound).containsOnly(Set.of("101", "102", "103"));
    }

    @Test
    @DisplayName("The night audit charges each in-house night once, charges no-shows and guests who stay on, expires stale holds and moves the date on")
    void theNightAuditClosesTheDay() {
        // Given
        Booking inHouse = checkedIn("DBL", new DateRange(MONDAY, WEDNESDAY));
        Booking noShow = confirmed("DBL", MONDAY_NIGHT, RatePlan.FLEXIBLE);
        Booking prepaidNoShow = confirmed("ACC", new DateRange(MONDAY, WEDNESDAY), RatePlan.NON_REFUNDABLE);
        Booking abandoned = hold("DBL", WEEKEND, RatePlan.FLEXIBLE);
        clock.set(Instant.parse("2026-03-03T02:00:00Z"));

        // When
        AuditReport monday = hotel.runNightAudit();

        // Then
        assertThat(monday.businessDate()).isEqualTo(MONDAY);
        assertThat(monday.nightsPosted()).isEqualTo(1);
        assertThat(monday.holdsExpired()).isEqualTo(1);
        assertThat(monday.noShows()).containsExactlyInAnyOrder(noShow.id(), prepaidNoShow.id());
        assertThat(monday.failures()).isEmpty();
        assertThat(hotel.businessDate()).isEqualTo(TUESDAY);
        assertThat(inHouse.folio().charges()).isEqualTo(Money.of("110.00"));
        assertThat(payments.netCharged(card(noShow))).isEqualTo(Money.of("110.00"));
        assertThat(payments.netCharged(card(prepaidNoShow))).isEqualTo(Money.of("193.60"));
        assertThat(prepaidNoShow.folio().balance()).isEqualTo(Money.ZERO);
        assertThat(hotel.sold("ACC", TUESDAY)).isZero();
        assertThat(abandoned.status()).isEqualTo(BookingStatus.EXPIRED);

        // When
        AuditReport tuesday = hotel.runNightAudit();
        AuditReport wednesday = hotel.runNightAudit();

        // Then
        assertThat(tuesday.nightsPosted()).isEqualTo(1);
        assertThat(tuesday.overstays()).isEmpty();
        assertThat(wednesday.overstays()).containsExactly(inHouse.id());
        assertThat(wednesday.nightsPosted()).isEqualTo(1); // stayed on past check-out: Wednesday is charged too
        assertThat(inHouse.nightsCharged()).isEqualTo(3);
        assertThat(inHouse.stay()).isEqualTo(new DateRange(MONDAY, LocalDate.parse("2026-03-05")));
        assertThat(hotel.sold("DBL", WEDNESDAY)).isEqualTo(1);
    }

    @Test
    @DisplayName("Check-out charges exactly the quoted stay plus extras, once, releases the card hold and sends the room to housekeeping")
    void checkOutSettlesTheFolio() {
        // Given
        Booking booking = checkedIn("DBL", new DateRange(MONDAY, WEDNESDAY));
        hotel.postCharge(booking.id(), "Dinner", Money.of("42.50"));
        hotel.runNightAudit();
        hotel.runNightAudit();

        // When
        Receipt receipt = hotel.checkOut(booking.id());
        Receipt again = hotel.checkOut(booking.id());

        // Then
        assertThat(receipt.paidAtCheckOut()).isEqualTo(Money.of("262.50"));
        assertThat(again).isEqualTo(receipt);
        assertThat(booking.folio().total(Folio.Kind.ROOM).plus(booking.folio().total(Folio.Kind.TAX)))
                .isEqualTo(booking.quote().total());
        assertThat(booking.folio().balance()).isEqualTo(Money.ZERO);
        assertThat(payments.netCharged(card(booking))).isEqualTo(Money.of("262.50"));
        assertThat(payments.openHolds(card(booking))).isZero();
        assertThat(booking.status()).isEqualTo(BookingStatus.CHECKED_OUT);
        assertThat(hotel.room("101").status()).isEqualTo(RoomStatus.VACANT_DIRTY);
        assertThat(hotel.cleaningQueue()).containsExactly("101");
    }

    @Test
    @DisplayName("Leaving early frees the unused nights: flexible pays the nights used, non-refundable keeps the rest, same-day pays one night")
    void earlyDepartures() {
        // Given
        DateRange threeNights = new DateRange(MONDAY, LocalDate.parse("2026-03-05"));
        Booking flexible = checkedIn("DBL", threeNights);
        Booking prepaid = confirmed("DBL", threeNights, RatePlan.NON_REFUNDABLE);
        hotel.checkIn(prepaid.id());
        Booking sameDay = checkedIn("ACC", new DateRange(MONDAY, WEDNESDAY));

        // When
        Receipt dayUse = hotel.checkOut(sameDay.id());
        hotel.runNightAudit();
        Receipt flexibleReceipt = hotel.checkOut(flexible.id());
        Receipt prepaidReceipt = hotel.checkOut(prepaid.id());

        // Then
        assertThat(dayUse.paidAtCheckOut()).isEqualTo(Money.of("110.00"));
        assertThat(sameDay.stay()).isEqualTo(MONDAY_NIGHT);
        assertThat(flexibleReceipt.paidAtCheckOut()).isEqualTo(Money.of("110.00"));
        assertThat(flexible.stay()).isEqualTo(MONDAY_NIGHT);
        assertThat(prepaidReceipt.paidAtCheckOut()).isEqualTo(Money.ZERO);
        assertThat(prepaid.folio().total(Folio.Kind.FEE)).isEqualTo(Money.of("193.60"));
        assertThat(prepaid.folio().balance()).isEqualTo(Money.ZERO);
        assertThat(payments.netCharged(card(prepaid))).isEqualTo(Money.of("290.40"));
        assertThat(hotel.sold("DBL", TUESDAY)).isZero();
        assertThat(hotel.sold("ACC", TUESDAY)).isZero();
    }

    @Test
    @DisplayName("An in-house guest can stay longer only if a real room is free each extra night; the overbooking allowance is not used")
    void extensionsNeedARealRoom() {
        // Given
        hotel = newHotel(34);
        Booking booking = checkedIn("DBL", MONDAY_NIGHT);
        DateRange wednesdayNight = new DateRange(WEDNESDAY, WEDNESDAY.plusDays(1));
        IntStream.range(0, 3).forEach(i -> confirmed("DBL", wednesdayNight, RatePlan.FLEXIBLE));

        // When
        hotel.extendStay(booking.id(), WEDNESDAY);
        Throwable full = catchThrowable(() -> hotel.extendStay(booking.id(), WEDNESDAY.plusDays(1)));

        // Then
        assertThat(booking.stay()).isEqualTo(new DateRange(MONDAY, WEDNESDAY));
        assertThat(booking.quote().night(TUESDAY).rate()).isEqualTo(Money.of("100.00"));
        assertThat(hotel.sold("DBL", TUESDAY)).isEqualTo(1);
        assertThat(full).hasMessage("Sorry, we are full on some of those nights; your check-out stays 2026-03-04");
        assertThat(hotel.roomsLeft("DBL", wednesdayNight)).isEqualTo(1);
    }

    @Test
    @DisplayName("A card declined at check-out leaves the guest checked in with the bill unchanged until another card pays it")
    void aDeclinedCardAtCheckOutChangesNothing() {
        // Given
        payments.decline("card-bad");
        Booking booking = checkedIn("DBL", MONDAY_NIGHT);
        hotel.runNightAudit();

        // When
        Throwable declined = catchThrowable(() -> hotel.checkOut(booking.id(), "card-bad"));

        // Then
        assertThat(declined).hasMessage("Your card was declined; please use another card");
        assertThat(booking.status()).isEqualTo(BookingStatus.CHECKED_IN);
        assertThat(hotel.room("101").status()).isEqualTo(RoomStatus.OCCUPIED);
        assertThat(booking.folio().balance()).isEqualTo(Money.of("110.00"));

        // When
        Receipt receipt = hotel.checkOut(booking.id(), "card-2");

        // Then
        assertThat(receipt.paidAtCheckOut()).isEqualTo(Money.of("110.00"));
        assertThat(payments.netCharged("card-2")).isEqualTo(Money.of("110.00"));
        assertThat(payments.netCharged("card-bad")).isEqualTo(Money.ZERO);
    }

    @Test
    @DisplayName("Extras can only be charged to guests who are staying, and only as positive amounts")
    void extrasAreOnlyForGuestsInHouse() {
        // Given
        Booking booking = confirmed("DBL", MONDAY_NIGHT, RatePlan.FLEXIBLE);

        // When
        Throwable beforeArrival = catchThrowable(() -> hotel.postCharge(booking.id(), "Minibar", Money.of("12.00")));
        hotel.checkIn(booking.id());
        hotel.postCharge(booking.id(), "Minibar", Money.of("12.00"));

        // Then
        assertThat(beforeArrival).hasMessage("Charges can only be added while the guest is staying");
        assertThat(booking.folio().balance()).isEqualTo(Money.of("12.00"));
        assertThatThrownBy(() -> hotel.postCharge(booking.id(), "Correction", Money.of("-5.00")))
                .hasMessage("Charges must be positive; corrections are made by the duty manager");
    }

    @Test
    @DisplayName("Only an empty room can go out of order; a late repair is extended by the night audit and the room needs cleaning when back")
    void outOfOrderRooms() {
        // Given
        checkedIn("DBL", MONDAY_NIGHT);
        DateRange wednesdayNight = new DateRange(WEDNESDAY, WEDNESDAY.plusDays(1));

        // When
        Throwable occupied = catchThrowable(() -> hotel.takeRoomOutOfOrder("101", WEDNESDAY));
        hotel.takeRoomOutOfOrder("103", WEDNESDAY);
        AuditReport monday = hotel.runNightAudit();
        AuditReport tuesday = hotel.runNightAudit();

        // Then
        assertThat(occupied)
                .hasMessage("Room 101 can go out of order once it is empty and not being cleaned (it is OCCUPIED)");
        assertThat(hotel.room("103").status()).isEqualTo(RoomStatus.OUT_OF_ORDER);
        assertThat(monday.repairsExtended()).isEmpty();
        assertThat(tuesday.repairsExtended()).containsExactly("103");
        assertThat(hotel.roomsLeft("DBL", wednesdayNight)).isEqualTo(2);

        // When
        hotel.returnRoomToService("103");

        // Then
        assertThat(hotel.room("103").status()).isEqualTo(RoomStatus.VACANT_DIRTY);
        assertThat(hotel.cleaningQueue()).contains("103");
        assertThat(hotel.roomsLeft("DBL", wednesdayNight)).isEqualTo(3);
    }

    @Test
    @DisplayName("Stays in the past, too long, too far ahead or for too many guests are refused before anything is held")
    void invalidStaysAreRefused() {
        // When / Then
        assertThatThrownBy(() -> hold("DBL", DateRange.of("2026-03-01", "2026-03-03"), RatePlan.FLEXIBLE))
                .hasMessage("Check-in cannot be in the past");
        assertThatThrownBy(() -> hold("DBL", new DateRange(MONDAY, MONDAY.plusDays(31)), RatePlan.FLEXIBLE))
                .hasMessage("Stays are limited to 30 nights");
        assertThatThrownBy(() -> hold("DBL", DateRange.of("2027-03-03", "2027-03-04"), RatePlan.FLEXIBLE))
                .hasMessage("Bookings open 365 days ahead");
        assertThatThrownBy(() -> hotel.hold(HoldRequest.of("party", MIRA, "DBL", WEEKEND, RatePlan.FLEXIBLE).forGuests(3)))
                .hasMessage("A Double sleeps at most 2");
        assertThatThrownBy(() -> hold("PENT", WEEKEND, RatePlan.FLEXIBLE)).hasMessage("No room type PENT");
        assertThatThrownBy(() -> hotel.search(WEEKEND, 0, 1)).hasMessage("Search for at least one guest and one room");
        assertThat(hotel.roomsLeft("DBL", WEEKEND)).isEqualTo(3);
    }

    @Test
    @DisplayName("Hundreds of holds, confirmations, date changes and cancellations at once never oversell: the counts always match the bookings")
    void inventoryMatchesBookingsUnderConcurrency() {
        // Given
        LocalDate first = LocalDate.parse("2026-03-05");
        List<String> ids = new CopyOnWriteArrayList<>();
        CountDownLatch start = new CountDownLatch(1);

        // When
        try (ExecutorService pool = Executors.newVirtualThreadPerTaskExecutor()) {
            for (int task = 0; task < 300; task++) {
                long seed = task;
                pool.submit(() -> {
                    start.await();
                    Random random = new Random(seed);
                    for (int step = 0; step < 10; step++) {
                        try {
                            randomStep(random, ids, first);
                        } catch (HotelException refused) {
                            // sold out, already cancelled, not yet confirmed: expected under contention
                        }
                    }
                    return null;
                });
            }
            start.countDown();
        }

        // Then
        assertThat(hotel.bookings()).extracting(Booking::status)
                .contains(BookingStatus.CONFIRMED, BookingStatus.CANCELLED); // the run really did contend
        for (LocalDate night = first; night.isBefore(first.plusDays(10)); night = night.plusDays(1)) {
            LocalDate date = night;
            long holding = hotel.bookings().stream()
                    .filter(booking -> booking.status() == BookingStatus.HELD || booking.status() == BookingStatus.CONFIRMED)
                    .filter(booking -> booking.stay().includesNight(date))
                    .count();
            assertThat(hotel.sold("DBL", date)).isEqualTo((int) holding).isLessThanOrEqualTo(3);
        }
    }

    @Test
    @DisplayName("A guest checking in while the night audit runs is either checked in and charged the night, or a no-show, never both")
    void checkInRacingTheNightAuditHasOneOutcome() {
        // Given
        List<String> outcomes = new ArrayList<>();

        // When
        for (int round = 0; round < 30; round++) {
            hotel = newHotel(0);
            Booking booking = confirmed("DBL", MONDAY_NIGHT, RatePlan.FLEXIBLE);
            CountDownLatch start = new CountDownLatch(1);
            Future<CheckInResult> checkIn;
            try (ExecutorService pool = Executors.newVirtualThreadPerTaskExecutor()) {
                checkIn = pool.submit(() -> {
                    start.await();
                    return hotel.checkIn(booking.id());
                });
                pool.submit(() -> {
                    start.await();
                    return hotel.runNightAudit();
                });
                start.countDown();
            }
            String desk = checkIn.state() == Future.State.SUCCESS ? "checked in" : "refused";
            outcomes.add(booking.status() + ", " + booking.nightsCharged() + " night, " + desk);
        }

        // Then
        assertThat(outcomes).isSubsetOf("CHECKED_IN, 1 night, checked in", "NO_SHOW, 0 night, refused");
    }

    @Test
    @DisplayName("A guest arriving after midnight but before the night audit still checks in for the night that has begun")
    void theBusinessDateNotTheClockDecidesTheNight() {
        // Given
        Booking booking = confirmed("DBL", MONDAY_NIGHT, RatePlan.FLEXIBLE);
        clock.set(Instant.parse("2026-03-03T01:30:00Z"));

        // When
        CheckInResult result = hotel.checkIn(booking.id());

        // Then
        assertThat(result).isInstanceOf(CheckInResult.CheckedIn.class);
        assertThat(hotel.businessDate()).isEqualTo(MONDAY);
    }

    @Test
    @DisplayName("A guest still waiting when the night audit runs, because the room never freed up, is relocated instead of called a no-show")
    void guestsStillWaitingAtTheAuditAreRelocated() {
        // Given
        Booking overstaying = checkedIn("DBL", MONDAY_NIGHT);
        checkedIn("DBL", new DateRange(MONDAY, WEDNESDAY));
        checkedIn("DBL", new DateRange(MONDAY, WEDNESDAY));
        Booking suite = confirmed("STE", new DateRange(TUESDAY, WEDNESDAY), RatePlan.FLEXIBLE);
        Booking arriving = confirmed("DBL", new DateRange(TUESDAY, WEDNESDAY), RatePlan.FLEXIBLE);
        hotel.runNightAudit();
        hotel.checkIn(suite.id());
        CheckInResult waiting = hotel.checkIn(arriving.id());

        // When
        AuditReport tuesday = hotel.runNightAudit();

        // Then
        assertThat(waiting).isEqualTo(new CheckInResult.Waiting(1));
        assertThat(tuesday.relocated()).containsExactly(arriving.id());
        assertThat(tuesday.noShows()).isEmpty();
        assertThat(tuesday.overstays()).containsExactly(overstaying.id());
        assertThat(arriving.status()).isEqualTo(BookingStatus.RELOCATED);
        assertThat(payments.openHolds(card(arriving))).isZero();
    }

    @Test
    @DisplayName("A payment without an answer is undone, so a guest whose hold then expires has paid nothing")
    void anUnansweredPrepaymentIsUndone() {
        // Given
        Booking booking = hold("DBL", WEEKEND, RatePlan.NON_REFUNDABLE);
        flaky.loseNextAnswer();

        // When
        Throwable noAnswer = catchThrowable(() -> hotel.confirm(booking.id(), "card-1"));
        clock.advance(Duration.ofMinutes(10));
        hotel.runNightAudit();

        // Then
        assertThat(noAnswer).hasMessage("Payment gateway timed out");
        assertThat(booking.status()).isEqualTo(BookingStatus.EXPIRED);
        assertThat(payments.netCharged("card-1")).isEqualTo(Money.ZERO);
    }

    @Test
    @DisplayName("After a payment without an answer the guest can pay with another card, and only that one is charged")
    void anotherCardWorksAfterAnUnansweredPayment() {
        // Given
        Booking booking = hold("DBL", WEEKEND, RatePlan.NON_REFUNDABLE);
        flaky.loseNextAnswer();
        catchThrowable(() -> hotel.confirm(booking.id(), "card-1"));

        // When
        hotel.confirm(booking.id(), "card-2");
        hotel.runNightAudit();

        // Then
        assertThat(booking.status()).isEqualTo(BookingStatus.CONFIRMED);
        assertThat(payments.netCharged("card-1")).isEqualTo(Money.ZERO);
        assertThat(payments.netCharged("card-2")).isEqualTo(Money.of("232.32"));
    }

    @Test
    @DisplayName("A guest whose check-out payment got no answer can still check out, even if the bill has grown since")
    void checkOutWorksAfterAnUnansweredPayment() {
        // Given
        Booking booking = checkedIn("DBL", MONDAY_NIGHT);
        hotel.runNightAudit();
        flaky.loseNextAnswer();
        catchThrowable(() -> hotel.checkOut(booking.id()));
        hotel.postCharge(booking.id(), "Coffee", Money.of("3.50"));

        // When
        Receipt receipt = hotel.checkOut(booking.id());
        hotel.runNightAudit();

        // Then
        assertThat(receipt.paidAtCheckOut()).isEqualTo(Money.of("113.50"));
        assertThat(payments.netCharged(card(booking))).isEqualTo(Money.of("113.50"));
    }

    @Test
    @DisplayName("A cancellation stands even if the payment provider does not answer, and is settled later")
    void aCancellationStandsWhenTheProviderDoesNotAnswer() {
        // Given
        Booking free = confirmed("DBL", WEEKEND, RatePlan.FLEXIBLE);
        Booking late = confirmed("DBL", MONDAY_NIGHT, RatePlan.FLEXIBLE);

        // When
        flaky.loseNextAnswer();
        hotel.cancel(free.id());
        flaky.loseNextAnswer();
        hotel.cancel(late.id());
        hotel.runNightAudit();

        // Then
        assertThat(List.of(free, late)).extracting(Booking::status).containsOnly(BookingStatus.CANCELLED);
        assertThat(payments.openHolds(card(free))).isZero();
        assertThat(payments.netCharged(card(late))).isEqualTo(Money.of("110.00"));
        assertThat(hotel.roomsLeft("DBL", WEEKEND)).isEqualTo(3);
    }

    @Test
    @DisplayName("The night audit reports a payment the provider has not confirmed, until it is")
    void theAuditReportsUnconfirmedPayments() {
        // Given: a guest who never comes
        Booking booking = confirmed("DBL", MONDAY_NIGHT, RatePlan.FLEXIBLE);
        flaky.loseNextAnswer();

        // When
        AuditReport monday = hotel.runNightAudit();
        AuditReport tuesday = hotel.runNightAudit();

        // Then
        assertThat(monday.noShows()).containsExactly(booking.id());
        assertThat(monday.failures()).containsExactly("Payments the provider has not confirmed: 1");
        assertThat(tuesday.failures()).isEmpty();
        assertThat(payments.netCharged(card(booking))).isEqualTo(Money.of("110.00"));
    }

    @Test
    @DisplayName("A date change whose card hold got no answer leaves one hold on the card, not two")
    void anUnansweredDateChangeLeavesOneCardHold() {
        // Given
        Booking booking = confirmed("DBL", THURSDAY_TO_SATURDAY, RatePlan.FLEXIBLE);
        flaky.loseNextAnswer();
        catchThrowable(() -> hotel.changeDates(booking.id(), WEEKEND));

        // When
        hotel.changeDates(booking.id(), WEEKEND);
        hotel.runNightAudit();

        // Then
        assertThat(booking.stay()).isEqualTo(WEEKEND);
        assertThat(payments.openHolds(card(booking))).isEqualTo(1);
    }

    @Test
    @DisplayName("A mail server that is down cannot undo a cancellation or free its room twice")
    void aFailingMessageDoesNotFreeTheRoomTwice() {
        // Given
        Booking booking = confirmed("DBL", WEEKEND, RatePlan.FLEXIBLE);
        confirmed("DBL", WEEKEND, RatePlan.FLEXIBLE);
        notifier.goDown();

        // When
        catchThrowable(() -> hotel.cancel(booking.id()));
        catchThrowable(() -> hotel.cancel(booking.id()));

        // Then
        assertThat(booking.status()).isEqualTo(BookingStatus.CANCELLED);
        assertThat(hotel.sold("DBL", WEEKEND.checkIn())).isEqualTo(1);
    }

    @Test
    @DisplayName("A hold for tonight cannot be confirmed once the night audit has closed that night")
    void aHoldForANightThatIsOverExpires() {
        // Given
        Booking booking = hold("DBL", MONDAY_NIGHT, RatePlan.NON_REFUNDABLE);
        hotel.runNightAudit();

        // When / Then
        assertThatThrownBy(() -> hotel.confirm(booking.id(), "card-1"))
                .hasMessage("Your hold has expired; please search again");
        assertThat(payments.netCharged("card-1")).isEqualTo(Money.ZERO);
    }

    // ---------------------------------------------------------------- helpers

    private HotelService newHotel(int doubleOverbookingPercent) {
        PricingEngine pricing = new PricingEngine(List.of(
                new WeekendRule(Set.of(DayOfWeek.FRIDAY, DayOfWeek.SATURDAY), 20),
                new OccupancyRule(List.of(new OccupancyRule.Step(50, 10), new OccupancyRule.Step(80, 25)))), 10);
        HotelService service = new HotelService(HotelSettings.defaults("Harbourlight Hotel", LISBON), clock, pricing,
                flaky, notifier, RoomAssigner.preferencesFirst());
        service.addRoomType(new RoomType("DBL", "Double", 2, Money.of("100.00"), 1), doubleOverbookingPercent);
        service.addRoomType(new RoomType("ACC", "Accessible Double", 2, Money.of("100.00"), 1), 0);
        service.addRoomType(new RoomType("STE", "Suite", 4, Money.of("250.00"), 2), 0);
        service.addRoom("101", 1, "DBL", Feature.QUIET);
        service.addRoom("102", 1, "DBL", Feature.SEA_VIEW);
        service.addRoom("103", 1, "DBL");
        service.addRoom("104", 1, "ACC");
        service.addRoom("201", 2, "STE", Feature.SEA_VIEW, Feature.BATHTUB);
        return service;
    }

    private Booking hold(String type, DateRange stay, RatePlan plan) {
        return hotel.hold(HoldRequest.of("request-" + requests.incrementAndGet(), MIRA, type, stay, plan));
    }

    private Booking confirmed(String type, DateRange stay, RatePlan plan) {
        Booking booking = hold(type, stay, plan);
        return hotel.confirm(booking.id(), card(booking));
    }

    private Booking confirmedPreferring(String type, DateRange stay, Feature... preferences) {
        Booking booking = hotel.hold(HoldRequest.of("request-" + requests.incrementAndGet(), MIRA, type, stay,
                RatePlan.FLEXIBLE).preferring(preferences));
        return hotel.confirm(booking.id(), card(booking));
    }

    private Booking checkedIn(String type, DateRange stay) {
        Booking booking = confirmed(type, stay, RatePlan.FLEXIBLE);
        hotel.checkIn(booking.id());
        return booking;
    }

    private void randomStep(Random random, List<String> ids, LocalDate first) {
        LocalDate checkIn = first.plusDays(random.nextInt(6));
        DateRange stay = new DateRange(checkIn, checkIn.plusDays(1 + random.nextInt(3)));
        String someone = ids.isEmpty() ? null : ids.get(random.nextInt(ids.size()));
        switch (random.nextInt(4)) {
            case 0 -> ids.add(hold("DBL", stay, RatePlan.FLEXIBLE).id());
            case 1 -> {
                if (someone != null) {
                    hotel.confirm(someone, "card-" + someone);
                }
            }
            case 2 -> {
                if (someone != null) {
                    hotel.changeDates(someone, stay);
                }
            }
            default -> {
                if (someone != null) {
                    hotel.cancel(someone);
                }
            }
        }
    }

    private static String card(Booking booking) {
        return "card-" + booking.id();
    }
}
