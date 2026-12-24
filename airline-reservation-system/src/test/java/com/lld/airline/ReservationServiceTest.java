package com.lld.airline;

import com.lld.airline.flight.BucketAvailability;
import com.lld.airline.flight.CabinInventory;
import com.lld.airline.flight.FlightInventory;
import com.lld.airline.flight.FlightStatus;
import com.lld.airline.flight.OverbookingPolicy;
import com.lld.airline.model.Cabin;
import com.lld.airline.model.Money;
import com.lld.airline.model.Tier;
import com.lld.airline.model.Traveler;
import com.lld.airline.reservation.BookingRequest;
import com.lld.airline.reservation.BookingStatus;
import com.lld.airline.reservation.BookingView;
import com.lld.airline.reservation.ReservationService;
import com.lld.airline.reservation.TicketNumbers;
import com.lld.airline.search.Itinerary;
import com.lld.airline.search.SearchRequest;
import com.lld.airline.support.TestAirline;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.SplittableRandom;
import java.util.concurrent.Callable;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.stream.IntStream;

import static com.lld.airline.support.TestAirline.ANY_PRICE;
import static com.lld.airline.support.TestAirline.DAY;
import static com.lld.airline.support.TestAirline.START;
import static com.lld.airline.support.TestAirline.adult;
import static com.lld.airline.support.TestAirline.child;
import static com.lld.airline.support.TestAirline.infant;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.assertj.core.api.Assertions.catchThrowable;

class ReservationServiceTest {

    private static final String F101 = "101/2026-12-20";
    private static final String F102 = "102/2026-12-20";
    private static final String F201 = "201/2026-12-20";
    private static final String F202 = "202/2026-12-20";
    private static final String F203 = "203/2026-12-20";
    private static final String F301 = "301/2026-12-20";
    private static final String F501 = "501/2026-12-27";

    private TestAirline airline;
    private ReservationService reservations;

    @BeforeEach
    void openTheAirline() {
        airline = new TestAirline();
        reservations = airline.reservations;
        airline.flight("101", airline.sfo, airline.jfk, "08:00", Duration.ofMinutes(330));
        airline.flight("102", airline.sfo, airline.jfk, "13:00", Duration.ofMinutes(330));
        airline.flight("201", airline.sfo, airline.ord, "07:00", Duration.ofHours(4));
        airline.flight("202", airline.ord, airline.jfk, "14:30", Duration.ofHours(2));
        airline.flight("203", airline.ord, airline.jfk, "13:30", Duration.ofHours(2));
        airline.flight("301", airline.jfk, airline.lhr, "19:00", Duration.ofHours(7));
        airline.flight("501", airline.jfk, airline.sfo, LocalDateTime.of(2026, 12, 27, 10, 0), Duration.ofMinutes(390),
                TestAirline.tiny(), OverbookingPolicy.none());
    }

    @Test
    @DisplayName("Search prices the whole party: children pay 75% of the fare, lap infants 10% and no taxes")
    void searchPricesTheWholeParty() {
        // Given
        List<Traveler> family = List.of(adult("Ann"), child("Kim"), infant("Ivy"));

        // When
        List<Itinerary> trips = reservations.search(new SearchRequest("SFO", "JFK", DAY, Cabin.ECONOMY, family));

        // Then
        assertThat(trips).extracting(Itinerary::flightIds).containsExactly(List.of(F101), List.of(F102), List.of(F201, F202));
        assertThat(trips.getFirst().baseFare()).isEqualTo(Money.of("185.00"));
        assertThat(trips.getFirst().taxes()).isEqualTo(Money.of("50.00"));
        assertThat(trips.getFirst().legs().getFirst().fareClass()).isEqualTo('Q');
        assertThat(trips.getFirst().legs().getFirst().seatsLeft()).isEqualTo(2);
        assertThat(trips.getLast().total()).isEqualTo(Money.of("470.00"));
    }

    @Test
    @DisplayName("A connecting booking holds seats on every flight or on none")
    void aBookingHoldsEveryFlightOrNone() {
        // Given
        airline.book(adults(9), F202);
        airline.book(adults(3), F202);

        // When / Then
        assertThatThrownBy(() -> airline.book(List.of(adult("Ann")), F201, F202))
                .hasMessage("Flight 202 has no seats left in Economy for 1 traveller");
        assertThat(sold(F201)).isZero();
        assertThat(reservations.check()).isEmpty();
    }

    @Test
    @DisplayName("When many people race for the last seat on a connection, one gets both flights and the rest get nothing")
    void oneBuyerGetsTheLastSeatOnAConnection() throws Exception {
        // Given
        airline.book(adults(9), F202);
        airline.book(adults(2), F202);

        // When
        List<Boolean> outcomes = race(8, i -> {
            airline.book(List.of(adult("Racer " + i)), F201, F202);
            return true;
        });

        // Then
        assertThat(outcomes).containsOnlyOnce(true);
        assertThat(sold(F201)).isEqualTo(1);
        assertThat(sold(F202)).isEqualTo(12);
        assertThat(reservations.check()).isEmpty();
    }

    @Test
    @DisplayName("If the fare rose since the quote, booking is refused with the new price, and goes through once accepted")
    void aPriceRiseIsRefusedUntilAccepted() {
        // Given
        Itinerary quote = reservations.search(new SearchRequest("SFO", "JFK", DAY, Cabin.ECONOMY, List.of(adult("Ann")))).getFirst();
        airline.book(adults(2), F101);
        BookingRequest request = BookingRequest.of("ann-1", quote, List.of(adult("Ann")));

        // When
        Throwable refused = catchThrowable(() -> reservations.book(request));

        // Then
        assertThat(quote.total()).isEqualTo(Money.of("125.00"));
        assertThat(refused).isInstanceOf(PriceChangedException.class).hasMessage("The price changed: this now costs 165.00");
        Money newPrice = ((PriceChangedException) refused).newAmount();
        BookingView booking = reservations.book(request.accepting(newPrice));
        assertThat(booking.status()).isEqualTo(BookingStatus.HELD);
        assertThat(booking.total()).isEqualTo(Money.of("165.00"));
        assertThat(booking.segment(F101).fareClass()).isEqualTo('K');
    }

    @Test
    @DisplayName("If the fare fell since the quote, the traveller simply pays less")
    void aLowerPriceIsHonoured() {
        // Given
        BookingView blocker = airline.book(adults(2), F101);
        Itinerary quote = reservations.search(new SearchRequest("SFO", "JFK", DAY, Cabin.ECONOMY, List.of(adult("Ann")))).stream()
                .filter(trip -> trip.flightIds().equals(List.of(F101))).findFirst().orElseThrow();
        reservations.cancel(blocker.locator());

        // When
        BookingView booking = reservations.book(BookingRequest.of("ann-1", quote, List.of(adult("Ann"))));

        // Then
        assertThat(quote.total()).isEqualTo(Money.of("165.00"));
        assertThat(booking.total()).isEqualTo(Money.of("125.00"));
        assertThat(booking.segment(F101).fareClass()).isEqualTo('Q');
    }

    @Test
    @DisplayName("Retrying a request with the same key returns the same booking, even when the retries arrive at once")
    void aRetriedRequestReturnsTheSameBooking() throws Exception {
        // Given
        BookingRequest request = new BookingRequest("k1", List.of(F101), Cabin.ECONOMY, List.of(adult("Ann")), ANY_PRICE);

        // When
        List<String> locators = race(8, i -> reservations.book(request).locator());

        // Then
        assertThat(Set.copyOf(locators)).hasSize(1);
        assertThat(sold(F101)).isEqualTo(1);
        assertThatThrownBy(() -> reservations.book(new BookingRequest("k1", List.of(F102), Cabin.ECONOMY, List.of(adult("Ann")), ANY_PRICE)))
                .hasMessage("Request key k1 was already used for a different request");
    }

    @Test
    @DisplayName("An unpaid hold expires after 20 minutes and its seats go back on sale; paying too late is refused")
    void anUnpaidHoldExpires() {
        // Given
        BookingView ann = airline.book(List.of(adult("Ann")), F101);
        airline.clock.advance(Duration.ofMinutes(21));
        BookingView bob = airline.book(List.of(adult("Bob")), F101);

        // When
        int expired = reservations.expireHolds();

        // Then
        assertThat(ann.holdUntil()).isEqualTo(START.plus(Duration.ofMinutes(20)));
        assertThat(expired).isEqualTo(1);
        assertThat(reservations.booking(ann.locator()).status()).isEqualTo(BookingStatus.EXPIRED);
        assertThat(sold(F101)).isEqualTo(1);
        assertThat(airline.notifier.about(ann.locator())).contains("Booking " + ann.locator() + " was not paid in time; its seats were released");
        airline.clock.advance(Duration.ofMinutes(21));
        assertThatThrownBy(() -> reservations.pay(bob.locator()))
                .hasMessage("The hold on booking " + bob.locator() + " has expired; please book again");
        assertThat(reservations.booking(bob.locator()).status()).isEqualTo(BookingStatus.EXPIRED);
        assertThat(sold(F101)).isZero();
    }

    @Test
    @DisplayName("A declined payment leaves the booking held; a second try issues one valid ticket per traveller and charges once")
    void aDeclinedPaymentKeepsTheHold() {
        // Given
        BookingView booking = airline.book(List.of(adult("Ann"), child("Kim")), F101);
        airline.payments.declineNext(1);

        // When
        Throwable declined = catchThrowable(() -> reservations.pay(booking.locator()));

        // Then
        assertThat(declined).hasMessage("The payment was declined; booking " + booking.locator() + " stays held until 2026-12-01 00:20 UTC");
        assertThat(reservations.booking(booking.locator()).status()).isEqualTo(BookingStatus.HELD);
        BookingView paid = reservations.pay(booking.locator());
        assertThat(paid.status()).isEqualTo(BookingStatus.TICKETED);
        assertThat(paid.tickets()).containsOnlyKeys("P1", "P2").allSatisfy((passenger, ticket) -> assertThat(TicketNumbers.valid(ticket)).isTrue());
        assertThat(reservations.pay(booking.locator()).tickets()).isEqualTo(paid.tickets());
        assertThat(airline.payments.charges()).containsExactly(Money.of("225.00"));
    }

    @Test
    @DisplayName("A hold cannot expire while its payment is running")
    void aRunningPaymentFreezesTheHold() {
        // Given
        BookingView booking = airline.book(List.of(adult("Ann")), F101);
        AtomicInteger expiredDuringPayment = new AtomicInteger(-1);
        airline.payments.duringCharge(() -> {
            airline.clock.advance(Duration.ofMinutes(30));
            expiredDuringPayment.set(reservations.expireHolds());
        });

        // When
        BookingView paid = reservations.pay(booking.locator());

        // Then
        assertThat(expiredDuringPayment.get()).isZero();
        assertThat(paid.status()).isEqualTo(BookingStatus.TICKETED);
        assertThat(reservations.check()).isEmpty();
    }

    @Test
    @DisplayName("When the payment provider does not answer, the booking keeps its seats and the same payment is retried, so nobody is charged twice")
    void anUnansweredPaymentIsRetriedWithTheSameKey() {
        // Given
        BookingView ann = airline.book(List.of(adult("Ann")), F101);
        BookingView bob = airline.book(List.of(adult("Bob")), F102);
        airline.payments.timeOutNext(true);
        Throwable annLost = catchThrowable(() -> reservations.pay(ann.locator()));
        airline.payments.timeOutNext(false);
        Throwable bobUnreached = catchThrowable(() -> reservations.pay(bob.locator()));
        BookingStatus inDoubt = reservations.booking(ann.locator()).status();
        airline.clock.advance(Duration.ofMinutes(30));

        // When
        BookingView annRetried = reservations.pay(ann.locator());
        reservations.expireHolds();

        // Then
        assertThat(annLost).hasMessage("The payment provider did not answer; booking " + ann.locator()
                + " keeps its seats while the same payment is retried, so it cannot be charged twice");
        assertThat(bobUnreached).isInstanceOf(ReservationException.class);
        assertThat(inDoubt).isEqualTo(BookingStatus.PAYMENT_PENDING);
        assertThat(annRetried.status()).as("the provider's first answer").isEqualTo(BookingStatus.TICKETED);
        assertThat(reservations.booking(bob.locator()).status()).as("retried by the sweeper").isEqualTo(BookingStatus.TICKETED);
        assertThat(airline.payments.charges()).containsExactly(Money.of("125.00"), Money.of("125.00"));
        assertThat(reservations.check()).isEmpty();
    }

    @Test
    @DisplayName("If the provider's answer comes after check-in has closed, the traveller cannot fly any more: the charge is refunded")
    void aPaymentConfirmedTooLateIsRefunded() {
        // Given
        airline.before(F101, Duration.ofHours(2));
        BookingView ann = airline.book(List.of(adult("Ann")), F101);
        airline.payments.timeOutNext(false);
        Throwable unanswered = catchThrowable(() -> reservations.pay(ann.locator()));
        airline.before(F101, Duration.ofMinutes(30));

        // When
        reservations.expireHolds();

        // Then
        assertThat(unanswered).isInstanceOf(ReservationException.class);
        assertThat(reservations.booking(ann.locator()).status()).isEqualTo(BookingStatus.EXPIRED);
        assertThat(airline.payments.charges()).containsExactly(Money.of("225.00"));
        assertThat(airline.payments.refunds()).containsExactly(Money.of("225.00"));
        assertThat(sold(F101)).isZero();
        assertThat(reservations.check()).isEmpty();
    }

    @Test
    @DisplayName("If the airline cancels a flight while its payment runs, the trip moves to another flight, or the charge is refunded")
    void aCancellationDuringPaymentMovesTheTripOrRefunds() {
        // Given
        BookingView ann = airline.book(List.of(adult("Ann")), F301);
        BookingView bob = airline.book(List.of(adult("Bob")), F101);
        airline.payments.duringCharge(() -> airline.disruptions.cancelFlight(F301, "a strike"));

        // When
        Throwable refused = catchThrowable(() -> reservations.pay(ann.locator()));
        airline.payments.duringCharge(() -> airline.disruptions.cancelFlight(F101, "a storm"));
        BookingView moved = reservations.pay(bob.locator());

        // Then
        assertThat(refused).hasMessage("Booking " + ann.locator() + " was cancelled while the payment ran; any charge was refunded");
        BookingView cancelled = reservations.booking(ann.locator());
        assertThat(cancelled.status()).isEqualTo(BookingStatus.CANCELLED);
        assertThat(cancelled.paid()).isEqualTo(Money.of("125.00"));
        assertThat(cancelled.refunded()).isEqualTo(Money.of("125.00"));
        assertThat(moved.status()).isEqualTo(BookingStatus.TICKETED);
        assertThat(moved.flightIds()).containsExactly(F102);
        assertThat(airline.payments.charges()).containsExactly(Money.of("125.00"), Money.of("125.00"));
        assertThat(airline.payments.refunds()).containsExactly(Money.of("125.00"));
        assertThat(reservations.check()).isEmpty();
    }

    @Test
    @DisplayName("Lap infants take no seat but count against the aircraft's infant limit, and children need an adult")
    void lapInfantsCountAgainstTheInfantLimit() {
        // Given
        airline.book(List.of(adult("Ann"), infant("Ivy")), F101);

        // When
        airline.book(List.of(adult("Bob"), infant("Ian")), F101);

        // Then
        assertThat(sold(F101)).isEqualTo(2);
        assertThat(airline.catalog.flight(F101).infants()).isEqualTo(2);
        assertThatThrownBy(() -> airline.book(List.of(adult("Carl"), infant("Isla")), F101))
                .hasMessage("Flight 101 has no room for another infant");
        assertThatThrownBy(() -> airline.book(List.of(child("Kim")), F101))
                .hasMessage("Children under 12 must travel with an adult");
    }

    @Test
    @DisplayName("An infant who turns two during the trip pays a child fare and gets a seat on the way home")
    void anInfantWhoTurnsTwoNeedsASeatHome() {
        // Given
        Traveler toddler = new Traveler("Mia", LocalDate.of(2024, 12, 25), Tier.NONE);

        // When
        BookingView booking = airline.book(List.of(adult("Ann"), toddler), F101, F501);

        // Then
        assertThat(booking.total()).isEqualTo(Money.of("360.00"));
        assertThat(sold(F101)).isEqualTo(1);
        assertThat(sold(F501)).isEqualTo(2);
        assertThat(airline.catalog.flight(F101).infants()).isEqualTo(1);
        assertThat(airline.catalog.flight(F501).infants()).isZero();
    }

    @Test
    @DisplayName("A trip's flights must connect: the same airport, time to change planes, and no flight twice")
    void aTripMustConnect() {
        // Given
        List<Traveler> ann = List.of(adult("Ann"));

        // When
        BookingView longWay = airline.book(ann, F101, F301);

        // Then
        assertThat(longWay.flightIds()).containsExactly(F101, F301);
        assertThatThrownBy(() -> airline.book(ann, F101, F201)).hasMessage("Flight 201 does not leave from JFK, where flight 101 lands");
        assertThatThrownBy(() -> airline.book(ann, F201, F203)).hasMessage("The connection at ORD is shorter than the 50 minute minimum");
        assertThatThrownBy(() -> airline.book(ann, F101, F101)).hasMessage("A flight appears twice in this trip");
    }

    @Test
    @DisplayName("Sales close an hour before departure, and a hold never outlives them")
    void salesCloseAnHourBeforeDeparture() {
        // Given
        airline.before(F101, Duration.ofMinutes(70));
        BookingView late = airline.book(List.of(adult("Ann")), F101);
        airline.before(F101, Duration.ofMinutes(59));

        // When
        List<Itinerary> trips = reservations.search(new SearchRequest("SFO", "JFK", DAY, Cabin.ECONOMY, List.of(adult("Bob"))));

        // Then
        assertThat(late.holdUntil()).isEqualTo(airline.catalog.flight(F101).flight().departure().minus(Duration.ofHours(1)));
        assertThat(trips).extracting(Itinerary::flightIds).containsExactly(List.of(F102));
        assertThatThrownBy(() -> airline.book(List.of(adult("Bob")), F101)).hasMessage("Sales for flight 101 have closed");
    }

    @Test
    @DisplayName("Seat choices stay in the booked cabin, keep exit rows for adults without a lap infant, and give up the old seat")
    void seatSelectionFollowsTheRules() {
        // Given
        BookingView family = airline.book(List.of(adult("Ann"), child("Kim"), adult("Bob"), infant("Ivy")), F101);
        BookingView carl = airline.book(List.of(adult("Carl")), F101);
        String locator = family.locator();

        // When
        reservations.selectSeat(locator, F101, "P3", "3A");
        BookingView moved = reservations.selectSeat(locator, F101, "P3", "3B");

        // Then
        assertThat(moved.seatOf(F101, "P3")).isEqualTo("3B");
        assertThat(reservations.takenSeats(F101)).containsExactly("3B");
        assertThatThrownBy(() -> reservations.selectSeat(locator, F101, "P1", "1A")).hasMessage("Seat 1A is not in Economy");
        assertThatThrownBy(() -> reservations.selectSeat(locator, F101, "P1", "9Z")).hasMessage("Seat 9Z does not exist on flight 101");
        assertThatThrownBy(() -> reservations.selectSeat(locator, F101, "P2", "3C"))
                .hasMessage("Exit row seats are for adults of 15 or older without a lap infant");
        assertThatThrownBy(() -> reservations.selectSeat(locator, F101, "P1", "3C")).as("Ann holds Ivy")
                .hasMessage("Exit row seats are for adults of 15 or older without a lap infant");
        assertThatThrownBy(() -> reservations.selectSeat(locator, F101, "P4", "2A")).hasMessage("Ivy travels on a lap and has no seat");
        assertThatThrownBy(() -> reservations.selectSeat(carl.locator(), F101, "P1", "3B")).hasMessage("Seat 3B on flight 101 is taken");
    }

    @Test
    @DisplayName("Two people choosing the same seat at the same moment cannot both get it")
    void twoPeopleCannotGetTheSameSeat() throws Exception {
        // Given
        List<String> locators = IntStream.range(0, 8).mapToObj(i -> airline.book(List.of(adult("Person " + i)), F101).locator()).toList();

        // When
        List<Boolean> outcomes = race(8, i -> {
            reservations.selectSeat(locators.get(i), F101, "P1", "2A");
            return true;
        });

        // Then
        assertThat(outcomes).containsOnlyOnce(true);
        assertThat(reservations.takenSeats(F101)).containsExactly("2A");
        assertThat(reservations.check()).isEmpty();
    }

    @Test
    @DisplayName("When a seat comes back, the waitlist clears the best status first and gives it a day to pay")
    void theWaitlistClearsBestStatusFirst() {
        // Given
        BookingView dan = airline.book(List.of(adult("Dan")), F101);
        airline.book(List.of(adult("Eve")), F101);
        BookingView ann = reservations.joinWaitlist(request("w-ann", adult("Ann"), F101), 'Q');
        airline.clock.advance(Duration.ofMinutes(1));
        BookingView bob = reservations.joinWaitlist(request("w-bob", adult("Bob", Tier.GOLD), F101), 'Q');
        List<String> before = reservations.waitlist(F101);

        // When
        reservations.cancel(dan.locator());

        // Then
        assertThat(ann.status()).isEqualTo(BookingStatus.WAITLISTED);
        assertThat(ann.total()).isEqualTo(Money.of("125.00"));
        assertThat(before).containsExactly(bob.locator(), ann.locator());
        BookingView cleared = reservations.booking(bob.locator());
        assertThat(cleared.status()).isEqualTo(BookingStatus.HELD);
        assertThat(cleared.holdUntil()).isEqualTo(Instant.parse("2026-12-02T00:01:00Z"));
        assertThat(reservations.booking(ann.locator()).status()).isEqualTo(BookingStatus.WAITLISTED);
        assertThat(reservations.waitlist(F101)).containsExactly(ann.locator());
        assertThat(airline.notifier.about(bob.locator()))
                .contains("Booking " + bob.locator() + " cleared the waitlist: pay 125.00 by 2026-12-02 00:01 UTC to keep it");
    }

    @Test
    @DisplayName("Joining a waitlist needs a class that exists, is still sold, and is full on some flight")
    void theWaitlistIsOnlyForFullClasses() {
        // Given
        BookingRequest request = request("w-ann", adult("Ann"), F101);

        // When / Then
        assertThatThrownBy(() -> reservations.joinWaitlist(request, 'Q')).hasMessage("Class Q has seats on every flight: book it instead");
        assertThatThrownBy(() -> reservations.joinWaitlist(request, 'Z')).hasMessage("Flight 101 has no class Z in Economy");
        airline.before(F101, Duration.ofDays(13));
        assertThatThrownBy(() -> reservations.joinWaitlist(request, 'Q')).hasMessage("Class Q is no longer sold for flight 101");
    }

    @Test
    @DisplayName("A waitlist request ends as soon as its class stops selling, rather than waiting for a seat it can never get")
    void aWaitlistRequestEndsWhenItsClassStopsSelling() {
        // Given
        airline.bookAndPay(adults(2), F101);
        BookingView ann = reservations.joinWaitlist(request("w-ann", adult("Ann"), F101), 'Q');
        airline.before(F101, Duration.ofDays(15));
        reservations.expireHolds();
        BookingStatus fifteenDaysOut = reservations.booking(ann.locator()).status();
        airline.before(F101, Duration.ofDays(13));

        // When
        reservations.expireHolds();

        // Then
        assertThat(fifteenDaysOut).isEqualTo(BookingStatus.WAITLISTED);
        assertThat(reservations.booking(ann.locator()).status()).isEqualTo(BookingStatus.EXPIRED);
        assertThat(reservations.waitlist(F101)).isEmpty();
        assertThat(airline.notifier.about(ann.locator()))
                .contains("Class Q is no longer sold for flight 101, so waitlist request " + ann.locator() + " has ended");
        assertThat(reservations.check()).isEmpty();
    }

    @Test
    @DisplayName("A waitlisted connection clears only when every flight has room in its class")
    void aWaitlistedConnectionClearsOnlyWhenEveryFlightHasRoom() {
        // Given
        BookingView dan = airline.book(List.of(adult("Dan")), F201);
        airline.book(List.of(adult("Eve")), F201);
        BookingView fay = airline.book(List.of(adult("Fay")), F202);
        airline.book(List.of(adult("Gus")), F202);
        BookingView ann = reservations.joinWaitlist(request("w-ann", adult("Ann"), F201, F202), 'Q');
        reservations.cancel(dan.locator());
        BookingStatus afterOneFlightOpened = reservations.booking(ann.locator()).status();

        // When
        reservations.cancel(fay.locator());

        // Then
        assertThat(afterOneFlightOpened).isEqualTo(BookingStatus.WAITLISTED);
        assertThat(reservations.booking(ann.locator()).status()).isEqualTo(BookingStatus.HELD);
        assertThat(soldIn(F201, 'Q')).isEqualTo(2);
        assertThat(soldIn(F202, 'Q')).isEqualTo(2);
        assertThat(reservations.check()).isEmpty();
    }

    @Test
    @DisplayName("Refunds follow the fare: everything within 24 hours of booking, otherwise only taxes unless the fare is refundable")
    void refundsFollowTheFareRules() {
        // Given
        BookingView ann = airline.bookAndPay(List.of(adult("Ann")), F101);
        airline.clock.advance(Duration.ofHours(2));
        BookingView annCancelled = reservations.cancel(ann.locator());
        BookingView bob = airline.bookAndPay(List.of(adult("Bob")), F101);
        airline.clock.advance(Duration.ofDays(2));
        BookingView bobCancelled = reservations.cancel(bob.locator());
        BookingView carl = airline.bookAndPay(Cabin.BUSINESS, List.of(adult("Carl"), adult("Dee")), F101);
        airline.clock.advance(Duration.ofDays(2));

        // When
        BookingView carlCancelled = reservations.cancel(carl.locator());

        // Then
        assertThat(annCancelled.refunded()).as("within 24 hours").isEqualTo(Money.of("125.00"));
        assertThat(bobCancelled.refunded()).as("taxes only").isEqualTo(Money.of("25.00"));
        assertThat(carl.segment(F101).fareClass()).isEqualTo('J');
        assertThat(carlCancelled.refunded()).as("refundable fare").isEqualTo(Money.of("850.00"));
        assertThat(reservations.cancel(carl.locator()).refunded()).isEqualTo(Money.of("850.00"));
        assertThat(airline.payments.refunds()).containsExactly(Money.of("125.00"), Money.of("25.00"), Money.of("850.00"));
        assertThat(sold(F101)).isZero();
    }

    @Test
    @DisplayName("A refund the provider did not answer is still owed: the sweeper sends it again, once")
    void anUnansweredRefundIsSentAgain() {
        // Given
        BookingView ann = airline.bookAndPay(List.of(adult("Ann")), F101);
        airline.payments.timeOutNextRefund();

        // When
        BookingView cancelled = reservations.cancel(ann.locator());
        List<Money> sentAtOnce = airline.payments.refunds();
        reservations.expireHolds();
        reservations.expireHolds();

        // Then
        assertThat(cancelled.status()).isEqualTo(BookingStatus.CANCELLED);
        assertThat(sentAtOnce).isEmpty();
        assertThat(airline.payments.refunds()).containsExactly(Money.of("125.00"));
    }

    @Test
    @DisplayName("A traveller who cancels a flight the airline has just cancelled gets everything back, whatever the fare")
    void cancellingACancelledFlightRefundsEverything() {
        // Given
        BookingView ann = airline.bookAndPay(List.of(adult("Ann")), F201, F202);
        airline.clock.advance(Duration.ofDays(2));
        FlightInventory flight = airline.catalog.flight(F201);
        flight.lock().lock();
        flight.status(FlightStatus.CANCELLED);
        flight.lock().unlock();

        // When
        BookingView cancelled = reservations.cancel(ann.locator());

        // Then
        assertThat(cancelled.refunded()).as("the connecting flight too").isEqualTo(ann.total());
    }

    @Test
    @DisplayName("Random bookings, payments, cancellations, seat choices, waitlists and expiries from many threads, with a flight cancelled in the middle, keep flights and bookings consistent")
    void randomConcurrentUseKeepsTheBooksBalanced() throws Exception {
        // Given
        List<List<String>> trips = List.of(List.of(F101), List.of(F102), List.of(F201, F202), List.of(F101, F301),
                List.of(F201, F202, F301), List.of(F202), List.of(F301));
        List<String> locators = new CopyOnWriteArrayList<>();
        AtomicInteger names = new AtomicInteger();
        AtomicInteger succeeded = new AtomicInteger();
        CountDownLatch underWay = new CountDownLatch(200);
        ExecutorService pool = Executors.newFixedThreadPool(9);
        CountDownLatch start = new CountDownLatch(1);
        List<Future<?>> workers = new ArrayList<>();

        // When
        for (int t = 0; t < 8; t++) {
            long seed = t;
            workers.add(pool.submit(() -> {
                start.await();
                SplittableRandom random = new SplittableRandom(seed);
                for (int i = 0; i < 80; i++) {
                    try {
                        randomStep(random, trips, locators, names);
                        succeeded.incrementAndGet();
                    } catch (ReservationException refused) {
                        // sold out, expired, taken: expected under contention
                    }
                    underWay.countDown();
                }
                return null;
            }));
        }
        workers.add(pool.submit(() -> {
            start.await();
            underWay.await(); // 200 of the 640 steps
            airline.disruptions.cancelFlight(F201, "a storm");
            airline.disruptions.changeAircraft(F202, TestAirline.tiny());
            return null;
        }));
        start.countDown();
        pool.shutdown();
        boolean finished = pool.awaitTermination(60, TimeUnit.SECONDS);

        // Then
        assertThat(finished).as("no deadlock").isTrue();
        for (Future<?> worker : workers) {
            worker.get();
        }
        assertThat(reservations.check()).isEmpty();
        for (FlightInventory flight : airline.catalog.flights()) {
            for (Cabin cabin : Cabin.values()) {
                CabinInventory inventory = flight.cabin(cabin);
                assertThat(inventory.sold()).as(flight.id() + " " + cabin).isLessThanOrEqualTo(inventory.authorized());
            }
        }
        assertThat(succeeded.get()).as("enough steps succeed for the run to mean something").isGreaterThan(200);
    }

    private void randomStep(SplittableRandom random, List<List<String>> trips, List<String> locators, AtomicInteger names) {
        switch (random.nextInt(10)) {
            case 0, 1, 2 -> {
                List<Traveler> party = new ArrayList<>();
                party.add(adult("Adult " + names.incrementAndGet()));
                if (random.nextInt(3) == 0) {
                    party.add(child("Child " + names.incrementAndGet()));
                }
                if (random.nextInt(4) == 0) {
                    party.add(infant("Infant " + names.incrementAndGet()));
                }
                Cabin cabin = random.nextInt(5) == 0 ? Cabin.BUSINESS : Cabin.ECONOMY;
                List<String> trip = trips.get(random.nextInt(trips.size()));
                locators.add(airline.book(cabin, party, trip.toArray(String[]::new)).locator());
            }
            case 3, 4 -> reservations.pay(pick(random, locators));
            case 5 -> reservations.cancel(pick(random, locators));
            case 6 -> {
                BookingView booking = reservations.booking(pick(random, locators));
                if (booking.flightIds().isEmpty()) {
                    throw new ReservationException("nothing to sit on");
                }
                String flightId = booking.flightIds().get(random.nextInt(booking.flightIds().size()));
                String seat = TestAirline.tiny().seats().get(random.nextInt(TestAirline.tiny().seats().size())).code();
                reservations.selectSeat(booking.locator(), flightId, "P" + (1 + random.nextInt(booking.passengers().size())), seat);
            }
            case 7 -> {
                List<String> trip = trips.get(random.nextInt(trips.size()));
                locators.add(reservations.joinWaitlist(new BookingRequest("w" + names.incrementAndGet(), trip, Cabin.ECONOMY,
                        List.of(adult("Waiter " + names.incrementAndGet())), ANY_PRICE), 'Q').locator());
            }
            case 8 -> {
                airline.clock.advance(Duration.ofMinutes(1));
                reservations.expireHolds();
            }
            default -> reservations.availability(trips.get(random.nextInt(trips.size())).getFirst(), Cabin.ECONOMY);
        }
    }

    private static String pick(SplittableRandom random, List<String> locators) {
        if (locators.isEmpty()) {
            throw new ReservationException("no bookings yet");
        }
        return locators.get(random.nextInt(locators.size()));
    }

    private static BookingRequest request(String key, Traveler traveler, String... flightIds) {
        return new BookingRequest(key, List.of(flightIds), Cabin.ECONOMY, List.of(traveler), ANY_PRICE);
    }

    private static List<Traveler> adults(int count) {
        return IntStream.range(0, count).mapToObj(i -> adult("Adult " + i)).toList();
    }

    private int sold(String flightId) {
        return reservations.availability(flightId, Cabin.ECONOMY).stream().mapToInt(BucketAvailability::sold).sum();
    }

    private int soldIn(String flightId, char fareClass) {
        return reservations.availability(flightId, Cabin.ECONOMY).stream()
                .filter(bucket -> bucket.code() == fareClass).mapToInt(BucketAvailability::sold).sum();
    }

    /** Runs the task on {@code count} threads at once; each result is the task's value, or false/null if it was refused. */
    @SuppressWarnings("unchecked")
    private static <T> List<T> race(int count, IndexedTask<T> task) throws Exception {
        ExecutorService pool = Executors.newFixedThreadPool(count);
        CountDownLatch start = new CountDownLatch(1);
        List<Future<T>> futures = new ArrayList<>();
        for (int i = 0; i < count; i++) {
            int index = i;
            Callable<T> call = () -> {
                start.await();
                try {
                    return task.run(index);
                } catch (ReservationException refused) {
                    return (T) Boolean.FALSE;
                }
            };
            futures.add(pool.submit(call));
        }
        start.countDown();
        List<T> results = new ArrayList<>();
        for (Future<T> future : futures) {
            results.add(future.get(30, TimeUnit.SECONDS));
        }
        pool.shutdown();
        return results;
    }

    @FunctionalInterface
    private interface IndexedTask<T> {
        T run(int index);
    }
}
