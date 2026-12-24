package com.lld.ridesharing;

import com.lld.ridesharing.driver.Driver;
import com.lld.ridesharing.driver.DriverStatus;
import com.lld.ridesharing.geo.GeoPoint;
import com.lld.ridesharing.geo.Geohash;
import com.lld.ridesharing.geo.TravelEstimator;
import com.lld.ridesharing.matching.DriverRanker;
import com.lld.ridesharing.model.Money;
import com.lld.ridesharing.model.RideType;
import com.lld.ridesharing.model.Rider;
import com.lld.ridesharing.model.Vehicle;
import com.lld.ridesharing.payment.PaymentDeclinedException;
import com.lld.ridesharing.payment.SimulatedPaymentGateway;
import com.lld.ridesharing.pricing.FareCard;
import com.lld.ridesharing.pricing.Quote;
import com.lld.ridesharing.pricing.SurgePricing;
import com.lld.ridesharing.ride.Cancellation;
import com.lld.ridesharing.ride.Offer;
import com.lld.ridesharing.ride.Receipt;
import com.lld.ridesharing.ride.Ride;
import com.lld.ridesharing.ride.RideRequest;
import com.lld.ridesharing.ride.RideService;
import com.lld.ridesharing.ride.RideSettings;
import com.lld.ridesharing.ride.RideStatus;
import com.lld.ridesharing.support.FlakyPayments;
import com.lld.ridesharing.support.MutableClock;
import com.lld.ridesharing.support.RecordingNotifier;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Random;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.stream.Collectors;
import java.util.stream.IntStream;
import java.util.stream.Stream;

import static com.lld.ridesharing.model.RideType.ECONOMY;
import static com.lld.ridesharing.model.RideType.PREMIUM;
import static com.lld.ridesharing.model.RideType.XL;
import static com.lld.ridesharing.payment.SimulatedPaymentGateway.State.AUTHORIZED;
import static com.lld.ridesharing.payment.SimulatedPaymentGateway.State.CAPTURED;
import static com.lld.ridesharing.payment.SimulatedPaymentGateway.State.VOIDED;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class RideServiceTest {

    /** Centre of the precision-5 geohash cell around central Madrid, so nearby pickups share a surge zone. */
    private static final GeoPoint CENTRE = Geohash.decode(Geohash.encode(new GeoPoint(40.4168, -3.7038), 5)).center();
    private static final GeoPoint PICKUP = CENTRE;
    private static final GeoPoint DROPOFF = at(6, 0);
    private static final Instant FRIDAY_EVENING = Instant.parse("2026-06-05T18:00:00Z");
    private static final Map<RideType, FareCard> FARES = Map.of(
            ECONOMY, FareCard.of("2.00", "1.00", "0.20", "5.00", "1.00", "4.00"),
            XL, FareCard.of("3.00", "1.50", "0.30", "8.00", "1.00", "5.00"),
            PREMIUM, FareCard.of("5.00", "2.00", "0.50", "12.00", "1.00", "6.00"));

    private final MutableClock clock = new MutableClock(FRIDAY_EVENING);
    private final AtomicInteger keys = new AtomicInteger();
    private final List<Driver> drivers = new CopyOnWriteArrayList<>();
    private SimulatedPaymentGateway payments;
    private FlakyPayments provider;
    private RecordingNotifier notifier;
    private RideService service;

    @BeforeEach
    void setUp() {
        service = newService(SurgePricing.none());
    }

    @Test
    @DisplayName("The choose-a-ride screen shows each ride type's upfront price and how soon the nearest suitable driver can come")
    void quotesListEveryRideTypeWithPickupTimes() {
        // Given
        online("Ayo", ECONOMY, 1, 0);
        online("Bea", XL, 0, 2);
        Rider mira = rider("Mira");

        // When
        List<Quote> quotes = service.quotes(mira.id(), PICKUP, DROPOFF);

        // Then
        assertThat(quotes).extracting(Quote::type).containsExactly(ECONOMY, XL, PREMIUM);
        assertThat(quotes).extracting(Quote::fare)
                .containsExactly(Money.of("11.40"), Money.of("16.60"), Money.of("24.00"));
        assertThat(quotes).extracting(Quote::pickupEta).containsExactly(
                Optional.of(Duration.ofMinutes(2)), Optional.of(Duration.ofMinutes(4)), Optional.empty());
        Quote economy = quotes.getFirst();
        assertThat(economy.distanceKm()).isEqualTo(6.0);
        assertThat(economy.tripTime()).isEqualTo(Duration.ofMinutes(12));
        assertThat(economy.surge()).isEqualTo(1.0);
        assertThat(economy.expiresAt()).isEqualTo(FRIDAY_EVENING.plus(Duration.ofMinutes(5)));
    }

    @Test
    @DisplayName("An upfront price can be accepted for five minutes, only by the rider it was given to, and only once")
    void aQuoteLocksThePriceForFiveMinutes() {
        // Given
        online("Ayo", ECONOMY, 1, 0);
        Rider mira = rider("Mira");
        Rider noor = rider("Noor");
        Quote quote = service.quote(mira.id(), PICKUP, DROPOFF, ECONOMY);

        // When / Then
        assertThatThrownBy(() -> service.requestRide(requestFor(noor, quote)))
                .hasMessage("Unknown quote " + quote.id());
        assertThatThrownBy(() -> service.quote(mira.id(), PICKUP, at(0.05, 0), ECONOMY))
                .hasMessage("Pickup and drop-off are too close together");

        // When
        clock.advance(Duration.ofMinutes(5));

        // Then
        assertThatThrownBy(() -> service.requestRide(requestFor(mira, quote)))
                .hasMessage("This price has expired; please check the new price");

        // When
        Quote fresh = service.quote(mira.id(), PICKUP, DROPOFF, ECONOMY);
        clock.advance(Duration.ofSeconds(299));
        Ride ride = service.requestRide(requestFor(mira, fresh));

        // Then
        assertThat(ride.upfrontPrice()).isEqualTo(Money.of("11.40"));
        assertThat(payments.amount(ride.authorizationId())).isEqualTo(Money.of("11.40"));
        assertThatThrownBy(() -> service.requestRide(requestFor(mira, fresh))).as("a quote is used once")
                .hasMessage("Unknown quote " + fresh.id());
    }

    @Test
    @DisplayName("Requesting a ride holds the upfront price on the card and offers the ride to the nearest driver only")
    void requestingHoldsTheUpfrontPriceAndOffersTheNearestDriver() {
        // Given
        Driver ayo = online("Ayo", ECONOMY, 1, 0);
        Driver bea = online("Bea", ECONOMY, 0.5, 0);
        Rider mira = rider("Mira");

        // When
        Ride ride = request(mira, ECONOMY);

        // Then
        assertThat(ride.status()).isEqualTo(RideStatus.MATCHING);
        assertThat(ride.pendingOffer()).map(Offer::driverId).contains(bea.id());
        assertThat(ride.pendingOffer().orElseThrow().expiresAt()).isEqualTo(clock.instant().plusSeconds(15));
        assertThat(payments.state(ride.authorizationId())).isEqualTo(AUTHORIZED);
        assertThat(payments.amount(ride.authorizationId())).isEqualTo(Money.of("11.40"));
        assertThat(bea.status()).isEqualTo(DriverStatus.OFFERED);
        assertThat(ayo.status()).isEqualTo(DriverStatus.AVAILABLE);
        assertThat(notifier.driverMessages())
                .containsExactly("Bea: New Economy ride: pickup 1 min away, trip 6.0 km. Accept within 15 seconds");

        // When
        service.acceptOffer(bea.id(), ride.id());

        // Then
        assertThat(ride.status()).isEqualTo(RideStatus.ACCEPTED);
        assertThat(ride.driver()).contains(bea);
        assertThat(bea.status()).isEqualTo(DriverStatus.EN_ROUTE);
        assertThat(notifier.riderMessages()).containsExactly(
                "Mira: Finding a driver for your Economy ride",
                "Mira: Bea is on the way in a white hatchback BEA-1, about 1 min away. Your PIN is " + ride.pickupPin());
    }

    @Test
    @DisplayName("Ten simultaneous retries of one request get one ride, one card hold and one offer; the key cannot be reused")
    void retriedRequestsAreIdempotent() {
        // Given
        online("Ayo", ECONOMY, 1, 0);
        Rider mira = rider("Mira");
        RideRequest request = requestFor(mira, service.quote(mira.id(), PICKUP, DROPOFF, ECONOMY));
        CountDownLatch start = new CountDownLatch(1);
        List<Future<Ride>> attempts;

        // When
        try (ExecutorService pool = Executors.newVirtualThreadPerTaskExecutor()) {
            attempts = IntStream.range(0, 10).mapToObj(i -> pool.submit(() -> {
                start.await();
                return service.requestRide(request);
            })).toList();
            start.countDown();
        }

        // Then
        Set<String> rideIds = attempts.stream().map(attempt -> attempt.resultNow().id()).collect(Collectors.toSet());
        assertThat(rideIds).hasSize(1);
        assertThat(payments.openHolds("card-mira")).isEqualTo(1);
        assertThat(notifier.driverMessages()).hasSize(1);
        Quote other = service.quote(mira.id(), PICKUP, at(3, 0), ECONOMY);
        assertThatThrownBy(() -> service.requestRide(new RideRequest(request.idempotencyKey(), mira.id(), other.id())))
                .hasMessage("Request " + request.idempotencyKey() + " was already used for a different ride");
    }

    @Test
    @DisplayName("A rider sending two different requests at the same moment gets exactly one ride")
    void aRiderHasOneRideAtATime() {
        // Given
        online("Ayo", ECONOMY, 1, 0);
        List<Integer> ridesPerRider = new ArrayList<>();
        List<String> refusals = new ArrayList<>();

        // When
        for (int i = 0; i < 20; i++) {
            Rider rider = rider("Rider" + i);
            RideRequest first = requestFor(rider, service.quote(rider.id(), PICKUP, DROPOFF, ECONOMY));
            RideRequest second = requestFor(rider, service.quote(rider.id(), PICKUP, at(3, 0), ECONOMY));
            CountDownLatch start = new CountDownLatch(1);
            List<Future<Ride>> attempts;
            try (ExecutorService pool = Executors.newVirtualThreadPerTaskExecutor()) {
                attempts = Stream.of(first, second).map(request -> pool.submit(() -> {
                    start.await();
                    return service.requestRide(request);
                })).toList();
                start.countDown();
            }
            ridesPerRider.add((int) attempts.stream().filter(a -> a.state() == Future.State.SUCCESS).count());
            attempts.stream().filter(a -> a.state() == Future.State.FAILED)
                    .forEach(a -> refusals.add(a.exceptionNow().getMessage()));
        }

        // Then
        assertThat(ridesPerRider).containsOnly(1);
        assertThat(refusals).hasSize(20).containsOnly("You already have a ride in progress");
    }

    @Test
    @DisplayName("A declined card starts no search and holds nothing; the same request works with another card")
    void aDeclinedCardStartsNoSearch() {
        // Given
        Driver ayo = online("Ayo", ECONOMY, 1, 0);
        Rider mira = rider("Mira");
        payments.decline("card-mira");
        RideRequest request = requestFor(mira, service.quote(mira.id(), PICKUP, DROPOFF, ECONOMY));

        // When / Then
        assertThatThrownBy(() -> service.requestRide(request)).isInstanceOf(PaymentDeclinedException.class)
                .hasMessage("Your card was declined; please use another card");
        assertThat(ayo.status()).isEqualTo(DriverStatus.AVAILABLE);
        assertThat(notifier.driverMessages()).isEmpty();

        // When
        mira.updateCard("card-mira-2");
        Ride ride = service.requestRide(request);

        // Then
        assertThat(ride.pendingOffer()).map(Offer::driverId).contains(ayo.id());
        assertThat(payments.openHolds("card-mira-2")).isEqualTo(1);
    }

    @Test
    @DisplayName("Offers go to one driver at a time, nearest first; each decline moves the offer to the next driver")
    void offersGoToOneDriverAtATimeInOrderOfPickupTime() {
        // Given
        Driver bea = online("Bea", ECONOMY, 0.5, 0);
        Driver ayo = online("Ayo", ECONOMY, 1, 0);
        Driver cy = online("Cy", ECONOMY, 1.5, 0);
        Ride ride = request(rider("Mira"), ECONOMY);

        // When
        service.declineOffer(bea.id(), ride.id());

        // Then
        assertThat(offeredDriver(ride)).isSameAs(ayo);
        assertThat(bea.status()).isEqualTo(DriverStatus.AVAILABLE);

        // When
        service.declineOffer(ayo.id(), ride.id());
        service.declineOffer(bea.id(), ride.id());

        // Then
        assertThat(offeredDriver(ride)).as("a second decline by Bea changes nothing").isSameAs(cy);

        // When
        service.acceptOffer(cy.id(), ride.id());

        // Then
        assertThat(ride.status()).isEqualTo(RideStatus.ACCEPTED);
        assertThat(ride.offersSent()).isEqualTo(3);
        assertThat(ride.passedOver()).containsExactlyInAnyOrder(bea.id(), ayo.id());
        assertThat(List.of(bea.status(), ayo.status())).containsOnly(DriverStatus.AVAILABLE);
    }

    @Test
    @DisplayName("An unanswered offer lapses after 15 seconds and moves on; accepting it late is refused")
    void unansweredOffersExpireAndMoveOn() {
        // Given
        Driver bea = online("Bea", ECONOMY, 0.5, 0);
        Driver ayo = online("Ayo", ECONOMY, 1, 0);
        Ride ride = request(rider("Mira"), ECONOMY);

        // When
        clock.advance(Duration.ofSeconds(15));
        service.processTimeouts();

        // Then
        assertThat(offeredDriver(ride)).isSameAs(ayo);
        assertThat(bea.status()).isEqualTo(DriverStatus.AVAILABLE);
        assertThat(notifier.driverMessages()).contains("Bea: You missed a ride request");
        assertThatThrownBy(() -> service.acceptOffer(bea.id(), ride.id())).hasMessage("This ride is no longer available");

        // When
        clock.advance(Duration.ofSeconds(15));

        // Then
        assertThatThrownBy(() -> service.acceptOffer(ayo.id(), ride.id())).as("before the timer has run")
                .hasMessage("This offer has expired");
        assertThat(ayo.status()).isEqualTo(DriverStatus.AVAILABLE);
        assertThat(ride.status()).isEqualTo(RideStatus.MATCHING);
        assertThat(ride.pendingOffer()).isEmpty();
    }

    @Test
    @DisplayName("When nobody is free within 3 km the search widens to 6 km; drivers further away are never asked")
    void theSearchWidensWhenNobodyIsClose() {
        // Given
        Driver far = online("Ayo", ECONOMY, 4.5, 0);
        Driver tooFar = online("Cy", ECONOMY, 7, 0);

        // When
        Ride ride = request(rider("Mira"), ECONOMY);

        // Then
        assertThat(offeredDriver(ride)).isSameAs(far);
        assertThat(ride.pendingOffer().orElseThrow().pickupEta()).isEqualTo(Duration.ofMinutes(9));

        // When
        service.declineOffer(far.id(), ride.id());

        // Then
        assertThat(ride.pendingOffer()).isEmpty();
        assertThat(tooFar.status()).isEqualTo(DriverStatus.AVAILABLE);
    }

    @Test
    @DisplayName("Only online drivers with a suitable car and a recent location are offered a ride")
    void onlySuitableFreshDriversAreOffered() {
        // Given
        online("Ayo", ECONOMY, 0.5, 0);
        Driver bea = online("Bea", XL, 1, 0);
        Driver pia = online("Pia", PREMIUM, 2, 0);
        Driver cy = online("Cy", ECONOMY, 0.2, 0);
        service.goOffline(cy.id());
        Rider mira = rider("Mira");
        Rider noor = rider("Noor");

        // When
        Ride premium = service.requestRide(requestFor(mira, service.quote(mira.id(), PICKUP, DROPOFF, PREMIUM)));

        // Then
        assertThat(offeredDriver(premium)).isSameAs(pia);

        // When
        clock.advance(Duration.ofSeconds(31));
        service.updateLocation(bea.id(), at(1, 0), clock.instant());
        Ride economy = service.requestRide(requestFor(noor, service.quote(noor.id(), PICKUP, DROPOFF, ECONOMY)));

        // Then
        assertThat(offeredDriver(economy)).as("Ayo is closer but silent for 31 s; an XL car takes Economy riders")
                .isSameAs(bea);
    }

    @Test
    @DisplayName("A ride waits for a driver to come free; after three minutes without one it closes and releases the card hold")
    void ridesWaitForDriversUntilTheMatchingDeadline() {
        // Given
        Rider mira = rider("Mira");
        Ride ride = request(mira, ECONOMY);

        // When
        clock.advance(Duration.ofMinutes(1));
        Driver ayo = online("Ayo", ECONOMY, 1, 0);
        service.processTimeouts();

        // Then
        assertThat(offeredDriver(ride)).isSameAs(ayo);

        // When
        service.declineOffer(ayo.id(), ride.id());
        clock.advance(Duration.ofMinutes(2));
        service.processTimeouts();

        // Then
        assertThat(ride.status()).isEqualTo(RideStatus.UNMATCHED);
        assertThat(payments.state(ride.authorizationId())).isEqualTo(VOIDED);
        assertThat(notifier.riderMessages())
                .endsWith("Mira: Sorry, no driver is free near you right now. You have not been charged");
        assertThat(request(mira, ECONOMY).status()).as("the rider can ask again").isEqualTo(RideStatus.MATCHING);
    }

    @Test
    @DisplayName("A driver holding one offer is not offered a second ride until that offer ends")
    void aDriverIsNeverOfferedTwoRidesAtOnce() {
        // Given
        Driver ayo = online("Ayo", ECONOMY, 1, 0);
        Ride first = request(rider("Mira"), ECONOMY);

        // When
        Ride second = request(rider("Noor"), ECONOMY);

        // Then
        assertThat(offeredDriver(first)).isSameAs(ayo);
        assertThat(second.pendingOffer()).isEmpty();

        // When
        service.declineOffer(ayo.id(), first.id());
        service.processTimeouts();

        // Then
        assertThat(first.pendingOffer()).isEmpty();
        assertThat(offeredDriver(second)).isSameAs(ayo);
    }

    @Test
    @DisplayName("Twenty riders and five drivers at once: five offers to five different drivers, and accepting never double-books")
    void manyRidersFewDriversNeverShareADriver() {
        // Given
        List<Driver> fleet = IntStream.range(0, 5).mapToObj(i -> online("Driver" + i, ECONOMY, 0.3 * (i + 1), 0)).toList();
        List<RideRequest> requests = IntStream.range(0, 20).mapToObj(i -> rider("Rider" + i))
                .map(rider -> requestFor(rider, service.quote(rider.id(), PICKUP, DROPOFF, ECONOMY))).toList();
        CountDownLatch start = new CountDownLatch(1);
        CountDownLatch go = new CountDownLatch(1);
        List<Future<Ride>> placed;

        // When
        try (ExecutorService pool = Executors.newVirtualThreadPerTaskExecutor()) {
            placed = requests.stream().map(request -> pool.submit(() -> {
                start.await();
                return service.requestRide(request);
            })).toList();
            start.countDown();
        }
        List<Ride> rides = placed.stream().map(Future::resultNow).toList();
        List<Offer> offers = rides.stream().flatMap(ride -> ride.pendingOffer().stream()).toList();

        // Then
        assertThat(offers).extracting(Offer::driverId).hasSize(5).doesNotHaveDuplicates();

        // When
        try (ExecutorService pool = Executors.newVirtualThreadPerTaskExecutor()) {
            for (Ride ride : rides) {
                ride.pendingOffer().ifPresent(offer -> pool.submit(() -> {
                    go.await();
                    return service.acceptOffer(offer.driverId(), ride.id());
                }));
            }
            go.countDown();
        }

        // Then
        List<Ride> accepted = rides.stream().filter(ride -> ride.status() == RideStatus.ACCEPTED).toList();
        assertThat(accepted).hasSize(5);
        assertThat(accepted).extracting(ride -> ride.driver().orElseThrow().id()).doesNotHaveDuplicates();
        assertThat(fleet).allMatch(driver -> driver.status() == DriverStatus.EN_ROUTE);
        assertThat(rides).filteredOn(ride -> ride.status() == RideStatus.MATCHING).hasSize(15);
    }

    @Test
    @DisplayName("A driver accepting at the very moment the offer lapses gets one outcome: the offer moves on exactly once")
    void acceptingRacesTheOfferTimeout() {
        // Given
        List<String> refusals = new ArrayList<>();
        List<Boolean> movedOnOnce = new ArrayList<>();

        // When
        for (int i = 0; i < 20; i++) {
            clock.set(FRIDAY_EVENING);
            service = newService(SurgePricing.none());
            Driver bea = online("Bea", ECONOMY, 0.5, 0);
            Driver ayo = online("Ayo", ECONOMY, 1, 0);
            Ride ride = request(rider("Mira"), ECONOMY);
            clock.advance(Duration.ofSeconds(15));
            CountDownLatch start = new CountDownLatch(1);
            Future<Ride> accept;
            try (ExecutorService pool = Executors.newVirtualThreadPerTaskExecutor()) {
                accept = pool.submit(() -> {
                    start.await();
                    return service.acceptOffer(bea.id(), ride.id());
                });
                pool.submit(() -> {
                    start.await();
                    service.processTimeouts();
                    return null;
                });
                start.countDown();
            }
            refusals.add(accept.exceptionNow().getMessage());
            movedOnOnce.add(ride.offersSent() == 2 && offeredDriver(ride) == ayo && bea.status() == DriverStatus.AVAILABLE);
        }

        // Then
        assertThat(refusals).isSubsetOf("This offer has expired", "This ride is no longer available");
        assertThat(movedOnOnce).containsOnly(true);
    }

    @Test
    @DisplayName("A driver accepting while the rider cancels always ends with a cancelled ride, a free driver and a released hold")
    void acceptingRacesTheRiderCancelling() {
        // Given
        List<String> outcomes = new ArrayList<>();
        List<Boolean> consistent = new ArrayList<>();

        // When
        for (int i = 0; i < 20; i++) {
            clock.set(FRIDAY_EVENING);
            service = newService(SurgePricing.none());
            Driver bea = online("Bea", ECONOMY, 0.5, 0);
            Rider mira = rider("Mira");
            Ride ride = request(mira, ECONOMY);
            CountDownLatch start = new CountDownLatch(1);
            Future<Ride> accept;
            try (ExecutorService pool = Executors.newVirtualThreadPerTaskExecutor()) {
                accept = pool.submit(() -> {
                    start.await();
                    return service.acceptOffer(bea.id(), ride.id());
                });
                pool.submit(() -> {
                    start.await();
                    return service.cancelRide(mira.id(), ride.id());
                });
                start.countDown();
            }
            outcomes.add(accept.state() == Future.State.SUCCESS
                    ? "accepted, then cancelled" : "cancelled first: " + accept.exceptionNow().getMessage());
            consistent.add(ride.status() == RideStatus.CANCELLED
                    && ride.cancellation().orElseThrow().fee().isZero()
                    && bea.status() == DriverStatus.AVAILABLE
                    && payments.state(ride.authorizationId()) == VOIDED);
        }

        // Then
        assertThat(consistent).containsOnly(true);
        assertThat(outcomes).isSubsetOf("accepted, then cancelled", "cancelled first: The rider cancelled this ride");
    }

    @Test
    @DisplayName("A driver can mark arrival only near the pickup, and only on their own ride")
    void arrivalNeedsTheDriverAtThePickup() {
        // Given
        Driver bea = online("Bea", ECONOMY, 0.5, 0);
        Driver ayo = online("Ayo", ECONOMY, 2, 0);
        Ride ride = accepted(rider("Mira"), bea);

        // When / Then
        assertThatThrownBy(() -> service.driverArrived(bea.id(), ride.id()))
                .hasMessage("You are 0.50 km from the pickup point");
        assertThatThrownBy(() -> service.driverArrived(ayo.id(), ride.id())).hasMessage("This is not your ride");

        // When
        drive(bea, at(0.1, 0));
        service.driverArrived(bea.id(), ride.id());

        // Then
        assertThat(ride.status()).isEqualTo(RideStatus.ARRIVED);
        assertThat(ride.arrivedAt()).isEqualTo(clock.instant());
        assertThat(notifier.riderMessages()).endsWith("Mira: Bea has arrived");
    }

    @Test
    @DisplayName("The trip starts only after the driver has arrived and only with the rider's PIN")
    void theTripStartsOnlyWithTheRidersPin() {
        // Given
        Driver bea = online("Bea", ECONOMY, 0.5, 0);
        Ride ride = accepted(rider("Mira"), bea);
        String wrongPin = String.format("%04d", (Integer.parseInt(ride.pickupPin()) + 1) % 10_000);

        // When / Then
        assertThatThrownBy(() -> service.startTrip(bea.id(), ride.id(), ride.pickupPin()))
                .hasMessage("Please mark your arrival first");

        // When
        drive(bea, PICKUP);
        service.driverArrived(bea.id(), ride.id());

        // Then
        assertThatThrownBy(() -> service.startTrip(bea.id(), ride.id(), wrongPin))
                .hasMessage("That PIN does not match this ride; please check you have the right rider");
        assertThat(ride.status()).isEqualTo(RideStatus.ARRIVED);

        // When
        service.startTrip(bea.id(), ride.id(), ride.pickupPin());

        // Then
        assertThat(ride.status()).isEqualTo(RideStatus.IN_PROGRESS);
        assertThat(bea.status()).isEqualTo(DriverStatus.ON_TRIP);
        assertThat(ride.pickupPin()).matches("\\d{4}");
    }

    @Test
    @DisplayName("A trip ending at the quoted drop-off costs exactly the upfront price, split between driver and platform")
    void completingChargesTheUpfrontPriceAndSplitsIt() {
        // Given
        Driver bea = online("Bea", ECONOMY, 0.5, 0);
        Rider mira = rider("Mira");
        Ride ride = onTrip(mira, bea);
        driveNorth(bea, 0.5, 6);
        clock.advance(Duration.ofSeconds(30));
        service.updateLocation(bea.id(), at(6, 20), clock.instant());

        // When
        Receipt receipt = service.completeTrip(bea.id(), ride.id());

        // Then
        assertThat(receipt.repriced()).as("a GPS jump just before the end does not move the drop-off").isFalse();
        assertThat(receipt.distanceKm()).isEqualTo(6.0);
        assertThat(receipt.tripTime()).isEqualTo(Duration.ofSeconds(390));
        assertThat(receipt.fare()).isEqualTo(Money.of("11.40"));
        assertThat(receipt.waitingFee()).isEqualTo(Money.ZERO);
        assertThat(receipt.total()).isEqualTo(Money.of("11.40"));
        assertThat(receipt.paid()).isEqualTo(Money.of("11.40"));
        assertThat(receipt.driverEarnings()).isEqualTo(Money.of("7.80"));
        assertThat(receipt.platformFee()).isEqualTo(Money.of("3.60"));
        assertThat(payments.netCharged("card-mira")).isEqualTo(Money.of("11.40"));
        assertThat(payments.openHolds("card-mira")).isZero();
        assertThat(ride.status()).isEqualTo(RideStatus.COMPLETED);
        assertThat(bea.status()).isEqualTo(DriverStatus.AVAILABLE);
    }

    @Test
    @DisplayName("Waiting at the pickup beyond two free minutes is charged per minute, on top of the card hold")
    void waitingTimeIsChargedAfterTwoFreeMinutes() {
        // Given
        Driver bea = online("Bea", ECONOMY, 0.5, 0);
        Rider mira = rider("Mira");
        Ride ride = arrived(mira, bea);
        clock.advance(Duration.ofSeconds(330));
        service.startTrip(bea.id(), ride.id(), ride.pickupPin());
        driveNorth(bea, 0.5, 6);

        // When
        Receipt receipt = service.completeTrip(bea.id(), ride.id());

        // Then
        assertThat(receipt.waitingFee()).isEqualTo(Money.of("0.60"));
        assertThat(receipt.total()).isEqualTo(Money.of("12.00"));
        assertThat(receipt.paid()).isEqualTo(Money.of("12.00"));
        assertThat(payments.taken(ride.authorizationId())).isEqualTo(Money.of("11.40"));
        assertThat(payments.netCharged("card-mira")).isEqualTo(Money.of("12.00"));
        assertThat(receipt.driverEarnings()).isEqualTo(Money.of("8.25"));
    }

    @Test
    @DisplayName("A trip ending past the quoted drop-off is priced again from the GPS distance at the quoted surge; GPS jumps are ignored")
    void aLongerTripIsRepricedFromTheGpsDistance() {
        // Given
        Driver bea = online("Bea", ECONOMY, 0.5, 0);
        Rider mira = rider("Mira");
        Ride ride = onTrip(mira, bea);
        driveNorth(bea, 0.5, 4);
        clock.advance(Duration.ofSeconds(30));
        service.updateLocation(bea.id(), at(4, 20), clock.instant());
        driveNorth(bea, 4.5, 8);

        // When
        Receipt receipt = service.completeTrip(bea.id(), ride.id());

        // Then
        assertThat(receipt.repriced()).isTrue();
        assertThat(receipt.distanceKm()).as("the 20 km jump in 30 seconds is not counted").isEqualTo(8.0);
        assertThat(receipt.tripTime()).isEqualTo(Duration.ofSeconds(510));
        assertThat(receipt.fare()).isEqualTo(Money.of("12.70"));
        assertThat(payments.taken(ride.authorizationId())).isEqualTo(Money.of("11.40"));
        assertThat(payments.netCharged("card-mira")).isEqualTo(Money.of("12.70"));
        assertThat(receipt.driverEarnings()).isEqualTo(Money.of("8.78"));
        assertThat(receipt.platformFee()).isEqualTo(Money.of("3.92"));
    }

    @Test
    @DisplayName("A rider getting out early pays the metered fare, and only that part of the card hold is taken")
    void endingEarlyCostsLessAndReleasesTheRestOfTheHold() {
        // Given
        Driver bea = online("Bea", ECONOMY, 0.5, 0);
        Rider mira = rider("Mira");
        Ride ride = onTrip(mira, bea);
        driveNorth(bea, 0.5, 3);

        // When
        Receipt receipt = service.completeTrip(bea.id(), ride.id());

        // Then
        assertThat(receipt.repriced()).isTrue();
        assertThat(receipt.fare()).isEqualTo(Money.of("6.60"));
        assertThat(payments.taken(ride.authorizationId())).isEqualTo(Money.of("6.60"));
        assertThat(payments.netCharged("card-mira")).isEqualTo(Money.of("6.60"));
    }

    @Test
    @DisplayName("When the card declines the extra for a longer trip, the rider owes it and must pay it before the next ride")
    void aDeclinedExtraChargeBecomesABalanceToSettle() {
        // Given
        Driver bea = online("Bea", ECONOMY, 0.5, 0);
        Rider mira = rider("Mira");
        Ride ride = onTrip(mira, bea);
        driveNorth(bea, 0.5, 8);
        payments.decline("card-mira");

        // When
        Receipt receipt = service.completeTrip(bea.id(), ride.id());

        // Then
        assertThat(receipt.total()).isEqualTo(Money.of("12.60"));
        assertThat(receipt.paid()).isEqualTo(Money.of("11.40"));
        assertThat(receipt.unpaid()).isEqualTo(Money.of("1.20"));
        assertThat(mira.unpaid()).isEqualTo(Money.of("1.20"));
        assertThat(notifier.riderMessages())
                .contains("Mira: We could not charge 1.20 for your ride; please update your card");
        assertThatThrownBy(() -> request(mira, ECONOMY)).hasMessage("Please pay the 1.20 left from your last ride first");

        // When
        mira.updateCard("card-mira-2");
        Money settled = service.settleBalance(mira.id());

        // Then
        assertThat(settled).isEqualTo(Money.of("1.20"));
        assertThat(mira.unpaid()).isEqualTo(Money.ZERO);
        assertThat(payments.netCharged("card-mira-2")).isEqualTo(Money.of("1.20"));
        assertThat(service.settleBalance(mira.id())).isEqualTo(Money.ZERO);
        assertThat(request(mira, ECONOMY).status()).isEqualTo(RideStatus.MATCHING);
    }

    @Test
    @DisplayName("Cancelling is free while matching and for two minutes after a driver accepts; later, or after arrival, it costs the fee")
    void riderCancellationsAreFreeAtFirstThenCostAFee() {
        // Given
        Driver bea = online("Bea", ECONOMY, 0.5, 0);
        Rider mira = rider("Mira");
        Rider noor = rider("Noor");
        Rider ola = rider("Ola");
        Rider pia = rider("Pia");

        // When
        Ride matching = request(mira, ECONOMY);
        Cancellation whileMatching = service.cancelRide(mira.id(), matching.id());
        Ride justAccepted = accepted(noor, bea);
        clock.advance(Duration.ofSeconds(119));
        Cancellation withinGrace = service.cancelRide(noor.id(), justAccepted.id());

        // Then
        assertThat(whileMatching.fee()).isEqualTo(Money.ZERO);
        assertThat(withinGrace.fee()).isEqualTo(Money.ZERO);
        assertThat(payments.state(matching.authorizationId())).isEqualTo(VOIDED);
        assertThat(payments.state(justAccepted.authorizationId())).isEqualTo(VOIDED);

        // When
        Ride late = accepted(ola, bea);
        clock.advance(Duration.ofMinutes(2));
        Cancellation afterGrace = service.cancelRide(ola.id(), late.id());
        Cancellation again = service.cancelRide(ola.id(), late.id());

        // Then
        assertThat(afterGrace.fee()).isEqualTo(Money.of("4.00"));
        assertThat(again).isEqualTo(afterGrace);
        assertThat(payments.state(late.authorizationId())).isEqualTo(CAPTURED);
        assertThat(payments.netCharged("card-ola")).isEqualTo(Money.of("4.00"));
        assertThat(notifier.driverMessages()).contains("Bea: The rider cancelled; you will receive the cancellation fee");

        // When
        Ride waiting = arrived(pia, bea);
        clock.advance(Duration.ofSeconds(45));
        Cancellation afterArrival = service.cancelRide(pia.id(), waiting.id());

        // Then
        assertThat(afterArrival.fee()).isEqualTo(Money.of("4.00"));
        assertThat(bea.status()).isEqualTo(DriverStatus.AVAILABLE);
    }

    @Test
    @DisplayName("Cancelling is free once the driver is more than five minutes later than the pickup time promised")
    void cancellationIsFreeWhenTheDriverIsLate() {
        // Given
        Driver bea = online("Bea", ECONOMY, 0.5, 0);
        Rider mira = rider("Mira");
        Ride ride = accepted(mira, bea);

        // When
        clock.advance(Duration.ofSeconds(60 + 300 + 1));
        Cancellation cancellation = service.cancelRide(mira.id(), ride.id());

        // Then
        assertThat(cancellation.fee()).isEqualTo(Money.ZERO);
        assertThat(payments.state(ride.authorizationId())).isEqualTo(VOIDED);
    }

    @Test
    @DisplayName("After waiting five minutes at the pickup a driver can report a no-show, and the rider pays the cancellation fee")
    void driversCanReportANoShowAfterWaiting() {
        // Given
        Driver bea = online("Bea", ECONOMY, 0.5, 0);
        Rider mira = rider("Mira");
        Ride ride = arrived(mira, bea);

        // When
        clock.advance(Duration.ofMinutes(4));

        // Then
        assertThatThrownBy(() -> service.reportNoShow(bea.id(), ride.id()))
                .hasMessage("You can report a no-show after waiting 5 minutes");

        // When
        clock.advance(Duration.ofMinutes(1));
        Cancellation noShow = service.reportNoShow(bea.id(), ride.id());

        // Then
        assertThat(noShow.reason()).isEqualTo("the rider did not show up");
        assertThat(noShow.fee()).isEqualTo(Money.of("4.00"));
        assertThat(payments.netCharged("card-mira")).isEqualTo(Money.of("4.00"));
        assertThat(ride.status()).isEqualTo(RideStatus.CANCELLED);
        assertThat(bea.status()).isEqualTo(DriverStatus.AVAILABLE);
        assertThat(notifier.riderMessages()).endsWith(
                "Mira: Your driver waited 5 minutes and could not find you; a no-show fee of 4.00 was charged");
    }

    @Test
    @DisplayName("When the driver cancels before pickup, the rider keeps the price and the next driver is asked")
    void aDriverCancellingFindsTheRiderAnotherDriver() {
        // Given
        Driver bea = online("Bea", ECONOMY, 0.5, 0);
        Driver ayo = online("Ayo", ECONOMY, 1, 0);
        Rider mira = rider("Mira");
        Ride ride = accepted(mira, bea);

        // When
        service.cancelByDriver(bea.id(), ride.id());

        // Then
        assertThat(ride.status()).isEqualTo(RideStatus.MATCHING);
        assertThat(offeredDriver(ride)).isSameAs(ayo);
        assertThat(ride.upfrontPrice()).isEqualTo(Money.of("11.40"));
        assertThat(payments.state(ride.authorizationId())).isEqualTo(AUTHORIZED);
        assertThat(bea.status()).isEqualTo(DriverStatus.AVAILABLE);
        assertThat(bea.cancellations()).isEqualTo(1);
        assertThat(notifier.riderMessages())
                .contains("Mira: Your driver cancelled; we are finding you another driver at the same price");

        // When
        service.acceptOffer(ayo.id(), ride.id());

        // Then
        assertThat(ride.driver()).contains(ayo);
        assertThat(ride.passedOver()).contains(bea.id());
    }

    @Test
    @DisplayName("Surge rises with requests per free driver in the pickup's zone and ride type, while a quote already given keeps its price")
    void surgeRisesWithDemandInTheZoneAndIsLockedInTheQuote() {
        // Given
        service = newService(new SurgePricing(List.of(new SurgePricing.Step(1.5, 1.3),
                new SurgePricing.Step(2.0, 1.6), new SurgePricing.Step(3.0, 2.0)), Duration.ofMinutes(10), 5));
        online("Ayo", ECONOMY, 0.5, 0);
        online("Bea", ECONOMY, 1, 0);
        Rider mira = rider("Mira");
        Quote early = service.quote(mira.id(), PICKUP, DROPOFF, ECONOMY);

        // When
        for (int i = 0; i < 4; i++) {
            request(rider("Fan" + i), ECONOMY);
        }
        Quote surged = service.quote(rider("Noor").id(), PICKUP, DROPOFF, ECONOMY);

        // Then
        assertThat(early.surge()).isEqualTo(1.0);
        assertThat(surged.surge()).as("4 requests, no free driver").isEqualTo(2.0);
        assertThat(surged.fare()).isEqualTo(Money.of("21.80"));
        assertThat(service.surgeAt(PICKUP, XL)).as("another ride type").isEqualTo(1.0);
        assertThat(service.surgeAt(at(0, 10), ECONOMY)).as("another zone").isEqualTo(1.0);
        assertThat(service.requestRide(requestFor(mira, early)).upfrontPrice()).isEqualTo(Money.of("11.40"));

        // When
        clock.advance(Duration.ofMinutes(10));

        // Then
        assertThat(service.surgeAt(PICKUP, ECONOMY)).as("old requests leave the window").isEqualTo(1.0);
    }

    @Test
    @DisplayName("Late, repeated and future-stamped pings are ignored, and a driver silent for 30 seconds goes offline")
    void outOfOrderAndStalePingsAreIgnored() {
        // Given
        Driver ayo = online("Ayo", ECONOMY, 1, 0);
        Rider mira = rider("Mira");
        Instant now = clock.instant();

        // When
        boolean newer = service.updateLocation(ayo.id(), at(0.9, 0), now.plusSeconds(2));
        boolean older = service.updateLocation(ayo.id(), at(1.5, 0), now.plusSeconds(1));
        boolean repeated = service.updateLocation(ayo.id(), at(1.5, 0), now.plusSeconds(2));
        boolean future = service.updateLocation(ayo.id(), at(1.5, 0), now.plusSeconds(60));

        // Then
        assertThat(List.of(newer, older, repeated, future)).containsExactly(true, false, false, false);
        assertThat(ayo.location()).isEqualTo(at(0.9, 0));

        // When
        clock.advance(Duration.ofSeconds(31));
        service.processTimeouts();

        // Then
        assertThat(ayo.status()).isEqualTo(DriverStatus.OFFLINE);
        assertThat(notifier.driverMessages()).contains("Ayo: You are offline: we lost your phone's location");
        assertThat(service.quote(mira.id(), PICKUP, DROPOFF, ECONOMY).pickupEta()).isEmpty();
    }

    @Test
    @DisplayName("A driver cannot go offline with an open offer or a ride, nor go online or offline twice")
    void driversCannotGoOfflineMidRide() {
        // Given
        Driver ayo = online("Ayo", ECONOMY, 0.5, 0);
        Rider mira = rider("Mira");
        Ride ride = request(mira, ECONOMY);

        // When / Then
        assertThatThrownBy(() -> service.goOffline(ayo.id())).hasMessage("Please answer the ride offer first");
        assertThatThrownBy(() -> service.goOnline(ayo.id(), PICKUP)).hasMessage("Ayo is already online");

        // When
        service.acceptOffer(ayo.id(), ride.id());

        // Then
        assertThatThrownBy(() -> service.goOffline(ayo.id()))
                .hasMessage("Finish or cancel your current ride before going offline");

        // When
        service.cancelRide(mira.id(), ride.id());
        service.goOffline(ayo.id());

        // Then
        assertThat(ayo.status()).isEqualTo(DriverStatus.OFFLINE);
        assertThatThrownBy(() -> service.goOffline(ayo.id())).hasMessage("Ayo is already offline");
    }

    @Test
    @DisplayName("Rider and driver rate each other once, only after a completed ride, with 1 to 5 stars")
    void ratingsAreOncePerRideAndOnlyAfterIt() {
        // Given
        Driver bea = online("Bea", ECONOMY, 0.5, 0);
        Rider mira = rider("Mira");
        Rider noor = rider("Noor");
        Ride ride = onTrip(mira, bea);

        // When / Then
        assertThatThrownBy(() -> service.rateDriver(mira.id(), ride.id(), 5))
                .hasMessage("You can rate a ride once it is completed");

        // When
        driveNorth(bea, 0.5, 6);
        service.completeTrip(bea.id(), ride.id());
        service.rateDriver(mira.id(), ride.id(), 5);
        service.rateRider(bea.id(), ride.id(), 4);

        // Then
        assertThat(bea.rating().average()).isEqualTo(5.0);
        assertThat(bea.rating().count()).isEqualTo(1);
        assertThat(mira.rating().average()).isEqualTo(4.0);
        assertThatThrownBy(() -> service.rateDriver(mira.id(), ride.id(), 4)).hasMessage("You have already rated this ride");
        assertThatThrownBy(() -> service.rateRider(bea.id(), ride.id(), 6)).hasMessage("Ratings are 1 to 5 stars");
        assertThatThrownBy(() -> service.rateDriver(noor.id(), ride.id(), 1)).hasMessage("This is not your ride");
    }

    @Test
    @DisplayName("Another driver cannot accept, arrive at, start, complete or cancel someone else's ride, nor another rider cancel it")
    void onlyTheRidesDriverCanActOnIt() {
        // Given
        Driver bea = online("Bea", ECONOMY, 0.5, 0);
        Driver ayo = online("Ayo", ECONOMY, 1, 0);
        Rider mira = rider("Mira");
        Rider noor = rider("Noor");
        Ride ride = request(mira, ECONOMY);

        // When / Then
        assertThatThrownBy(() -> service.acceptOffer(ayo.id(), ride.id())).hasMessage("This ride is no longer available");

        // When
        service.acceptOffer(bea.id(), ride.id());

        // Then
        assertThatThrownBy(() -> service.driverArrived(ayo.id(), ride.id())).hasMessage("This is not your ride");
        assertThatThrownBy(() -> service.startTrip(ayo.id(), ride.id(), ride.pickupPin())).hasMessage("This is not your ride");
        assertThatThrownBy(() -> service.completeTrip(ayo.id(), ride.id())).hasMessage("This is not your ride");
        assertThatThrownBy(() -> service.cancelByDriver(ayo.id(), ride.id())).hasMessage("This is not your ride");
        assertThatThrownBy(() -> service.cancelRide(noor.id(), ride.id())).hasMessage("This is not your ride");
        assertThatThrownBy(() -> service.completeTrip(bea.id(), ride.id()))
                .hasMessage("Ride " + ride.id() + " is waiting for its driver and cannot be completed");
    }

    @Test
    @DisplayName("Under random concurrent requests, offers, accepts, declines and cancellations, drivers and rides always agree")
    void driversAndRidesAgreeUnderConcurrency() {
        // Given
        List<Driver> fleet = IntStream.range(0, 8).mapToObj(i -> online("Driver" + i, ECONOMY, 0.2 * (i + 1), 0)).toList();
        List<Rider> riders = IntStream.range(0, 24).mapToObj(i -> rider("Rider" + i)).toList();
        Set<String> rideIds = ConcurrentHashMap.newKeySet();
        AtomicInteger unexpected = new AtomicInteger();
        CountDownLatch start = new CountDownLatch(1);

        // When
        try (ExecutorService pool = Executors.newVirtualThreadPerTaskExecutor()) {
            for (int thread = 0; thread < 8; thread++) {
                Random random = new Random(thread);
                pool.submit(() -> {
                    start.await();
                    for (int step = 0; step < 300; step++) {
                        try {
                            randomStep(random, fleet, riders, rideIds);
                        } catch (RideSharingException lostARace) {
                            // another thread got there first: exactly the situation under test
                        } catch (RuntimeException e) {
                            unexpected.incrementAndGet();
                        }
                    }
                    return null;
                });
            }
            start.countDown();
        }

        // Then
        assertThat(unexpected).hasValue(0);
        for (Driver driver : fleet) {
            Driver.State state = driver.state();
            switch (state.status()) {
                case OFFERED -> assertThat(service.ride(state.rideId()).pendingOffer()).map(Offer::driverId)
                        .contains(driver.id());
                case EN_ROUTE -> {
                    assertThat(service.ride(state.rideId()).status()).isEqualTo(RideStatus.ACCEPTED);
                    assertThat(service.ride(state.rideId()).driver()).contains(driver);
                }
                default -> assertThat(state.status()).isEqualTo(DriverStatus.AVAILABLE);
            }
        }
        for (String rideId : rideIds) {
            Ride ride = service.ride(rideId);
            ride.pendingOffer().ifPresent(offer -> assertThat(service.driver(offer.driverId()).state())
                    .isEqualTo(new Driver.State(DriverStatus.OFFERED, rideId)));
            if (ride.status() == RideStatus.ACCEPTED) {
                assertThat(ride.driver().orElseThrow().state()).isEqualTo(new Driver.State(DriverStatus.EN_ROUTE, rideId));
            }
            assertThat(payments.state(ride.authorizationId()))
                    .isEqualTo(ride.status().isActive() ? AUTHORIZED : VOIDED);
        }
        Map<String, Long> activePerRider = rideIds.stream().map(service::ride).filter(ride -> ride.status().isActive())
                .collect(Collectors.groupingBy(ride -> ride.rider().id(), Collectors.counting()));
        assertThat(activePerRider.values()).allMatch(count -> count == 1);
    }

    @Test
    @DisplayName("A driver app repeating accept, arrive, start or complete after a timeout gets the first result again")
    void driverRetriesAreIdempotent() {
        // Given
        Driver bea = online("Bea", ECONOMY, 0.5, 0);
        Rider mira = rider("Mira");
        Ride ride = accepted(mira, bea);
        int riderMessages = notifier.riderMessages().size();

        // When
        Ride again = service.acceptOffer(bea.id(), ride.id());

        // Then
        assertThat(again).isSameAs(ride);
        assertThat(notifier.riderMessages()).hasSize(riderMessages);

        // When
        drive(bea, PICKUP);
        service.driverArrived(bea.id(), ride.id());
        service.driverArrived(bea.id(), ride.id());
        service.startTrip(bea.id(), ride.id(), ride.pickupPin());
        service.startTrip(bea.id(), ride.id(), ride.pickupPin());
        driveNorth(bea, 0.5, 6);
        Receipt first = service.completeTrip(bea.id(), ride.id());
        Receipt retried = service.completeTrip(bea.id(), ride.id());

        // Then
        assertThat(retried).isSameAs(first);
        assertThat(payments.netCharged("card-mira")).isEqualTo(Money.of("11.40"));
        assertThat(ride.status()).isEqualTo(RideStatus.COMPLETED);
    }

    @Test
    @DisplayName("If the driver's phone goes quiet for two minutes on the way, the ride goes to another driver at the same price")
    void aDriverWhoGoesSilentOnTheWayIsReplaced() {
        // Given
        Driver bea = online("Bea", ECONOMY, 0.5, 0);
        Driver ayo = online("Ayo", ECONOMY, 1, 0);
        Rider mira = rider("Mira");
        Ride ride = accepted(mira, bea);

        // When
        clock.advance(Duration.ofSeconds(119));
        ping(ayo);
        service.processTimeouts();

        // Then
        assertThat(ride.status()).isEqualTo(RideStatus.ACCEPTED);

        // When
        clock.advance(Duration.ofSeconds(1));
        ping(ayo);
        service.processTimeouts();

        // Then
        assertThat(ride.status()).isEqualTo(RideStatus.MATCHING);
        assertThat(offeredDriver(ride)).isSameAs(ayo);
        assertThat(ride.upfrontPrice()).isEqualTo(Money.of("11.40"));
        assertThat(bea.status()).as("a free driver who went quiet goes offline").isEqualTo(DriverStatus.OFFLINE);
        assertThat(notifier.riderMessages())
                .contains("Mira: We lost contact with your driver; finding you another driver at the same price");
    }

    // ------------------------------------------------------------------ payments without an answer

    @Test
    @DisplayName("If the answer to the card hold is lost, asking again with the same quote finds the same hold")
    void aLostAnswerAtTheRequestLeavesOneCardHold() {
        // Given
        online("Ayo", ECONOMY, 1, 0);
        Rider mira = rider("Mira");
        RideRequest request = requestFor(mira, service.quote(mira.id(), PICKUP, DROPOFF, ECONOMY));
        provider.loseNextAnswer();
        assertThatThrownBy(() -> service.requestRide(request)).hasMessage("Payment provider timed out");

        // When
        Ride ride = service.requestRide(request);

        // Then
        assertThat(ride.status()).isEqualTo(RideStatus.MATCHING);
        assertThat(payments.openHolds("card-mira")).isEqualTo(1);
    }

    @Test
    @DisplayName("A cancellation stands while the payment provider is down: the driver is free and the fee is taken later")
    void aCancellationStandsWhenTheProviderDoesNotAnswer() {
        // Given
        Driver ayo = online("Ayo", ECONOMY, 1, 0);
        Rider mira = rider("Mira");
        Ride ride = accepted(mira, ayo);
        clock.advance(Duration.ofSeconds(150));
        provider.down(true);

        // When
        Cancellation cancellation = service.cancelRide(mira.id(), ride.id());

        // Then
        assertThat(cancellation.fee()).isEqualTo(Money.of("4.00"));
        assertThat(ride.status()).isEqualTo(RideStatus.CANCELLED);
        assertThat(ayo.status()).isEqualTo(DriverStatus.AVAILABLE);

        // When
        service.processTimeouts();
        provider.down(false);
        service.processTimeouts();
        service.processTimeouts();

        // Then
        assertThat(payments.netCharged("card-mira")).isEqualTo(Money.of("4.00"));
        assertThat(payments.openHolds("card-mira")).isZero();
    }

    @Test
    @DisplayName("When nobody is found while the provider is down, every waiting ride closes and the holds are released later")
    void unmatchedRidesCloseWhenTheProviderIsDown() {
        // Given
        Ride first = request(rider("Mira"), ECONOMY);
        Ride second = request(rider("Noor"), ECONOMY);
        clock.advance(Duration.ofMinutes(3));
        provider.down(true);

        // When
        service.processTimeouts();

        // Then
        assertThat(List.of(first, second)).extracting(Ride::status).containsOnly(RideStatus.UNMATCHED);

        // When
        provider.down(false);
        service.processTimeouts();

        // Then
        assertThat(payments.openHolds("card-mira") + payments.openHolds("card-noor")).isZero();
    }

    @Test
    @DisplayName("A trip ends once, at one price, even if the provider does not answer; the money follows")
    void aTripEndsWhenTheProviderDoesNotAnswer() {
        // Given
        Driver bea = online("Bea", ECONOMY, 0.5, 0);
        Rider mira = rider("Mira");
        Ride ride = onTrip(mira, bea);
        driveNorth(bea, 0.5, 8);
        provider.down(true);

        // When
        Receipt receipt = service.completeTrip(bea.id(), ride.id());
        clock.advance(Duration.ofMinutes(4));

        // Then
        assertThat(bea.status()).isEqualTo(DriverStatus.AVAILABLE);
        assertThat(service.completeTrip(bea.id(), ride.id())).isEqualTo(receipt);

        // When
        mira.updateCard("card-mira-2");
        provider.down(false);
        provider.loseNextAnswer();
        service.processTimeouts();
        service.processTimeouts();

        // Then
        assertThat(payments.netCharged("card-mira")).isEqualTo(receipt.total()).isEqualTo(Money.of("12.60"));
        assertThat(payments.netCharged("card-mira-2")).isEqualTo(Money.ZERO);
        assertThat(mira.unpaid()).isEqualTo(Money.ZERO);
    }

    @Test
    @DisplayName("If the provider answers late that the card declined the extra, the rider owes it once")
    void anExtraDeclinedLaterIsOwed() {
        // Given
        Driver bea = online("Bea", ECONOMY, 0.5, 0);
        Rider mira = rider("Mira");
        Ride ride = onTrip(mira, bea);
        driveNorth(bea, 0.5, 8);
        provider.down(true);
        service.completeTrip(bea.id(), ride.id());

        // When
        payments.decline("card-mira");
        provider.down(false);
        service.processTimeouts();
        service.processTimeouts();

        // Then
        assertThat(payments.netCharged("card-mira")).isEqualTo(Money.of("11.40"));
        assertThat(mira.unpaid()).isEqualTo(Money.of("1.20"));
    }

    @Test
    @DisplayName("A balance whose payment got no answer is paid once, on the first card, even if the rider changes the card")
    void anUnansweredSettlementIsNotPaidTwice() {
        // Given
        Rider mira = rider("Mira");
        mira.owe(Money.of("1.20"));
        provider.loseNextAnswer();
        assertThatThrownBy(() -> service.settleBalance(mira.id())).hasMessage("Payment provider timed out");
        mira.updateCard("card-mira-2");

        // When
        service.settleBalance(mira.id());

        // Then
        assertThat(mira.unpaid()).isEqualTo(Money.ZERO);
        assertThat(payments.netCharged("card-mira")).isEqualTo(Money.of("1.20"));
        assertThat(payments.netCharged("card-mira-2")).isEqualTo(Money.ZERO);
    }

    @Test
    @DisplayName("If the balance grows after a payment without an answer, that payment is finished first, then the rest is paid")
    void aBalanceThatGrowsDuringASettlementCanBePaid() {
        // Given
        Rider mira = rider("Mira");
        mira.owe(Money.of("1.20"));
        provider.loseNextAnswer();
        assertThatThrownBy(() -> service.settleBalance(mira.id())).hasMessage("Payment provider timed out");
        mira.owe(Money.of("2.00")); // an extra of an earlier ride, declined late

        // When
        Money first = service.settleBalance(mira.id());
        Money rest = service.settleBalance(mira.id());

        // Then
        assertThat(first).isEqualTo(Money.of("1.20"));
        assertThat(rest).isEqualTo(Money.of("2.00"));
        assertThat(mira.unpaid()).isEqualTo(Money.ZERO);
        assertThat(payments.netCharged("card-mira")).isEqualTo(Money.of("3.20"));
    }

    // ------------------------------------------------------------------ helpers

    private RideService newService(SurgePricing surge) {
        drivers.clear();
        payments = new SimulatedPaymentGateway();
        provider = new FlakyPayments(payments);
        notifier = new RecordingNotifier();
        return new RideService(RideSettings.defaults(), clock, FARES, surge, new TravelEstimator(1.0, 30),
                DriverRanker.quickestPickup(), provider, notifier, new Random(42));
    }

    private static GeoPoint at(double northKm, double eastKm) {
        return CENTRE.offsetKm(northKm, eastKm);
    }

    private Driver online(String name, RideType type, double northKm, double eastKm) {
        String model = switch (type) {
            case ECONOMY -> "white hatchback";
            case XL -> "grey van";
            case PREMIUM -> "black saloon";
        };
        Driver driver = service.registerDriver(name, new Vehicle(name.toUpperCase() + "-1", model, type));
        service.goOnline(driver.id(), at(northKm, eastKm));
        drivers.add(driver);
        return driver;
    }

    private Rider rider(String name) {
        return service.registerRider(name, "card-" + name.toLowerCase());
    }

    private RideRequest requestFor(Rider rider, Quote quote) {
        return new RideRequest("key-" + keys.incrementAndGet(), rider.id(), quote.id());
    }

    /** Quotes the pickup to the drop-off and requests it; online drivers ping first, as their phones do every few seconds. */
    private Ride request(Rider rider, RideType type) {
        drivers.forEach(this::ping);
        Quote quote = service.quote(rider.id(), PICKUP, DROPOFF, type);
        return service.requestRide(requestFor(rider, quote));
    }

    private void ping(Driver driver) {
        Instant now = clock.instant();
        if (driver.status() != DriverStatus.OFFLINE && (driver.lastSentAt() == null || driver.lastSentAt().isBefore(now))) {
            service.updateLocation(driver.id(), driver.location(), now);
        }
    }

    private Driver offeredDriver(Ride ride) {
        return service.driver(ride.pendingOffer().orElseThrow().driverId());
    }

    private Ride accepted(Rider rider, Driver driver) {
        Ride ride = request(rider, ECONOMY);
        assertThat(offeredDriver(ride)).isSameAs(driver);
        return service.acceptOffer(driver.id(), ride.id());
    }

    private Ride arrived(Rider rider, Driver driver) {
        Ride ride = accepted(rider, driver);
        drive(driver, PICKUP);
        service.driverArrived(driver.id(), ride.id());
        return ride;
    }

    private Ride onTrip(Rider rider, Driver driver) {
        Ride ride = arrived(rider, driver);
        service.startTrip(driver.id(), ride.id(), ride.pickupPin());
        return ride;
    }

    /** One ping a second after the clock's current time. */
    private void drive(Driver driver, GeoPoint to) {
        clock.advance(Duration.ofSeconds(1));
        service.updateLocation(driver.id(), to, clock.instant());
    }

    /** Pings due north of the pickup every 0.5 km, 30 seconds apart (60 km/h). */
    private void driveNorth(Driver driver, double fromKm, double toKm) {
        for (double km = fromKm; km <= toKm + 1e-9; km += 0.5) {
            clock.advance(Duration.ofSeconds(30));
            service.updateLocation(driver.id(), at(km, 0), clock.instant());
        }
    }

    private void randomStep(Random random, List<Driver> fleet, List<Rider> riders, Set<String> rideIds) {
        switch (random.nextInt(4)) {
            case 0 -> {
                Rider rider = riders.get(random.nextInt(riders.size()));
                Quote quote = service.quote(rider.id(), PICKUP, DROPOFF, ECONOMY);
                rideIds.add(service.requestRide(requestFor(rider, quote)).id());
            }
            case 1 -> {
                Driver driver = fleet.get(random.nextInt(fleet.size()));
                Driver.State state = driver.state();
                if (state.status() == DriverStatus.OFFERED) {
                    if (random.nextBoolean()) {
                        service.acceptOffer(driver.id(), state.rideId());
                    } else {
                        service.declineOffer(driver.id(), state.rideId());
                    }
                } else if (state.status() == DriverStatus.EN_ROUTE && random.nextInt(4) == 0) {
                    service.cancelByDriver(driver.id(), state.rideId());
                }
            }
            case 2 -> {
                List<String> known = List.copyOf(rideIds);
                if (!known.isEmpty()) {
                    Ride ride = service.ride(known.get(random.nextInt(known.size())));
                    service.cancelRide(ride.rider().id(), ride.id());
                }
            }
            default -> service.processTimeouts();
        }
    }
}
