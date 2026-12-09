package com.lld.airline;

import com.lld.airline.flight.CabinInventory;
import com.lld.airline.flight.FareBucket;
import com.lld.airline.flight.FareLadder;
import com.lld.airline.flight.Flight;
import com.lld.airline.flight.OverbookingPolicy;
import com.lld.airline.flight.SeatAllocator;
import com.lld.airline.model.Cabin;
import com.lld.airline.model.Money;
import com.lld.airline.model.Passenger;
import com.lld.airline.model.PassengerType;
import com.lld.airline.model.Tier;
import com.lld.airline.model.Traveler;
import com.lld.airline.network.AircraftType;
import com.lld.airline.network.Airport;
import com.lld.airline.network.Seat;
import com.lld.airline.network.SeatPosition;
import com.lld.airline.reservation.Compensation;
import com.lld.airline.reservation.RecordLocators;
import com.lld.airline.reservation.TicketNumbers;
import com.lld.airline.search.ConnectionSearch;
import com.lld.airline.search.Itinerary;
import com.lld.airline.search.SearchRequest;
import com.lld.airline.support.TestAirline;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.SplittableRandom;
import java.util.stream.IntStream;

import static com.lld.airline.support.TestAirline.DAY;
import static com.lld.airline.support.TestAirline.adult;
import static com.lld.airline.support.TestAirline.child;
import static com.lld.airline.support.TestAirline.infant;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.assertj.core.api.Assertions.within;

class ComponentsTest {

    private static final Instant DEPARTURE = Instant.parse("2027-01-10T12:00:00Z");

    @Test
    @DisplayName("Money rounds percentages half up and splits into parts that add up exactly")
    void moneyRoundsAndSplitsExactly() {
        // Given
        Money ten = Money.of("10.00");

        // When
        List<Money> thirds = ten.split(3);

        // Then
        assertThat(thirds).extracting(Money::toString).containsExactly("3.34", "3.33", "3.33");
        assertThat(Money.of("100.00").percent(75)).isEqualTo(Money.of("75.00"));
        assertThat(Money.of("0.05").percent(50)).isEqualTo(Money.of("0.03"));
        assertThat(Money.of("1234.5")).hasToString("1,234.50");
        assertThat(Money.of("-5.00")).hasToString("-5.00");
    }

    @Test
    @DisplayName("A traveller's type comes from their age on the day of each flight")
    void typeComesFromAgeOnTheDayOfTheFlight() {
        // Given
        Passenger toddler = new Passenger("P1", "Mia", LocalDate.of(2024, 12, 25), Tier.NONE);
        Passenger teenager = new Passenger("P2", "Leo", LocalDate.of(2014, 12, 25), Tier.NONE);

        // When
        PassengerType outbound = toddler.typeOn(LocalDate.of(2026, 12, 20));
        PassengerType home = toddler.typeOn(LocalDate.of(2026, 12, 27));

        // Then
        assertThat(outbound).isEqualTo(PassengerType.INFANT);
        assertThat(home).isEqualTo(PassengerType.CHILD);
        assertThat(teenager.typeOn(LocalDate.of(2026, 12, 20))).isEqualTo(PassengerType.CHILD);
        assertThat(teenager.typeOn(LocalDate.of(2026, 12, 26))).isEqualTo(PassengerType.ADULT);
        assertThat(PassengerType.INFANT.needsSeat()).isFalse();
    }

    @Test
    @DisplayName("A party needs an adult, a lap for every infant, at most nine people, and no one twice")
    void partiesFollowTheAgeRules() {
        // Given
        List<Traveler> twoInfants = List.of(adult("Ann"), infant("Ivy"), infant("Ian"));
        List<Traveler> tenAdults = IntStream.range(0, 10).mapToObj(i -> adult("Person " + i)).toList();

        // When / Then
        assertThatThrownBy(() -> Passenger.checkParty(Passenger.from(List.of(child("Kim"))), DAY))
                .hasMessage("Children under 12 must travel with an adult");
        assertThatThrownBy(() -> Passenger.checkParty(Passenger.from(twoInfants), DAY))
                .hasMessage("Each infant needs an adult's lap: 2 infants but 1 adult");
        assertThatThrownBy(() -> Passenger.checkParty(Passenger.from(tenAdults), DAY))
                .hasMessage("A booking holds 1 to 9 travellers");
        assertThatThrownBy(() -> Passenger.checkParty(Passenger.from(List.of(adult("Ann"), adult("ann"))), DAY))
                .hasMessage("The same traveller appears twice: ann");
        assertThatThrownBy(() -> Passenger.checkParty(Passenger.from(List.of(adult("Ann"), infant("Ivy"))), LocalDate.of(2025, 6, 1)))
                .hasMessage("Ivy is born after the flight");
    }

    @Test
    @DisplayName("Distances are great circles, and flight times are instants, so a flight can land before it left in local time")
    void timesAreInstantsAcrossTimeZones() {
        // Given
        Airport jfk = new Airport("JFK", "New York", ZoneId.of("America/New_York"), Duration.ofMinutes(60), 40.6413, -73.7781);
        Airport lhr = new Airport("LHR", "London", ZoneId.of("Europe/London"), Duration.ofMinutes(90), 51.4700, -0.4543);
        Airport syd = new Airport("SYD", "Sydney", ZoneId.of("Australia/Sydney"), Duration.ofMinutes(60), -33.9399, 151.1753);
        Airport lax = new Airport("LAX", "Los Angeles", ZoneId.of("America/Los_Angeles"), Duration.ofMinutes(90), 33.9416, -118.4085);

        // When
        Flight overTheDateLine = Flight.of("901", syd, lax, LocalDateTime.of(2026, 12, 20, 10, 0), Duration.ofMinutes(13 * 60 + 45));

        // Then
        assertThat(jfk.distanceKm(lhr)).isCloseTo(5540, within(30.0));
        assertThat(overTheDateLine.id()).isEqualTo("901/2026-12-20");
        assertThat(overTheDateLine.departure()).isEqualTo(Instant.parse("2026-12-19T23:00:00Z"));
        assertThat(overTheDateLine.localArrival().toLocalDateTime()).isEqualTo(LocalDateTime.of(2026, 12, 20, 4, 45));
        assertThat(overTheDateLine.duration()).isEqualTo(Duration.ofMinutes(13 * 60 + 45));
        assertThatThrownBy(() -> new Airport("JF", "x", ZoneId.of("UTC"), Duration.ZERO, 0, 0))
                .hasMessage("An airport code is three capital letters");
    }

    @Test
    @DisplayName("The seat map knows windows, aisles, middles, exit rows, and which seats are side by side")
    void seatMapsKnowPositionsAndNeighbours() {
        // Given
        AircraftType tiny = TestAirline.tiny();

        // When
        AircraftType wide = AircraftType.builder("Wide").cabin(Cabin.ECONOMY, 10, 10, "ABC|DEFG|HJK").build();

        // Then
        assertThat(tiny.capacity(Cabin.BUSINESS)).isEqualTo(2);
        assertThat(tiny.capacity(Cabin.ECONOMY)).isEqualTo(12);
        assertThat(tiny.infantLimit()).isEqualTo(2);
        assertThat(List.of("2A", "2B", "2C", "2D")).extracting(code -> tiny.seat(code).orElseThrow().position())
                .containsExactly(SeatPosition.WINDOW, SeatPosition.AISLE, SeatPosition.AISLE, SeatPosition.WINDOW);
        assertThat(tiny.seat("3A").orElseThrow().exitRow()).isTrue();
        assertThat(seat(tiny, "2A").adjacentTo(seat(tiny, "2B"))).isTrue();
        assertThat(seat(tiny, "2B").adjacentTo(seat(tiny, "2C"))).as("across the aisle").isFalse();
        assertThat(seat(tiny, "2A").adjacentTo(seat(tiny, "3A"))).isFalse();
        assertThat(List.of("10B", "10C", "10D", "10E", "10K")).extracting(code -> wide.seat(code).orElseThrow().position())
                .containsExactly(SeatPosition.MIDDLE, SeatPosition.AISLE, SeatPosition.AISLE, SeatPosition.MIDDLE, SeatPosition.WINDOW);
        assertThat(wide.infantLimit()).isEqualTo(1);
    }

    @Test
    @DisplayName("Fare classes are nested: the cheapest closes first, and every sale uses up the limits above it")
    void fareClassesAreNested() {
        // Given
        CabinInventory cabin = economy(10);
        Instant now = DEPARTURE.minus(Duration.ofDays(30));

        // When
        cabin.sell(3, 2);

        // Then
        assertThat(available(cabin, now)).containsExactly(8, 5, 2, 0);
        assertThat(cabin.cheapestOpen(1, now, DEPARTURE)).hasValue(2);
        assertThat(cabin.cheapestOpen(3, now, DEPARTURE)).hasValue(1);
        assertThat(cabin.cheapestOpen(9, now, DEPARTURE)).isEmpty();
        cabin.sell(0, 5);
        assertThat(available(cabin, now)).as("a Y sale squeezes every class below it").containsExactly(3, 3, 2, 0);
        cabin.release(3, 2);
        assertThat(available(cabin, now)).containsExactly(5, 5, 4, 2);
        assertThatThrownBy(() -> cabin.release(3, 1)).isInstanceOf(IllegalStateException.class);
    }

    @Test
    @DisplayName("Advance purchase closes the cheap classes as departure nears")
    void advancePurchaseClosesCheapClasses() {
        // Given
        CabinInventory cabin = economy(10);

        // When
        List<Integer> fifteenDaysOut = available(cabin, DEPARTURE.minus(Duration.ofDays(15)));
        List<Integer> thirteenDaysOut = available(cabin, DEPARTURE.minus(Duration.ofDays(13)));
        List<Integer> sixDaysOut = available(cabin, DEPARTURE.minus(Duration.ofDays(6)));

        // Then
        assertThat(fifteenDaysOut).containsExactly(10, 7, 4, 2);
        assertThat(thirteenDaysOut).containsExactly(10, 7, 4, 0);
        assertThat(sixDaysOut).containsExactly(10, 7, 0, 0);
    }

    @Test
    @DisplayName("Binomial overbooking sells extra seats only while the chance of too many passengers stays low")
    void binomialOverbookingKeepsTheRiskLow() {
        // Given
        OverbookingPolicy policy = OverbookingPolicy.binomial(0.9, 0.05);

        // When
        int small = policy.authorized(30);
        int large = policy.authorized(180);

        // Then
        assertThat(small).isEqualTo(31);
        assertThat(OverbookingPolicy.oversaleRisk(31, 30, 0.9)).isCloseTo(Math.pow(0.9, 31), within(1e-9));
        assertThat(large).isGreaterThan(185);
        assertThat(OverbookingPolicy.oversaleRisk(large, 180, 0.9)).isLessThanOrEqualTo(0.05);
        assertThat(OverbookingPolicy.oversaleRisk(large + 1, 180, 0.9)).isGreaterThan(0.05);
        assertThat(OverbookingPolicy.binomial(1.0, 0.05).authorized(30)).as("everyone shows up").isEqualTo(30);
        assertThat(OverbookingPolicy.none().authorized(30)).isEqualTo(30);
        assertThat(OverbookingPolicy.extraSeats(2).authorized(12)).isEqualTo(14);
        assertThat(OverbookingPolicy.extraSeats(2).authorized(0)).isZero();
    }

    @Test
    @DisplayName("Seats go side by side in one block, then in one row, then wherever is free, keeping exit rows for those allowed")
    void seatsGoSideBySideWhenTheyCan() {
        // Given
        AircraftType tiny = TestAirline.tiny();
        List<Seat> all = tiny.seats(Cabin.ECONOMY);
        Set<String> taken = Set.of("2A", "2C", "4B");
        List<Seat> free = all.stream().filter(seat -> !taken.contains(seat.code())).toList();

        // When
        Optional<List<Seat>> withAChild = SeatAllocator.together(free, List.of(true, false));

        // Then
        assertThat(codes(withAChild)).containsExactly("4C", "4D");
        assertThat(codes(SeatAllocator.together(all, List.of(true, true)))).containsExactly("2A", "2B");
        assertThat(codes(SeatAllocator.together(all, List.of(true, true, true)))).as("one row, across the aisle")
                .containsExactly("2A", "2B", "2C");
        assertThat(codes(SeatAllocator.together(free, List.of(true, true)))).as("adults may sit by the exit")
                .containsExactly("3A", "3B");
        assertThat(codes(SeatAllocator.together(free, List.of(false, false, true, true)))).as("scattered")
                .containsExactly("2B", "2D", "3A", "3B");
        assertThat(SeatAllocator.together(free, IntStream.range(0, 10).mapToObj(i -> true).toList())).isEmpty();
    }

    @Test
    @DisplayName("Connections respect minimum connection times and the longest layover, and never revisit an airport")
    void connectionsRespectTheirLimits() {
        // Given
        TestAirline airline = new TestAirline();
        airline.flight("101", airline.sfo, airline.jfk, "08:00", Duration.ofMinutes(330));
        airline.flight("201", airline.sfo, airline.ord, "07:00", Duration.ofHours(4));
        airline.flight("202", airline.ord, airline.jfk, "14:30", Duration.ofHours(2));
        airline.flight("203", airline.ord, airline.jfk, "13:30", Duration.ofHours(2));
        airline.flight("204", airline.ord, airline.jfk, "20:00", Duration.ofHours(2));
        airline.flight("205", airline.ord, airline.sfo, "14:00", Duration.ofHours(4));

        // When
        List<Itinerary> trips = airline.reservations.search(new SearchRequest("SFO", "JFK", DAY, Cabin.ECONOMY, List.of(adult("Ann"))));

        // Then
        assertThat(trips).extracting(Itinerary::flightIds).containsExactly(
                List.of("101/2026-12-20"),
                List.of("201/2026-12-20", "202/2026-12-20"));
        assertThat(trips).extracting(trip -> trip.total().toString()).containsExactly("125.00", "250.00");
        assertThat(trips.get(1).describe()).isEqualTo("201 SFO 07:00-ORD 13:00, 202 ORD 14:30-JFK 17:30 | 7h 30m, 1 stop | 250.00");
    }

    @Test
    @DisplayName("Search ranks the cheapest first, and the best options are those nothing beats on price, time and stops")
    void bestOptionsFormTheParetoFront() {
        // Given
        TestAirline airline = new TestAirline();
        airline.flight("101", airline.sfo, airline.jfk, "08:00", Duration.ofHours(9));
        airline.flight("201", airline.sfo, airline.ord, "07:00", Duration.ofHours(4));
        airline.flight("202", airline.ord, airline.jfk, "14:30", Duration.ofHours(2));
        airline.flight("206", airline.ord, airline.jfk, "15:00", Duration.ofHours(2));
        List<Itinerary> trips = airline.reservations.search(new SearchRequest("SFO", "JFK", DAY, Cabin.ECONOMY, List.of(adult("Ann"))));

        // When
        List<Itinerary> best = ConnectionSearch.bestOptions(trips);

        // Then
        assertThat(trips).hasSize(3);
        assertThat(best).extracting(trip -> String.join("+", trip.flightIds())).containsExactly(
                "101/2026-12-20", "201/2026-12-20+202/2026-12-20");
    }

    @Test
    @DisplayName("Booking references avoid look-alike characters, and ticket numbers carry a check digit")
    void referencesAndTicketNumbers() {
        // Given
        RecordLocators locators = new RecordLocators(new SplittableRandom(1));
        TicketNumbers tickets = new TicketNumbers("999");

        // When
        List<String> references = IntStream.range(0, 1000).mapToObj(i -> locators.next()).toList();
        List<String> numbers = IntStream.range(0, 7).mapToObj(i -> tickets.next()).toList();

        // Then
        assertThat(references).allMatch(reference -> reference.matches("[A-HJKMNP-Z2-9]{6}"));
        assertThat(numbers.getFirst()).isEqualTo("999-0000000011");
        assertThat(numbers.getLast()).isEqualTo("999-0000000070");
        assertThat(numbers).allMatch(TicketNumbers::valid);
        assertThat(TicketNumbers.valid("999-0000000012")).isFalse();
    }

    @Test
    @DisplayName("Compensation for denied boarding follows distance bands and halves when the new flight is not much later")
    void compensationFollowsDistanceBands() {
        // When / Then
        assertThat(Compensation.deniedBoarding(1000, Duration.ofHours(1))).isEqualTo(Money.of("125.00"));
        assertThat(Compensation.deniedBoarding(1000, Duration.ofHours(3))).isEqualTo(Money.of("250.00"));
        assertThat(Compensation.deniedBoarding(2000, null)).as("not rebooked").isEqualTo(Money.of("400.00"));
        assertThat(Compensation.deniedBoarding(6000, Duration.ofHours(4))).isEqualTo(Money.of("300.00"));
        assertThat(Compensation.deniedBoarding(6000, Duration.ofHours(5))).isEqualTo(Money.of("600.00"));
    }

    @Test
    @DisplayName("Fare ladders run from the highest fare down, with unique classes and limits that never grow")
    void fareLaddersAreChecked() {
        // Given
        FareBucket y = new FareBucket('Y', Cabin.ECONOMY, Money.of("300.00"), 100, true, Duration.ZERO);
        FareBucket cheapButLarge = new FareBucket('Q', Cabin.ECONOMY, Money.of("100.00"), 100, false, Duration.ZERO);
        FareBucket dearer = new FareBucket('M', Cabin.ECONOMY, Money.of("400.00"), 50, false, Duration.ZERO);

        // When / Then
        assertThatThrownBy(() -> new FareLadder(List.of(new FareBucket('Q', Cabin.ECONOMY, Money.of("100.00"), 20, false, Duration.ZERO))))
                .hasMessage("The top fare in Economy must be able to sell every seat");
        assertThatThrownBy(() -> new FareLadder(List.of(y, dearer)))
                .hasMessage("Fares in a cabin go from the highest to the lowest, with limits that never grow");
        assertThat(new FareLadder(List.of(y, cheapButLarge)).cabin(Cabin.ECONOMY)).hasSize(2);
        assertThatThrownBy(() -> new FareLadder(List.of(y, y))).hasMessage("Fare class Y appears twice");
        assertThatThrownBy(() -> new FareBucket('Y', Cabin.ECONOMY, Money.of("1.00"), 0, true, Duration.ZERO))
                .hasMessage("A booking limit is 1 to 100 percent of the cabin");
    }

    private static CabinInventory economy(int seats) {
        return new CabinInventory(Cabin.ECONOMY, FareLadder.standard(Money.of("100.00"), Money.of("400.00")).cabin(Cabin.ECONOMY),
                seats, seats);
    }

    private static List<Integer> available(CabinInventory cabin, Instant now) {
        return IntStream.range(0, cabin.buckets().size()).mapToObj(i -> cabin.available(i, now, DEPARTURE)).toList();
    }

    private static Seat seat(AircraftType aircraft, String code) {
        return aircraft.seat(code).orElseThrow();
    }

    private static List<String> codes(Optional<List<Seat>> seats) {
        return seats.orElseThrow().stream().map(Seat::code).toList();
    }
}
