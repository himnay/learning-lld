package com.lld.ridesharing;

import com.lld.ridesharing.driver.Driver;
import com.lld.ridesharing.driver.DriverStatus;
import com.lld.ridesharing.geo.DriverIndex;
import com.lld.ridesharing.geo.GeoPoint;
import com.lld.ridesharing.geo.Geohash;
import com.lld.ridesharing.geo.TravelEstimator;
import com.lld.ridesharing.matching.Candidate;
import com.lld.ridesharing.matching.DriverRanker;
import com.lld.ridesharing.model.Money;
import com.lld.ridesharing.model.Rating;
import com.lld.ridesharing.model.RideType;
import com.lld.ridesharing.model.Vehicle;
import com.lld.ridesharing.payment.PaymentDeclinedException;
import com.lld.ridesharing.payment.SimulatedPaymentGateway;
import com.lld.ridesharing.pricing.FareCard;
import com.lld.ridesharing.pricing.SurgePricing;
import com.lld.ridesharing.ride.RideStatus;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.stream.IntStream;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.assertj.core.api.Assertions.within;

class ComponentsTest {

    private static final FareCard ECONOMY = FareCard.of("2.00", "1.00", "0.20", "5.00", "1.00", "4.00");

    @Test
    @DisplayName("Geohash encodes known points and decodes to a cell that contains them")
    void geohashEncodesKnownPoints() {
        // Given
        GeoPoint jutland = new GeoPoint(57.64911, 10.40744);
        GeoPoint spain = new GeoPoint(42.6, -5.6);

        // When
        String jutlandHash = Geohash.encode(jutland, 11);
        Geohash.Cell spainCell = Geohash.decode("ezs42");

        // Then
        assertThat(jutlandHash).isEqualTo("u4pruydqqvj");
        assertThat(Geohash.encode(spain, 5)).isEqualTo("ezs42");
        assertThat(spain.latitude()).isBetween(spainCell.minLatitude(), spainCell.maxLatitude());
        assertThat(spain.longitude()).isBetween(spainCell.minLongitude(), spainCell.maxLongitude());
    }

    @Test
    @DisplayName("Points 30 metres apart across a cell edge share no prefix, but each lies in the other's neighbours")
    void neighboursCoverCellEdges() {
        // Given
        GeoPoint northEast = new GeoPoint(0.0001, 0.0001);
        GeoPoint southWest = new GeoPoint(-0.0001, -0.0001);

        // When
        String a = Geohash.encode(northEast, 6);
        String b = Geohash.encode(southWest, 6);
        List<String> around = Geohash.neighbours(a);

        // Then
        assertThat(northEast.distanceKm(southWest)).isLessThan(0.05);
        assertThat(a).isEqualTo("s00000");
        assertThat(b).isEqualTo("7zzzzz");
        assertThat(around).hasSize(8).doesNotHaveDuplicates().doesNotContain(a).contains(b);
    }

    @Test
    @DisplayName("Wider searches use coarser cells, so a cell and its neighbours always cover the radius")
    void precisionGrowsCoarserForWiderSearches() {
        // When / Then
        assertThat(Geohash.precisionFor(0.1, 0)).isEqualTo(7);
        assertThat(Geohash.precisionFor(1, 0)).isEqualTo(5);
        assertThat(Geohash.precisionFor(3, 0)).isEqualTo(5);
        assertThat(Geohash.precisionFor(6, 0)).isEqualTo(4);
        assertThat(Geohash.precisionFor(3, 60)).as("cells are narrower towards the poles").isEqualTo(4);
    }

    @Test
    @DisplayName("The driver index finds drivers across cell edges and follows them as they move")
    void driverIndexFindsAndFollowsDrivers() {
        // Given
        DriverIndex index = new DriverIndex();
        GeoPoint justSouthWest = new GeoPoint(-0.0001, -0.0001);
        GeoPoint farAway = new GeoPoint(0.5, 0.5);

        // When
        index.update("D1", justSouthWest);

        // Then
        assertThat(index.near(new GeoPoint(0.0001, 0.0001), 1)).containsExactly("D1");

        // When
        index.update("D1", farAway);

        // Then
        assertThat(index.near(new GeoPoint(0.0001, 0.0001), 1)).isEmpty();
        assertThat(index.inCell(Geohash.encode(farAway, 5))).containsExactly("D1");

        // When
        index.remove("D1");

        // Then
        assertThat(index.near(farAway, 1)).isEmpty();
    }

    @Test
    @DisplayName("Distances are great-circle distances, and travel times use a road factor and a city speed")
    void distancesAndTravelTimes() {
        // Given
        GeoPoint london = new GeoPoint(51.5074, -0.1278);
        GeoPoint paris = new GeoPoint(48.8566, 2.3522);
        TravelEstimator city = TravelEstimator.city();

        // When / Then
        assertThat(london.distanceKm(paris)).isCloseTo(343.5, within(1.0));
        assertThat(london.distanceKm(london.offsetKm(3, 4))).isCloseTo(5.0, within(0.01));
        assertThat(city.routeKm(london, london.offsetKm(10, 0))).isCloseTo(13.0, within(0.01));
        assertThat(city.duration(15)).isEqualTo(Duration.ofMinutes(30));
    }

    @Test
    @DisplayName("A fare is base plus distance plus time, surged, at least the minimum, plus an unsurged booking fee")
    void faresAddUpFromTheFareCard() {
        // When / Then
        assertThat(ECONOMY.price(6.0, Duration.ofMinutes(12), 1.0)).isEqualTo(Money.of("11.40"));
        assertThat(ECONOMY.price(6.0, Duration.ofMinutes(12), 1.5)).isEqualTo(Money.of("16.60"));
        assertThat(ECONOMY.price(1.0, Duration.ofMinutes(2), 1.0)).as("the minimum").isEqualTo(Money.of("6.00"));
        assertThat(ECONOMY.price(1.0, Duration.ofMinutes(2), 2.0)).isEqualTo(Money.of("7.80"));
        assertThat(ECONOMY.waiting(Duration.ofSeconds(330), Duration.ofMinutes(2))).isEqualTo(Money.of("0.60"));
        assertThat(ECONOMY.waiting(Duration.ofSeconds(119), Duration.ofMinutes(2))).isEqualTo(Money.ZERO);
    }

    @Test
    @DisplayName("Surge follows requests per free driver in the zone, and old requests leave the window")
    void surgeFollowsDemandOverSupply() {
        // Given
        SurgePricing surge = new SurgePricing(List.of(new SurgePricing.Step(2.0, 1.6),
                new SurgePricing.Step(1.5, 1.3), new SurgePricing.Step(3.0, 2.0)), Duration.ofMinutes(10), 5);
        Instant start = Instant.parse("2026-06-05T18:00:00Z");
        String zone = surge.zoneOf(new GeoPoint(40.4168, -3.7038));

        // When
        IntStream.range(0, 3).forEach(i -> surge.recordRequest(zone, RideType.ECONOMY, start));
        surge.recordRequest(zone, RideType.ECONOMY, start.plus(Duration.ofMinutes(6)));

        // Then
        assertThat(surge.multiplier(1, 2)).isEqualTo(1.0);
        assertThat(surge.multiplier(3, 2)).isEqualTo(1.3);
        assertThat(surge.multiplier(4, 2)).isEqualTo(1.6);
        assertThat(surge.multiplier(10, 1)).as("the top step is the cap").isEqualTo(2.0);
        assertThat(surge.multiplier(3, 0)).as("no free driver counts as one").isEqualTo(2.0);
        assertThat(surge.recentRequests(zone, RideType.ECONOMY, start.plus(Duration.ofMinutes(9)))).isEqualTo(4);
        assertThat(surge.recentRequests(zone, RideType.XL, start.plus(Duration.ofMinutes(9)))).isZero();
        assertThat(surge.recentRequests(zone, RideType.ECONOMY, start.plus(Duration.ofMinutes(10)))).isEqualTo(1);
    }

    @Test
    @DisplayName("Of 50 rides reaching for one free driver, exactly one reserves them, and moves follow the state machine")
    void driversChangeStateByCompareAndSet() throws Exception {
        // Given
        Driver driver = new Driver("D1", "Ayo", new Vehicle("AB-12-CD", "Toyota Corolla", RideType.ECONOMY));
        driver.goOnline();
        CountDownLatch start = new CountDownLatch(1);
        List<Future<Boolean>> attempts;

        // When
        try (ExecutorService pool = Executors.newVirtualThreadPerTaskExecutor()) {
            attempts = IntStream.range(0, 50).mapToObj(i -> pool.submit(() -> {
                start.await();
                return driver.reserve("T" + i);
            })).toList();
            start.countDown();
        }

        // Then
        long reserved = attempts.stream().filter(Future::resultNow).count();
        String rideId = driver.state().rideId();
        assertThat(reserved).isEqualTo(1);
        assertThat(driver.status()).isEqualTo(DriverStatus.OFFERED);
        assertThat(driver.release("T-other")).isFalse();
        assertThat(driver.accept("T-other")).isFalse();
        assertThat(driver.goOffline()).isFalse();

        // When
        boolean accepted = driver.accept(rideId);

        // Then
        assertThat(accepted).isTrue();
        assertThat(driver.reserve("T99")).isFalse();
        assertThat(driver.finishTrip(rideId)).as("not on the trip yet").isFalse();
        assertThat(driver.leaveRide(rideId)).isTrue();
        assertThat(driver.goOffline()).isTrue();
    }

    @Test
    @DisplayName("Candidates are ranked by time to the pickup, then by rating, then by id")
    void rankingPrefersTheQuickestPickupThenRating() {
        // Given
        Driver average = driver("D1", "Ayo", 4);
        Driver excellent = driver("D2", "Bea", 5);
        Driver closest = driver("D3", "Cy", 3);
        List<Candidate> candidates = List.of(
                new Candidate(average, 1.5, Duration.ofMinutes(3)),
                new Candidate(excellent, 1.5, Duration.ofMinutes(3)),
                new Candidate(closest, 1.0, Duration.ofMinutes(2)));

        // When
        List<Candidate> ranked = DriverRanker.quickestPickup().rank(candidates);

        // Then
        assertThat(ranked).extracting(candidate -> candidate.driver().name()).containsExactly("Cy", "Bea", "Ayo");
    }

    @Test
    @DisplayName("XL cars also take Economy riders; Premium and Economy cars serve only their own type")
    void vehiclesServeTheirTypes() {
        // Given
        Vehicle xl = new Vehicle("XL-1", "Van", RideType.XL);
        Vehicle premium = new Vehicle("PR-1", "Saloon", RideType.PREMIUM);
        Vehicle economy = new Vehicle("EC-1", "Hatchback", RideType.ECONOMY);

        // When / Then
        assertThat(xl.serves(RideType.ECONOMY)).isTrue();
        assertThat(xl.serves(RideType.XL)).isTrue();
        assertThat(xl.serves(RideType.PREMIUM)).isFalse();
        assertThat(premium.serves(RideType.ECONOMY)).isFalse();
        assertThat(economy.serves(RideType.XL)).isFalse();
    }

    @Test
    @DisplayName("A ride moves only along its state machine")
    void rideStatusMoves() {
        // When / Then
        assertThat(RideStatus.MATCHING.canMoveTo(RideStatus.ACCEPTED)).isTrue();
        assertThat(RideStatus.MATCHING.canMoveTo(RideStatus.IN_PROGRESS)).isFalse();
        assertThat(RideStatus.ACCEPTED.canMoveTo(RideStatus.MATCHING)).as("driver cancelled").isTrue();
        assertThat(RideStatus.ARRIVED.canMoveTo(RideStatus.IN_PROGRESS)).isTrue();
        assertThat(RideStatus.IN_PROGRESS.canMoveTo(RideStatus.CANCELLED)).isFalse();
        assertThat(RideStatus.COMPLETED.canMoveTo(RideStatus.CANCELLED)).isFalse();
        assertThat(RideStatus.UNMATCHED.isActive()).isFalse();
        assertThat(RideStatus.ARRIVED.isActive()).isTrue();
    }

    @Test
    @DisplayName("A new person shows 5 stars; ratings average and must be 1 to 5")
    void ratingsAverage() {
        // Given
        Rating rating = new Rating();

        // When / Then
        assertThat(rating.average()).isEqualTo(5.0);
        assertThat(rating).hasToString("new");

        // When
        rating.add(5);
        rating.add(4);

        // Then
        assertThat(rating.average()).isEqualTo(4.5);
        assertThat(rating).hasToString("4.50 (2)");
        assertThatThrownBy(() -> rating.add(0)).hasMessage("Ratings are 1 to 5 stars");
    }

    @Test
    @DisplayName("Payments are idempotent per key, capture at most the hold and refuse a reused key")
    void paymentsAreIdempotent() {
        // Given
        SimulatedPaymentGateway gateway = new SimulatedPaymentGateway();

        // When
        String hold = gateway.authorize("T1/authorize", "card-a", Money.of("11.40"));
        String again = gateway.authorize("T1/authorize", "card-a", Money.of("11.40"));
        gateway.capture(hold, Money.of("6.60"));
        gateway.capture(hold, Money.of("6.60"));

        // Then
        assertThat(again).isEqualTo(hold);
        assertThat(gateway.netCharged("card-a")).isEqualTo(Money.of("6.60"));
        assertThat(gateway.openHolds("card-a")).isZero();
        assertThatThrownBy(() -> gateway.authorize("T1/authorize", "card-a", Money.of("9.00")))
                .hasMessage("Payment key T1/authorize was already used for a different request");

        // When / Then
        String second = gateway.authorize("T2/authorize", "card-a", Money.of("5.00"));
        assertThatThrownBy(() -> gateway.capture(second, Money.of("5.01")))
                .hasMessage("Cannot capture 5.01: only 5.00 is held");
        gateway.decline("card-b");
        assertThatThrownBy(() -> gateway.charge("T3/extra", "card-b", Money.of("1.00")))
                .isInstanceOf(PaymentDeclinedException.class);
    }

    @Test
    @DisplayName("Money is exact cents with half-up rounding")
    void moneyIsExact() {
        // When / Then
        assertThat(Money.of("10.05").cents()).isEqualTo(1005);
        assertThat(Money.of("0.05").times(1.5)).isEqualTo(Money.of("0.08"));
        assertThat(Money.of("11.70").percent(75)).isEqualTo(Money.of("8.78"));
        assertThat(Money.of("1.00").minus(Money.of("3.20"))).hasToString("-2.20");
        assertThat(Money.min(Money.of("4.00"), Money.of("3.99"))).isEqualTo(Money.of("3.99"));
        assertThatThrownBy(() -> Money.of("1.234")).isInstanceOf(IllegalArgumentException.class);
    }

    private static Driver driver(String id, String name, int stars) {
        Driver driver = new Driver(id, name, new Vehicle(id, "Car", RideType.ECONOMY));
        driver.rating().add(stars);
        return driver;
    }
}
