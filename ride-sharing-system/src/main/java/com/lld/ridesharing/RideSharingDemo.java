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
import com.lld.ridesharing.payment.SimulatedPaymentGateway;
import com.lld.ridesharing.pricing.FareCard;
import com.lld.ridesharing.pricing.Quote;
import com.lld.ridesharing.pricing.SurgePricing;
import com.lld.ridesharing.ride.Cancellation;
import com.lld.ridesharing.ride.Notifier;
import com.lld.ridesharing.ride.Offer;
import com.lld.ridesharing.ride.Receipt;
import com.lld.ridesharing.ride.Ride;
import com.lld.ridesharing.ride.RideRequest;
import com.lld.ridesharing.ride.RideService;
import com.lld.ridesharing.ride.RideSettings;
import com.lld.ridesharing.ride.RideStatus;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.EnumMap;
import java.util.List;
import java.util.Map;
import java.util.Random;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.stream.IntStream;

import static com.lld.ridesharing.model.RideType.ECONOMY;
import static com.lld.ridesharing.model.RideType.PREMIUM;
import static com.lld.ridesharing.model.RideType.XL;

/** A Friday evening in one city: prices, dispatch, a trip, surge, a race for drivers, cancellations and money. */
public final class RideSharingDemo {

    /** Centre of a precision-5 geohash cell, so the places below fall into predictable surge zones. */
    private static final GeoPoint STATION = Geohash.decode(Geohash.encode(new GeoPoint(40.4168, -3.7038), 5)).center();
    private static final GeoPoint OLD_TOWN = STATION.offsetKm(5, -1);
    private static final GeoPoint STADIUM = STATION.offsetKm(0, 8);
    private static final GeoPoint CONFERENCE_CENTRE = STATION.offsetKm(-7, -5);

    private final DemoClock clock = new DemoClock(Instant.parse("2026-06-05T17:00:00Z"));
    private final DemoNotifier notifier = new DemoNotifier();
    private final SimulatedPaymentGateway payments = new SimulatedPaymentGateway();
    private final RideService service = new RideService(RideSettings.defaults(), clock, fares(), surge(),
            TravelEstimator.city(), DriverRanker.quickestPickup(), payments, notifier, new Random(7));
    private final List<Driver> drivers = new ArrayList<>();
    private final List<String> cards = new ArrayList<>();
    private Money accountedFor = Money.ZERO;
    private int keys;

    public static void main(String[] args) throws Exception {
        new RideSharingDemo().run();
    }

    private void run() throws Exception {
        section("1. Drivers come online around Central Station");
        Driver ayo = online("Ayo", ECONOMY, STATION.offsetKm(0.8, 0));
        Driver bea = online("Bea", ECONOMY, STATION.offsetKm(0, 1.2));
        Driver cy = online("Cy", XL, STATION.offsetKm(-1.6, 0));
        online("Dara", PREMIUM, STATION.offsetKm(0, -2.0));
        online("Eli", ECONOMY, STATION.offsetKm(4.0, 0));
        Driver fay = online("Fay", ECONOMY, STADIUM.offsetKm(0.3, 0));
        for (Driver driver : drivers) {
            System.out.printf("  %-5s %-8s %-24s cell %s, surge zone %s, %.1f km from the station%n", driver.name(),
                    driver.vehicle().category().label(), driver.vehicle(), Geohash.encode(driver.location(), 7),
                    Geohash.encode(driver.location(), 5), driver.location().distanceKm(STATION));
        }

        section("2. Mira compares prices from Central Station to the Old Town");
        Rider mira = rider("Mira");
        for (Quote quote : service.quotes(mira.id(), STATION, OLD_TOWN)) {
            System.out.printf("  %-8s %6s   %.2f km, about %d min, nearest driver %s%n", quote.type().label(),
                    quote.fare(), quote.distanceKm(), quote.tripTime().toMinutes(),
                    quote.pickupEta().map(RideSharingDemo::minutes).map(m -> m + " away").orElse("none nearby"));
        }

        section("3. Mira books Economy; her app times out and retries with the same key");
        Quote quote = service.quote(mira.id(), STATION, OLD_TOWN, ECONOMY);
        RideRequest request = new RideRequest("mira-app-request-1", mira.id(), quote.id());
        Ride ride = service.requestRide(request);
        Ride retried = service.requestRide(request);
        System.out.printf("  First call %s, retry %s: one ride, %d card hold of %s%n", ride.id(), retried.id(),
                payments.openHolds(mira.cardToken()), payments.amount(ride.authorizationId()));

        section("4. One driver at a time: Ayo declines, Bea lets the offer lapse, Cy's XL car takes it");
        service.declineOffer(ayo.id(), ride.id());
        tick(Duration.ofSeconds(15));
        service.acceptOffer(cy.id(), ride.id());
        System.out.printf("  Offers sent: %d; passed over: %s%n", ride.offersSent(), names(ride));

        section("5. Pickup with a PIN, a GPS glitch on the way, drop-off at the Old Town");
        refused(() -> service.driverArrived(cy.id(), ride.id()));
        driveTo(cy, STATION, 4);
        service.driverArrived(cy.id(), ride.id());
        refused(() -> service.startTrip(cy.id(), ride.id(), "0000"));
        service.startTrip(cy.id(), ride.id(), ride.pickupPin());
        GeoPoint halfway = STATION.offsetKm(2.5, -0.5);
        driveTo(cy, STATION, halfway, 5);
        clock.advance(Duration.ofSeconds(30));
        service.updateLocation(cy.id(), STATION.offsetKm(2.5, 14), clock.instant());
        System.out.println("  GPS glitch: one ping puts Cy 14 km east of the road for 30 seconds");
        driveTo(cy, halfway, OLD_TOWN, 5);
        Receipt receipt = service.completeTrip(cy.id(), ride.id());
        accountedFor = accountedFor.plus(receipt.paid());
        service.rateDriver(mira.id(), ride.id(), 5);
        service.rateRider(cy.id(), ride.id(), 5);
        System.out.println(indent(receipt.describe()));
        System.out.printf("  The GPS distance ignores the glitch; ratings now: Cy %s, Mira %s%n", cy.rating(), mira.rating());

        section("6. A concert ends at the stadium: one free driver, many fans");
        Rider noor = rider("Noor");
        Quote early = service.quote(noor.id(), STADIUM, STATION, ECONOMY);
        System.out.printf("  Noor checks the price before the rush: %s at %.1fx%n", early.fare(), early.surge());
        List<Ride> fanRides = new ArrayList<>();
        for (int i = 1; i <= 5; i++) {
            Rider fan = rider("Fan" + i);
            Quote fanQuote = service.quote(fan.id(), STADIUM, STATION, ECONOMY);
            System.out.printf("  Fan%d is quoted %s at %.1fx%n", i, fanQuote.fare(), fanQuote.surge());
            fanRides.add(notifier.quietly(() -> service.requestRide(requestFor(fan, fanQuote))));
            if (i == 1) {
                notifier.quietly(() -> service.acceptOffer(fay.id(), fanRides.getFirst().id()));
            }
        }
        Ride noorRide = notifier.quietly(() -> service.requestRide(requestFor(noor, early)));
        System.out.printf("  Noor books with her earlier quote and pays %s, not the surge price%n", noorRide.upfrontPrice());
        notifier.quietly(() -> service.cancelRide(fanRides.getFirst().rider().id(), fanRides.getFirst().id()));
        service.goOffline(fay.id());
        System.out.println("  Fan1 cancels within two minutes (free) and Fay ends her shift");
        notifier.quietly(() -> {
            for (int step = 0; step < 6; step++) {
                tick(Duration.ofSeconds(30));
            }
            return null;
        });
        long unmatched = fanRides.stream().skip(1).filter(r -> r.status() == RideStatus.UNMATCHED).count()
                + (noorRide.status() == RideStatus.UNMATCHED ? 1 : 0);
        System.out.printf("  After three minutes, %d rides closed without a driver; their card holds were released%n",
                unmatched);

        section("7. Twelve riders and four drivers at the conference centre, all at the same moment");
        List<Driver> fleet = IntStream.range(1, 5)
                .mapToObj(i -> online("Gil" + i, ECONOMY, CONFERENCE_CENTRE.offsetKm(0.2 * i, 0))).toList();
        List<RideRequest> rush = IntStream.range(1, 13).mapToObj(i -> rider("Guest" + i))
                .map(guest -> requestFor(guest, service.quote(guest.id(), CONFERENCE_CENTRE, STATION, ECONOMY)))
                .toList();
        List<Ride> rushRides = notifier.quietly(() -> race(rush));
        List<Offer> offers = rushRides.stream().flatMap(r -> r.pendingOffer().stream()).toList();
        System.out.printf("  %d requests: %d offers to %d different drivers, %d rides waiting%n", rushRides.size(),
                offers.size(), offers.stream().map(Offer::driverId).distinct().count(), rushRides.size() - offers.size());
        notifier.quietly(() -> acceptAll(rushRides));
        long accepted = rushRides.stream().filter(r -> r.status() == RideStatus.ACCEPTED).count();
        long busy = fleet.stream().filter(d -> d.status() == DriverStatus.EN_ROUTE).count();
        System.out.printf("  All four accept at once: %d rides accepted, %d drivers busy, none on two rides%n",
                accepted, busy);
        notifier.quietly(() -> {
            rushRides.forEach(r -> service.cancelRide(r.rider().id(), r.id()));
            return null;
        });
        System.out.println("  Everyone cancels within two minutes: no one is charged");

        section("8. Cancellation fees and a no-show");
        Rider ola = rider("Ola");
        Ride olaRide = acceptedBy(ola, ayo);
        tick(Duration.ofSeconds(150));
        Cancellation late = service.cancelRide(ola.id(), olaRide.id());
        accountedFor = accountedFor.plus(late.fee());
        System.out.printf("  Ola cancels 2.5 minutes after Ayo accepted: fee %s%n", late.fee());
        Rider pia = rider("Pia");
        Ride piaRide = acceptedBy(pia, ayo);
        driveTo(ayo, STATION, 2);
        service.driverArrived(ayo.id(), piaRide.id());
        for (int minute = 0; minute < 5; minute++) {
            tick(Duration.ofMinutes(1));
        }
        Cancellation noShow = service.reportNoShow(ayo.id(), piaRide.id());
        accountedFor = accountedFor.plus(noShow.fee());

        section("9. A driver cancels: the rider keeps the price and gets the next driver");
        Rider rui = rider("Rui");
        Ride ruiRide = acceptedBy(rui, ayo);
        service.cancelByDriver(ayo.id(), ruiRide.id());
        service.acceptOffer(bea.id(), ruiRide.id());
        System.out.printf("  Rui's price is still %s; Ayo has %d cancellation%n", ruiRide.upfrontPrice(), ayo.cancellations());

        section("10. A longer trip, a declined card and a balance to settle");
        driveTo(bea, STATION, 3);
        service.driverArrived(bea.id(), ruiRide.id());
        service.startTrip(bea.id(), ruiRide.id(), ruiRide.pickupPin());
        driveTo(bea, OLD_TOWN, 10);
        driveTo(bea, OLD_TOWN.offsetKm(6, 0), 12);
        System.out.println("  Rui asks to go 6 km past the Old Town; his card then declines anything new");
        payments.decline(rui.cardToken());
        Receipt longer = service.completeTrip(bea.id(), ruiRide.id());
        accountedFor = accountedFor.plus(longer.paid());
        System.out.println(indent(longer.describe()));
        refused(() -> service.requestRide(requestFor(rui, service.quote(rui.id(), OLD_TOWN, STATION, ECONOMY))));
        rui.updateCard("card-rui-2");
        cards.add("card-rui-2");
        Money settled = service.settleBalance(rui.id());
        accountedFor = accountedFor.plus(settled);
        System.out.printf("  Rui adds a new card; %s of balance is paid and he can ride again%n", settled);

        section("11. Reconciliation");
        Money taken = cards.stream().map(payments::netCharged).reduce(Money.ZERO, Money::plus);
        long openHolds = cards.stream().mapToLong(payments::openHolds).sum();
        System.out.printf("  Money taken from cards %s; receipts, fees and settled balances %s: %s. Open card holds: %d%n",
                taken, accountedFor, taken.equals(accountedFor) ? "they match" : "MISMATCH", openHolds);
    }

    // ------------------------------------------------------------------ helpers

    private Driver online(String name, RideType type, GeoPoint at) {
        String model = switch (type) {
            case ECONOMY -> "white hatchback";
            case XL -> "grey van";
            case PREMIUM -> "black saloon";
        };
        Driver driver = service.registerDriver(name, new Vehicle(name.toUpperCase() + "-" + (100 + drivers.size()), model, type));
        service.goOnline(driver.id(), at);
        drivers.add(driver);
        return driver;
    }

    private Rider rider(String name) {
        Rider rider = service.registerRider(name, "card-" + name.toLowerCase());
        cards.add(rider.cardToken());
        return rider;
    }

    private RideRequest requestFor(Rider rider, Quote quote) {
        return new RideRequest("demo-" + (++keys), rider.id(), quote.id());
    }

    /** Requests from the station, expecting the offer to go to {@code driver}, who accepts it. */
    private Ride acceptedBy(Rider rider, Driver driver) {
        heartbeat();
        Ride ride = service.requestRide(requestFor(rider, service.quote(rider.id(), STATION, OLD_TOWN, ECONOMY)));
        return service.acceptOffer(ride.pendingOffer().filter(o -> o.driverId().equals(driver.id())).orElseThrow().driverId(), ride.id());
    }

    /** Time passes; every phone pings, then the dispatch timer runs. */
    private void tick(Duration step) {
        clock.advance(step);
        heartbeat();
        service.processTimeouts();
    }

    private void heartbeat() {
        Instant now = clock.instant();
        for (Driver driver : drivers) {
            if (driver.status() != DriverStatus.OFFLINE && (driver.lastSentAt() == null || driver.lastSentAt().isBefore(now))) {
                service.updateLocation(driver.id(), driver.location(), now);
            }
        }
    }

    private void driveTo(Driver driver, GeoPoint to, int steps) {
        driveTo(driver, driver.location(), to, steps);
    }

    /** Drives in a straight line in {@code steps} pings, 30 seconds apart; other phones keep pinging. */
    private void driveTo(Driver driver, GeoPoint from, GeoPoint to, int steps) {
        for (int i = 1; i <= steps; i++) {
            double f = (double) i / steps;
            clock.advance(Duration.ofSeconds(30));
            service.updateLocation(driver.id(), new GeoPoint(from.latitude() + (to.latitude() - from.latitude()) * f,
                    from.longitude() + (to.longitude() - from.longitude()) * f), clock.instant());
            heartbeat();
            service.processTimeouts();
        }
    }

    private List<Ride> race(List<RideRequest> requests) throws Exception {
        CountDownLatch start = new CountDownLatch(1);
        List<Future<Ride>> placed;
        try (ExecutorService pool = Executors.newVirtualThreadPerTaskExecutor()) {
            placed = requests.stream().map(r -> pool.submit(() -> {
                start.await();
                return service.requestRide(r);
            })).toList();
            start.countDown();
        }
        return placed.stream().map(Future::resultNow).toList();
    }

    private Void acceptAll(List<Ride> rides) {
        CountDownLatch start = new CountDownLatch(1);
        try (ExecutorService pool = Executors.newVirtualThreadPerTaskExecutor()) {
            for (Ride ride : rides) {
                ride.pendingOffer().ifPresent(offer -> pool.submit(() -> {
                    start.await();
                    return service.acceptOffer(offer.driverId(), ride.id());
                }));
            }
            start.countDown();
        }
        return null;
    }

    private String names(Ride ride) {
        return ride.passedOver().stream().map(id -> service.driver(id).name()).sorted().toList().toString();
    }

    private static void refused(Runnable action) {
        try {
            action.run();
            System.out.println("  (unexpectedly allowed)");
        } catch (RideSharingException e) {
            System.out.println("  Refused: " + e.getMessage());
        }
    }

    private static String minutes(Duration duration) {
        return Math.max(1, (duration.toSeconds() + 59) / 60) + " min";
    }

    private static String indent(String text) {
        return "  " + text.replace("\n", "\n  ");
    }

    private static void section(String title) {
        System.out.println();
        System.out.println(title);
    }

    private static Map<RideType, FareCard> fares() {
        Map<RideType, FareCard> fares = new EnumMap<>(RideType.class);
        fares.put(ECONOMY, FareCard.of("2.50", "1.10", "0.25", "6.00", "1.50", "4.00"));
        fares.put(XL, FareCard.of("3.50", "1.60", "0.35", "9.00", "1.50", "5.00"));
        fares.put(PREMIUM, FareCard.of("5.00", "2.20", "0.50", "14.00", "1.50", "7.00"));
        return fares;
    }

    private static SurgePricing surge() {
        return new SurgePricing(List.of(new SurgePricing.Step(1.5, 1.3), new SurgePricing.Step(2.0, 1.6),
                new SurgePricing.Step(3.0, 2.0)), Duration.ofMinutes(10), 5);
    }

    /** A clock the story moves forward. */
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

    /** Prints what each app would show; {@link #quietly} hides the noise of crowded scenes. */
    private static final class DemoNotifier implements Notifier {

        private volatile boolean quiet;

        <T> T quietly(Action<T> action) throws Exception {
            quiet = true;
            try {
                return action.run();
            } finally {
                quiet = false;
            }
        }

        @Override
        public void toRider(Rider rider, String message) {
            if (!quiet) {
                System.out.println("    " + rider.name() + "'s app: " + message);
            }
        }

        @Override
        public void toDriver(Driver driver, String message) {
            if (!quiet) {
                System.out.println("    " + driver.name() + "'s app: " + message);
            }
        }
    }

    @FunctionalInterface
    private interface Action<T> {
        T run() throws Exception;
    }
}
