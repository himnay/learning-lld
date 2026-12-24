package com.lld.airline;

import com.lld.airline.flight.OverbookingPolicy;
import com.lld.airline.model.Cabin;
import com.lld.airline.model.Money;
import com.lld.airline.model.Tier;
import com.lld.airline.model.Traveler;
import com.lld.airline.network.AircraftType;
import com.lld.airline.reservation.BoardingPass;
import com.lld.airline.reservation.BookingRequest;
import com.lld.airline.reservation.BookingStatus;
import com.lld.airline.reservation.BookingView;
import com.lld.airline.reservation.CheckInResult;
import com.lld.airline.reservation.CouponStatus;
import com.lld.airline.reservation.DisruptionReport;
import com.lld.airline.reservation.GateReport;
import com.lld.airline.reservation.ReservationService;
import com.lld.airline.support.TestAirline;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.time.Duration;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.List;
import java.util.stream.IntStream;

import static com.lld.airline.support.TestAirline.ANY_PRICE;
import static com.lld.airline.support.TestAirline.DAY;
import static com.lld.airline.support.TestAirline.adult;
import static com.lld.airline.support.TestAirline.child;
import static com.lld.airline.support.TestAirline.infant;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.assertj.core.api.Assertions.tuple;

class AirportOperationsTest {

    private static final String F101 = "101/2026-12-20";
    private static final String F102 = "102/2026-12-20";
    private static final String F201 = "201/2026-12-20";
    private static final String F202 = "202/2026-12-20";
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
        airline.flight("501", airline.jfk, airline.sfo, LocalDateTime.of(2026, 12, 27, 10, 0), Duration.ofMinutes(390),
                TestAirline.tiny(), OverbookingPolicy.none());
    }

    @Test
    @DisplayName("Check-in opens 24 hours before departure, needs a ticket, closes 45 minutes before, and can be repeated")
    void checkInHasAWindow() {
        // Given
        BookingView ann = airline.bookAndPay(List.of(adult("Ann")), F101);
        BookingView bob = airline.book(List.of(adult("Bob")), F101);
        BookingView carl = airline.bookAndPay(List.of(adult("Carl")), F101);
        assertThatThrownBy(() -> airline.departures.checkIn(ann.locator(), F101))
                .hasMessage("Check-in for flight 101 opens at 2026-12-19 16:00 UTC");
        airline.before(F101, Duration.ofHours(23));

        // When
        CheckInResult checkedIn = airline.departures.checkIn(ann.locator(), F101);

        // Then
        assertThat(checkedIn.boardingPasses()).extracting(BoardingPass::seat, BoardingPass::group, BoardingPass::sequence)
                .containsExactly(tuple("2A", 4, 1));
        assertThat(airline.departures.checkIn(ann.locator(), F101)).isEqualTo(checkedIn);
        assertThatThrownBy(() -> airline.departures.checkIn(bob.locator(), F101))
                .hasMessage("Pay for booking " + bob.locator() + " before checking in");
        assertThatThrownBy(() -> reservations.selectSeat(ann.locator(), F101, "P1", "2B"))
                .hasMessage("Seats on flight 101 cannot be changed after check-in");
        airline.before(F101, Duration.ofMinutes(44));
        assertThatThrownBy(() -> airline.departures.checkIn(carl.locator(), F101)).hasMessage("Check-in for flight 101 has closed");
    }

    @Test
    @DisplayName("Check-in seats a family side by side, keeps it out of exit rows, and boards it with its best status")
    void checkInSeatsTheFamilyTogether() {
        // Given
        BookingView dan = airline.bookAndPay(List.of(adult("Dan")), F101);
        reservations.selectSeat(dan.locator(), F101, "P1", "2A");
        BookingView family = airline.bookAndPay(List.of(adult("Ann", Tier.GOLD), child("Kim"), infant("Ivy")), F101);
        airline.before(F101, Duration.ofHours(2));

        // When
        CheckInResult result = airline.departures.checkIn(family.locator(), F101);

        // Then
        assertThat(result.waitingForSeats()).isEmpty();
        assertThat(result.boardingPasses()).extracting(BoardingPass::name, BoardingPass::seat, BoardingPass::group)
                .containsExactly(
                        tuple("Ann", "2C", 2),
                        tuple("Kim", "2D", 2),
                        tuple("Ivy", "INF", 2));
    }

    @Test
    @DisplayName("At an oversold gate, the best economy passengers move up to free business seats so nobody is left behind")
    void anOversoldGateUpgradesFirst() {
        // Given
        String flight = airline.flight("601", airline.sfo, airline.jfk, DAY.atTime(9, 0), Duration.ofMinutes(330),
                TestAirline.tiny(), OverbookingPolicy.extraSeats(2));
        List<String> locators = new ArrayList<>();
        for (int i = 1; i <= 14; i++) {
            Traveler traveler = i == 3 ? adult("Gwen", Tier.GOLD) : adult("Passenger " + i);
            locators.add(airline.bookAndPay(List.of(traveler), flight).locator());
        }
        airline.before(flight, Duration.ofHours(2));
        List<CheckInResult> checkIns = locators.stream().map(locator -> airline.departures.checkIn(locator, flight)).toList();
        airline.before(flight, Duration.ofMinutes(15));

        // When
        GateReport report = airline.departures.closeFlight(flight);

        // Then
        assertThat(checkIns.get(11).waitingForSeats()).isEmpty();
        assertThat(checkIns.get(12).waitingForSeats()).containsExactly("Passenger 13");
        assertThat(checkIns.get(13).waitingForSeats()).containsExactly("Passenger 14");
        assertThat(report.upgraded()).containsExactly(locators.get(2), locators.get(9));
        assertThat(report.denied()).isEmpty();
        assertThat(report.boarded()).isEqualTo(14);
        BookingView gwen = reservations.booking(locators.get(2));
        assertThat(gwen.segment(flight).cabin()).isEqualTo(Cabin.BUSINESS);
        assertThat(gwen.seatOf(flight, "P1")).isEqualTo("1A");
        assertThat(reservations.booking(locators.get(12)).seatOf(flight, "P1")).isEqualTo("2C");
        assertThat(reservations.booking(locators.get(13)).seatOf(flight, "P1")).isEqualTo("4B");
        assertThat(airline.notifier.about(locators.get(9))).contains("Good news: you have been upgraded to Business on flight 601");
        assertThat(reservations.check()).isEmpty();
    }

    @Test
    @DisplayName("When nobody can move up, volunteers go first, then the lowest-priority waiting passenger is denied, compensated and rebooked")
    void volunteersGoBeforeAnyoneIsDenied() {
        // Given
        AircraftType small = AircraftType.builder("Small").cabin(Cabin.ECONOMY, 1, 1, "AB|CD").build();
        String flight = airline.flight("701", airline.sfo, airline.jfk, DAY.atTime(9, 0), Duration.ofMinutes(330), small, OverbookingPolicy.extraSeats(2));
        List<String> locators = new ArrayList<>();
        for (int i = 1; i <= 6; i++) {
            Traveler traveler = i == 6 ? adult("Gwen", Tier.GOLD) : adult("Passenger " + i);
            locators.add(airline.bookAndPay(List.of(traveler), flight).locator());
        }
        airline.before(flight, Duration.ofHours(2));
        locators.forEach(locator -> airline.departures.checkIn(locator, flight));
        airline.departures.volunteer(locators.getFirst(), flight);
        airline.before(flight, Duration.ofMinutes(15));

        // When
        GateReport report = airline.departures.closeFlight(flight);

        // Then
        assertThat(report.volunteers()).containsExactly(locators.get(0));
        assertThat(report.denied()).containsExactly(locators.get(4));
        assertThat(report.boarded()).isEqualTo(4);
        assertThat(report.compensation()).isEqualTo(Money.of("600.00"));
        BookingView volunteer = reservations.booking(locators.get(0));
        assertThat(volunteer.flightIds()).containsExactly(F102);
        assertThat(volunteer.compensation()).as("the voucher").isEqualTo(Money.of("300.00"));
        BookingView denied = reservations.booking(locators.get(4));
        assertThat(denied.flightIds()).containsExactly(F102);
        assertThat(denied.compensation()).as("over 3,500 km, but only 4 hours late, so halved").isEqualTo(Money.of("300.00"));
        assertThat(airline.notifier.about(denied.locator())).contains(
                "You were denied boarding on flight 701: you are now on " + F102,
                "Compensation for being denied boarding on flight 701: 300.00");
        assertThat(reservations.booking(locators.get(5)).segment(flight).status()).isEqualTo(CouponStatus.FLOWN);
        assertThat(reservations.check()).isEmpty();
    }

    @Test
    @DisplayName("A passenger denied boarding with no later flight gets a full refund as well as compensation")
    void deniedWithNoLaterFlightIsRefunded() {
        // Given
        AircraftType small = AircraftType.builder("Small").cabin(Cabin.ECONOMY, 1, 1, "AB|CD").build();
        String flight = airline.flight("801", airline.bos, airline.jfk, DAY.atTime(9, 0), Duration.ofMinutes(75), small, OverbookingPolicy.extraSeats(1));
        List<String> locators = IntStream.rangeClosed(1, 5)
                .mapToObj(i -> airline.bookAndPay(List.of(adult("Passenger " + i)), flight).locator()).toList();
        airline.before(flight, Duration.ofHours(2));
        locators.forEach(locator -> airline.departures.checkIn(locator, flight));
        airline.before(flight, Duration.ofMinutes(15));

        // When
        GateReport report = airline.departures.closeFlight(flight);

        // Then
        assertThat(report.denied()).containsExactly(locators.getLast());
        BookingView denied = reservations.booking(locators.getLast());
        assertThat(denied.status()).isEqualTo(BookingStatus.CANCELLED);
        assertThat(denied.refunded()).isEqualTo(Money.of("325.00"));
        assertThat(denied.compensation()).as("under 1,500 km, not rebooked").isEqualTo(Money.of("250.00"));
        assertThat(airline.payments.refunds()).containsExactly(Money.of("325.00"));
        assertThat(reservations.check()).isEmpty();
    }

    @Test
    @DisplayName("A no-show loses the rest of the trip, and the seats freed on later flights clear their waitlists")
    void noShowsLoseTheirOnwardFlights() {
        // Given
        BookingView ann = airline.bookAndPay(List.of(adult("Ann")), F201, F202);
        reservations.selectSeat(ann.locator(), F202, "P1", "2A");
        airline.bookAndPay(adults(7), F202);
        BookingView bob = reservations.joinWaitlist(new BookingRequest("w-bob", List.of(F202), Cabin.ECONOMY, List.of(adult("Bob")), ANY_PRICE), 'M');
        airline.before(F201, Duration.ofMinutes(30));

        // When
        GateReport report = airline.departures.closeFlight(F201);

        // Then
        assertThat(report.noShows()).containsExactly(ann.locator());
        BookingView after = reservations.booking(ann.locator());
        assertThat(after.segment(F201).status()).isEqualTo(CouponStatus.NO_SHOW);
        assertThat(after.segment(F202).status()).isEqualTo(CouponStatus.FORFEITED);
        assertThat(after.segment(F202).active()).isFalse();
        assertThat(reservations.takenSeats(F202)).isEmpty();
        assertThat(reservations.booking(bob.locator()).status()).isEqualTo(BookingStatus.HELD);
        assertThat(airline.notifier.about(ann.locator())).contains("You did not board flight 201, so your later flights were cancelled");
        assertThat(reservations.check()).isEmpty();
    }

    @Test
    @DisplayName("When a flight is cancelled, the best customers get the scarce seats and the rest get a full refund")
    void aCancelledFlightRebooksTheBestCustomersFirst() {
        // Given
        airline.bookAndPay(adults(9), F102);
        airline.bookAndPay(List.of(adult("Xena"), adult("Yuri")), F102);
        BookingView ann = airline.bookAndPay(List.of(adult("Ann")), F101);
        BookingView gwen = airline.bookAndPay(List.of(adult("Gwen", Tier.GOLD)), F101);

        // When
        DisruptionReport report = airline.disruptions.cancelFlight(F101, "a storm");

        // Then
        assertThat(report.rebooked()).containsExactly(gwen.locator());
        assertThat(report.refunded()).containsExactly(ann.locator());
        assertThat(reservations.booking(gwen.locator()).flightIds()).containsExactly(F102);
        BookingView refunded = reservations.booking(ann.locator());
        assertThat(refunded.status()).isEqualTo(BookingStatus.CANCELLED);
        assertThat(refunded.refunded()).as("a non-refundable fare, refunded in full").isEqualTo(Money.of("125.00"));
        assertThat(airline.notifier.about(gwen.locator())).contains("Flight 101 is cancelled (a storm): you are now on " + F102);
        assertThat(airline.notifier.about(ann.locator())).contains("Flight 101 is cancelled (a storm), and no other flight could take you; refund 125.00");
        assertThat(reservations.check()).isEmpty();
    }

    @Test
    @DisplayName("A cancelled first flight reroutes the whole journey and frees the old connection")
    void aCancelledFirstFlightReroutesTheJourney() {
        // Given
        BookingView ann = airline.bookAndPay(List.of(adult("Ann")), F201, F202);

        // When
        airline.disruptions.cancelFlight(F201, "a technical fault");

        // Then
        assertThat(reservations.booking(ann.locator()).flightIds()).containsExactly(F101);
        assertThat(reservations.availability(F202, Cabin.ECONOMY)).allMatch(bucket -> bucket.sold() == 0);
        assertThat(reservations.check()).isEmpty();
    }

    @Test
    @DisplayName("A cancelled connection is replaced from the connecting airport, keeping the first flight")
    void aCancelledConnectionIsReplacedFromTheConnectingAirport() {
        // Given
        String f204 = airline.flight("204", airline.ord, airline.jfk, "16:00", Duration.ofHours(2));
        BookingView ann = airline.bookAndPay(List.of(adult("Ann")), F201, F202);

        // When
        airline.disruptions.cancelFlight(F202, "a crew shortage");

        // Then
        assertThat(reservations.booking(ann.locator()).flightIds()).containsExactly(F201, f204);
        assertThat(reservations.check()).isEmpty();
    }

    @Test
    @DisplayName("Rebooking keeps an onward flight that still goes, with its seat and check-in, even when that flight is full")
    void rebookingKeepsAFullOnwardFlight() {
        // Given
        String f205 = airline.flight("205", airline.sfo, airline.ord, "07:10", Duration.ofHours(4));
        BookingView ann = airline.bookAndPay(List.of(adult("Ann")), F201, F202);
        reservations.selectSeat(ann.locator(), F202, "P1", "2C");
        airline.bookAndPay(adults(8), F202);
        airline.bookAndPay(adults(3), F202);
        airline.bookAndPay(adults(9), F101);
        airline.bookAndPay(adults(3), F101);
        airline.before(F201, Duration.ofHours(3));
        airline.departures.checkIn(ann.locator(), F202);

        // When
        airline.disruptions.cancelFlight(F201, "a technical fault");

        // Then
        BookingView moved = reservations.booking(ann.locator());
        assertThat(moved.flightIds()).containsExactly(f205, F202);
        assertThat(moved.segment(F202).status()).isEqualTo(CouponStatus.CHECKED_IN);
        assertThat(moved.seatOf(F202, "P1")).isEqualTo("2C");
        assertThat(reservations.check()).isEmpty();
    }

    @Test
    @DisplayName("A refund that fails does not stop the airline from looking after everyone else on a cancelled flight")
    void aFailedRefundDoesNotStrandTheOthers() {
        // Given
        BookingView ann = airline.bookAndPay(List.of(adult("Ann", Tier.GOLD)), F501);
        BookingView bob = airline.bookAndPay(List.of(adult("Bob")), F501);
        airline.payments.timeOutNextRefund();

        // When
        DisruptionReport report = airline.disruptions.cancelFlight(F501, "a storm");
        reservations.expireHolds();

        // Then
        assertThat(report.refunded()).containsExactly(ann.locator(), bob.locator());
        assertThat(airline.payments.refunds()).containsExactlyInAnyOrder(Money.of("125.00"), Money.of("125.00"));
        assertThat(reservations.check()).isEmpty();
    }

    @Test
    @DisplayName("Rebooking a cancelled outbound flight keeps the return journey of a round trip")
    void aRoundTripKeepsItsReturn() {
        // Given
        BookingView ann = airline.bookAndPay(List.of(adult("Ann")), F101, F501);

        // When
        airline.disruptions.cancelFlight(F101, "a storm");

        // Then
        assertThat(reservations.booking(ann.locator()).flightIds()).containsExactly(F102, F501);
        assertThat(reservations.check()).isEmpty();
    }

    @Test
    @DisplayName("A smaller aircraft takes away seats that no longer exist; checked-in passengers get new ones at once")
    void aSmallerAircraftTakesAwaySeats() {
        // Given
        AircraftType tinier = AircraftType.builder("Tinier").cabin(Cabin.BUSINESS, 1, 1, "AB").cabin(Cabin.ECONOMY, 2, 3, "AB|CD")
                .exitRows(3).infantLimit(2).build();
        BookingView ann = airline.bookAndPay(List.of(adult("Ann")), F101);
        reservations.selectSeat(ann.locator(), F101, "P1", "4A");
        BookingView bob = airline.bookAndPay(List.of(adult("Bob")), F101);
        reservations.selectSeat(bob.locator(), F101, "P1", "4B");
        BookingView carl = airline.bookAndPay(List.of(adult("Carl")), F101);
        reservations.selectSeat(carl.locator(), F101, "P1", "2A");
        airline.before(F101, Duration.ofHours(2));
        airline.departures.checkIn(bob.locator(), F101);

        // When
        List<String> affected = airline.disruptions.changeAircraft(F101, tinier);

        // Then
        assertThat(affected).containsExactlyElementsOf(List.of(ann.locator(), bob.locator()).stream().sorted().toList());
        assertThat(reservations.booking(ann.locator()).seatOf(F101, "P1")).isNull();
        assertThat(reservations.booking(bob.locator()).seatOf(F101, "P1")).isEqualTo("2B");
        assertThat(reservations.booking(carl.locator()).seatOf(F101, "P1")).isEqualTo("2A");
        assertThat(airline.notifier.about(ann.locator())).contains("Flight 101 now uses a Tinier; please choose your seats again");
        assertThat(airline.notifier.about(bob.locator())).contains("Flight 101 now uses a Tinier; your new seats are 2B");
        assertThat(airline.catalog.flight(F101).cabin(Cabin.ECONOMY).capacity()).isEqualTo(8);
        assertThat(reservations.check()).isEmpty();
    }

    @Test
    @DisplayName("A seat that becomes an exit row on the new aircraft is taken back, so no child is left sitting there")
    void aNewExitRowGivesUpItsSeats() {
        // Given
        AircraftType exitInFront = AircraftType.builder("Exit in front").cabin(Cabin.BUSINESS, 1, 1, "AB")
                .cabin(Cabin.ECONOMY, 2, 4, "AB|CD").exitRows(2).infantLimit(2).build();
        BookingView family = airline.bookAndPay(List.of(adult("Ann"), child("Cleo")), F101);
        airline.before(F101, Duration.ofHours(2));
        airline.departures.checkIn(family.locator(), F101);

        // When
        airline.disruptions.changeAircraft(F101, exitInFront);

        // Then
        assertThat(family.seatOf(F101, "P2")).isNull();
        assertThat(reservations.booking(family.locator()).seatOf(F101, "P2")).startsWith("3");
        assertThat(reservations.check()).isEmpty();
    }

    @Test
    @DisplayName("A trip that has been flown cannot be cancelled")
    void aFlownTripCannotBeCancelled() {
        // Given
        BookingView ann = airline.bookAndPay(List.of(adult("Ann")), F101);
        airline.before(F101, Duration.ofHours(2));
        airline.departures.checkIn(ann.locator(), F101);
        airline.departures.closeFlight(F101);

        // When / Then
        assertThatThrownBy(() -> reservations.cancel(ann.locator()))
                .hasMessage("Booking " + ann.locator() + " has no flights left to cancel");
        assertThat(reservations.booking(ann.locator()).status()).isEqualTo(BookingStatus.TICKETED);
    }

    @Test
    @DisplayName("A bigger aircraft opens seats, and the waitlist clears by itself")
    void aBiggerAircraftClearsTheWaitlist() {
        // Given
        AircraftType bigger = AircraftType.builder("Bigger").cabin(Cabin.BUSINESS, 1, 1, "AB").cabin(Cabin.ECONOMY, 2, 6, "AB|CD")
                .infantLimit(2).build();
        airline.book(adults(9), F101);
        airline.book(List.of(adult("Xena"), adult("Yuri"), adult("Zoe")), F101);
        BookingView ann = reservations.joinWaitlist(new BookingRequest("w-ann", List.of(F101), Cabin.ECONOMY, List.of(adult("Ann")), ANY_PRICE), 'Y');

        // When
        airline.disruptions.changeAircraft(F101, bigger);

        // Then
        assertThat(ann.status()).isEqualTo(BookingStatus.WAITLISTED);
        BookingView cleared = reservations.booking(ann.locator());
        assertThat(cleared.status()).isEqualTo(BookingStatus.HELD);
        assertThat(cleared.total()).isEqualTo(Money.of("325.00"));
        assertThat(reservations.check()).isEmpty();
    }

    @Test
    @DisplayName("Waitlist requests end with their flight: cancelled with it, or expired once its sales close")
    void waitlistsEndWithTheirFlight() {
        // Given
        airline.bookAndPay(List.of(adult("Dan")), F101);
        airline.bookAndPay(List.of(adult("Eve")), F101);
        airline.bookAndPay(adults(8), F102);
        BookingView ann = reservations.joinWaitlist(new BookingRequest("w-ann", List.of(F101), Cabin.ECONOMY, List.of(adult("Ann")), ANY_PRICE), 'Q');
        BookingView bob = reservations.joinWaitlist(new BookingRequest("w-bob", List.of(F102), Cabin.ECONOMY, List.of(adult("Bob")), ANY_PRICE), 'M');

        // When
        DisruptionReport cancelled = airline.disruptions.cancelFlight(F101, "a crew shortage");
        airline.before(F102, Duration.ofMinutes(15));
        airline.departures.closeFlight(F102);

        // Then
        assertThat(cancelled.waitlistEnded()).containsExactly(ann.locator());
        assertThat(reservations.booking(ann.locator()).status()).isEqualTo(BookingStatus.CANCELLED);
        assertThat(reservations.booking(bob.locator()).status()).isEqualTo(BookingStatus.EXPIRED);
        assertThat(airline.notifier.about(bob.locator())).contains("Sales for flight 102 have closed, so waitlist request " + bob.locator() + " has ended");
        assertThatThrownBy(() -> airline.departures.closeFlight(F102)).hasMessage("Flight 102 is not open");
        assertThatThrownBy(() -> airline.disruptions.cancelFlight(F101, "again")).hasMessage("Flight 101 is not scheduled");
        assertThat(reservations.check()).isEmpty();
    }

    private static List<Traveler> adults(int count) {
        return IntStream.range(0, count).mapToObj(i -> adult("Adult " + i)).toList();
    }
}
