package com.lld.ridesharing.ride;

import com.lld.ridesharing.RideSharingException;
import com.lld.ridesharing.driver.Driver;
import com.lld.ridesharing.driver.DriverStatus;
import com.lld.ridesharing.geo.DriverIndex;
import com.lld.ridesharing.geo.GeoPoint;
import com.lld.ridesharing.geo.TravelEstimator;
import com.lld.ridesharing.matching.Candidate;
import com.lld.ridesharing.matching.DriverMatcher;
import com.lld.ridesharing.matching.DriverRanker;
import com.lld.ridesharing.model.Money;
import com.lld.ridesharing.model.Rating;
import com.lld.ridesharing.model.RideType;
import com.lld.ridesharing.model.Rider;
import com.lld.ridesharing.model.Vehicle;
import com.lld.ridesharing.payment.PaymentDeclinedException;
import com.lld.ridesharing.payment.PaymentGateway;
import com.lld.ridesharing.pricing.FareCard;
import com.lld.ridesharing.pricing.Quote;
import com.lld.ridesharing.pricing.SurgePricing;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.EnumMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Queue;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionException;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.BooleanSupplier;
import java.util.function.Supplier;
import java.util.random.RandomGenerator;

/**
 * Facade for riders, drivers and the dispatch timer ({@link #processTimeouts}, run every second).
 *
 * <p>Locks: each ride has its own lock; drivers change state by compare-and-set and take no lock; a driver's
 * location lock is never held together with a ride's lock. A ride's lock may be followed by the rider's monitor
 * (unpaid balance). With no cycle among these, nothing can deadlock.
 *
 * <p>Payments: how a ride ends is decided first, and the money follows ({@link #pay}). If the provider doesn't
 * answer, the timer sends the same payment again, so a lost answer never leaves a ride half ended.
 */
public final class RideService {

    private record Claim(RideRequest request, CompletableFuture<Ride> result) {
    }

    private final RideSettings settings;
    private final Clock clock;
    private final Map<RideType, FareCard> fares;
    private final SurgePricing surge;
    private final TravelEstimator travel;
    private final PaymentGateway payments;
    private final Notifier notifier;
    private final RandomGenerator random;
    private final DriverIndex index = new DriverIndex();
    private final DriverMatcher matcher;

    private final Map<String, Rider> riders = new ConcurrentHashMap<>();
    private final Map<String, Driver> drivers = new ConcurrentHashMap<>();
    private final Map<String, Quote> quotes = new ConcurrentHashMap<>();
    private final Map<String, Ride> rides = new ConcurrentHashMap<>();
    private final Map<String, String> activeRideOf = new ConcurrentHashMap<>();
    private final Set<String> matching = ConcurrentHashMap.newKeySet();
    private final Map<String, Claim> requests = new ConcurrentHashMap<>();
    private final Queue<Runnable> unansweredPayments = new ConcurrentLinkedQueue<>();
    private final AtomicLong riderIds = new AtomicLong();
    private final AtomicLong driverIds = new AtomicLong();
    private final AtomicLong quoteIds = new AtomicLong();
    private final AtomicLong rideIds = new AtomicLong(1000);

    /** {@code random} makes pickup PINs and must be thread-safe ({@code SecureRandom} in production). */
    public RideService(RideSettings settings, Clock clock, Map<RideType, FareCard> fares, SurgePricing surge,
                       TravelEstimator travel, DriverRanker ranker, PaymentGateway payments, Notifier notifier,
                       RandomGenerator random) {
        this.settings = settings;
        this.clock = clock;
        this.fares = new EnumMap<>(fares);
        this.surge = surge;
        this.travel = travel;
        this.payments = payments;
        this.notifier = notifier;
        this.random = random;
        this.matcher = new DriverMatcher(index, drivers::get, travel, ranker, settings.staleAfter());
    }

    public Rider registerRider(String name, String cardToken) {
        Rider rider = new Rider("R" + riderIds.incrementAndGet(), name, cardToken);
        riders.put(rider.id(), rider);
        return rider;
    }

    public Driver registerDriver(String name, Vehicle vehicle) {
        Driver driver = new Driver("D" + driverIds.incrementAndGet(), name, vehicle);
        drivers.put(driver.id(), driver);
        return driver;
    }

    // ---------------------------------------------------------------- drivers: online, offline, location

    public void goOnline(String driverId, GeoPoint at) {
        Driver driver = driver(driverId);
        driver.whileLocating(() -> {
            if (driver.status() != DriverStatus.OFFLINE) {
                throw new RideSharingException(driver.name() + " is already online");
            }
            driver.placeAt(at, clock.instant());
            index.update(driverId, at);
            driver.goOnline();
            return null;
        });
    }

    public void goOffline(String driverId) {
        Driver driver = driver(driverId);
        driver.whileLocating(() -> {
            if (!driver.goOffline()) {
                throw new RideSharingException(switch (driver.status()) {
                    case OFFLINE -> driver.name() + " is already offline";
                    case OFFERED -> "Please answer the ride offer first";
                    default -> "Finish or cancel your current ride before going offline";
                });
            }
            index.remove(driverId);
            return null;
        });
    }

    /**
     * A GPS ping, stamped by the phone. Returns false, changing nothing, for a ping older than or equal to the
     * last one (they arrive out of order) or stamped further in the future than the allowed clock skew.
     */
    public boolean updateLocation(String driverId, GeoPoint point, Instant sentAt) {
        Driver driver = driver(driverId);
        Instant now = clock.instant();
        if (sentAt.isAfter(now.plus(settings.maxClockSkew()))) {
            return false;
        }
        return driver.whileLocating(() -> {
            Instant last = driver.lastSentAt();
            if (last != null && !sentAt.isAfter(last)) {
                return false;
            }
            driver.locate(point, sentAt, now);
            Driver.State state = driver.state();
            if (state.status() != DriverStatus.OFFLINE) {
                index.update(driverId, point);
            }
            if (state.status() == DriverStatus.ON_TRIP) {
                Ride ride = rides.get(state.rideId());
                if (ride != null) {
                    ride.track(point, sentAt, settings.maxSpeedKmh());
                }
            }
            return true;
        });
    }

    // ---------------------------------------------------------------- riders: prices and requests

    /** An upfront price, valid for a few minutes, with the time for the nearest free driver to arrive. */
    public Quote quote(String riderId, GeoPoint pickup, GeoPoint dropoff, RideType type) {
        Rider rider = rider(riderId);
        FareCard card = fareCard(type);
        double km = round2(travel.routeKm(pickup, dropoff));
        if (km < 0.1) {
            throw new RideSharingException("Pickup and drop-off are too close together");
        }
        Instant now = clock.instant();
        Duration tripTime = travel.duration(km);
        double multiplier = surgeAt(pickup, type);
        Optional<Duration> eta = matcher.candidates(pickup, type, widestRadius(), Set.of(), now).stream()
                .findFirst().map(Candidate::eta);
        Quote quote = new Quote("Q" + quoteIds.incrementAndGet(), rider.id(), type, pickup, dropoff, km, tripTime,
                multiplier, card.price(km, tripTime, multiplier), now.plus(settings.quoteValidity()), eta);
        quotes.put(quote.id(), quote);
        return quote;
    }

    /** One quote per ride type offered, as on the app's choose-a-ride screen. */
    public List<Quote> quotes(String riderId, GeoPoint pickup, GeoPoint dropoff) {
        return fares.keySet().stream().map(type -> quote(riderId, pickup, dropoff, type)).toList();
    }

    public double surgeAt(GeoPoint pickup, RideType type) {
        Instant now = clock.instant();
        String zone = surge.zoneOf(pickup);
        return surge.multiplier(surge.recentRequests(zone, type, now), matcher.freeDriversIn(zone, type, now));
    }

    /**
     * Accepts a quote: holds the upfront price on the card and starts looking for a driver. Retries with the same
     * key return the same ride; a rider has one ride at a time; a quote is used once.
     */
    public Ride requestRide(RideRequest request) {
        return once(request, () -> {
            Rider rider = rider(request.riderId());
            Quote quote = quotes.get(request.quoteId());
            if (quote == null || !quote.riderId().equals(rider.id())) {
                throw new RideSharingException("Unknown quote " + request.quoteId());
            }
            Instant now = clock.instant();
            if (quote.isExpired(now)) {
                throw new RideSharingException("This price has expired; please check the new price");
            }
            Money unpaid = rider.unpaid();
            if (unpaid.isPositive()) {
                throw new RideSharingException("Please pay the " + unpaid + " left from your last ride first");
            }
            String rideId = "T" + rideIds.incrementAndGet();
            if (activeRideOf.putIfAbsent(rider.id(), rideId) != null) {
                throw new RideSharingException("You already have a ride in progress");
            }
            try {
                if (!quotes.containsKey(quote.id())) { // used by a ride that has ended since we looked
                    throw new RideSharingException("Unknown quote " + quote.id());
                }
                // Keyed by the quote: if the answer is lost, trying again finds the same hold.
                String card = rider.cardToken();
                String authorization = payments.authorize(quote.id() + "/" + card, card, quote.fare());
                Ride ride = new Ride(rideId, rider, quote, newPin(), now, authorization,
                        now.plus(settings.matchingTimeout()));
                rides.put(rideId, ride);
                quotes.remove(quote.id());
                surge.recordRequest(surge.zoneOf(quote.pickup()), quote.type(), now);
                notifier.toRider(rider, "Finding a driver for your " + quote.type().label() + " ride");
                matching.add(rideId);
                ride.locked(() -> {
                    dispatch(ride, clock.instant());
                    return null;
                });
                return ride;
            } catch (RuntimeException e) {
                activeRideOf.remove(rider.id(), rideId);
                throw e;
            }
        });
    }

    // ---------------------------------------------------------------- dispatch: one offer at a time

    public Ride acceptOffer(String driverId, String rideId) {
        Driver driver = driver(driverId);
        Ride ride = ride(rideId);
        return ride.locked(() -> {
            if (isRetryBy(ride, driver)) {
                return ride;
            }
            Instant now = clock.instant();
            Offer offer = ride.pendingOffer().filter(open -> open.driverId().equals(driverId)).orElse(null);
            if (offer == null) {
                throw new RideSharingException(ride.status() == RideStatus.CANCELLED
                        ? "The rider cancelled this ride" : "This ride is no longer available");
            }
            if (offer.isExpired(now)) {
                endOffer(ride);
                dispatch(ride, now);
                throw new RideSharingException("This offer has expired");
            }
            if (!driver.accept(rideId)) {
                throw new IllegalStateException(driver.name() + " was not held for ride " + rideId);
            }
            ride.assign(driver, now, offer.pickupEta());
            matching.remove(rideId);
            notifier.toRider(ride.rider(), String.format("%s is on the way in a %s, about %s away. Your PIN is %s",
                    driver.name(), driver.vehicle(), minutes(offer.pickupEta()), ride.pickupPin()));
            return ride;
        });
    }

    /** Declining twice, or after the offer lapsed, changes nothing. */
    public void declineOffer(String driverId, String rideId) {
        driver(driverId);
        Ride ride = ride(rideId);
        ride.locked(() -> {
            if (ride.pendingOffer().filter(open -> open.driverId().equals(driverId)).isPresent()) {
                endOffer(ride);
                dispatch(ride, clock.instant());
            }
            return null;
        });
    }

    /**
     * The dispatch timer: offers past their deadline go to the next driver, rides without an offer try again
     * (drivers may have come free), rides past the matching deadline give up, a driver whose phone went quiet
     * on the way to a pickup is replaced, and free drivers who went quiet go offline.
     */
    public void processTimeouts() {
        Instant now = clock.instant();
        for (int i = unansweredPayments.size(); i > 0; i--) {
            Optional.ofNullable(unansweredPayments.poll()).ifPresent(this::pay);
        }
        for (String rideId : List.copyOf(matching)) {
            Ride ride = rides.get(rideId);
            ride.locked(() -> {
                Offer offer = ride.pendingOffer().orElse(null);
                if (offer != null && offer.isExpired(now)) {
                    endOffer(ride);
                    notifier.toDriver(driver(offer.driverId()), "You missed a ride request");
                }
                dispatch(ride, now);
                return null;
            });
        }
        for (String rideId : List.copyOf(activeRideOf.values())) {
            Ride ride = rides.get(rideId);
            if (ride != null && ride.status() == RideStatus.ACCEPTED) {
                ride.locked(() -> {
                    replaceIfSilent(ride, now);
                    return null;
                });
            }
        }
        for (Driver driver : drivers.values()) {
            if (driver.status() == DriverStatus.AVAILABLE && !driver.isFresh(now, settings.staleAfter())) {
                driver.whileLocating(() -> {
                    if (!driver.isFresh(now, settings.staleAfter()) && driver.goOffline()) {
                        index.remove(driver.id());
                        notifier.toDriver(driver, "You are offline: we lost your phone's location");
                    }
                    return null;
                });
            }
        }
        quotes.values().removeIf(quote -> quote.isExpired(now));
    }

    /** Offers the ride to the best free driver; if nobody is free, it waits for the next tick. Ride locked. */
    private void dispatch(Ride ride, Instant now) {
        if (ride.status() != RideStatus.MATCHING || ride.pendingOffer().isPresent()) {
            return;
        }
        if (!now.isBefore(ride.matchingDeadline())) {
            ride.unmatched();
            closed(ride);
            pay(() -> payments.voidAuthorization(ride.authorizationId()));
            notifier.toRider(ride.rider(), "Sorry, no driver is free near you right now. You have not been charged");
            return;
        }
        for (double radius : settings.searchRadiiKm()) {
            for (Candidate candidate : matcher.candidates(ride.pickup(), ride.type(), radius,
                    ride.passedOverLocked(), now)) {
                Driver driver = candidate.driver();
                if (driver.reserve(ride.id())) {
                    ride.offerTo(new Offer(driver.id(), now, now.plus(settings.offerTimeout()), candidate.eta()));
                    notifier.toDriver(driver, String.format(
                            "New %s ride: pickup %s away, trip %.1f km. Accept within %d seconds",
                            ride.type().label(), minutes(candidate.eta()), ride.quote().distanceKm(),
                            settings.offerTimeout().toSeconds()));
                    return;
                }
            }
        }
    }

    /** The driver's phone went quiet on the way to the pickup: give the ride to someone else. Ride locked. */
    private void replaceIfSilent(Ride ride, Instant now) {
        Driver driver = ride.driver().orElse(null);
        if (ride.status() != RideStatus.ACCEPTED || driver == null || driver.isFresh(now, settings.driverLostAfter())) {
            return;
        }
        driver.leaveRide(ride.id());
        ride.rematch(now.plus(settings.matchingTimeout()));
        matching.add(ride.id());
        notifier.toRider(ride.rider(), "We lost contact with your driver; finding you another driver at the same price");
        dispatch(ride, now);
    }

    private void endOffer(Ride ride) {
        Offer ended = ride.endOffer();
        driver(ended.driverId()).release(ride.id());
    }

    // ---------------------------------------------------------------- pickup and trip

    public void driverArrived(String driverId, String rideId) {
        Driver driver = driver(driverId);
        Ride ride = ride(rideId);
        ride.locked(() -> {
            requireDriverOf(ride, driver);
            if (ride.status() == RideStatus.ARRIVED) {
                return null;
            }
            requireStatus(ride, RideStatus.ACCEPTED, "marked as arrived");
            double km = driver.location().distanceKm(ride.pickup());
            if (km > settings.arrivalRadiusKm()) {
                throw new RideSharingException(String.format("You are %.2f km from the pickup point", km));
            }
            ride.arrive(clock.instant());
            notifier.toRider(ride.rider(), driver.name() + " has arrived");
            return null;
        });
    }

    /** Starts the trip once the rider tells the driver the ride's PIN, so nobody gets into the wrong car. */
    public void startTrip(String driverId, String rideId, String pin) {
        Driver driver = driver(driverId);
        Ride ride = ride(rideId);
        ride.locked(() -> {
            requireDriverOf(ride, driver);
            if (ride.status() == RideStatus.IN_PROGRESS) {
                return null;
            }
            if (ride.status() == RideStatus.ACCEPTED) {
                throw new RideSharingException("Please mark your arrival first");
            }
            requireStatus(ride, RideStatus.ARRIVED, "started");
            if (!MessageDigest.isEqual(pin.getBytes(StandardCharsets.UTF_8),
                    ride.pickupPin().getBytes(StandardCharsets.UTF_8))) {
                throw new RideSharingException("That PIN does not match this ride; please check you have the right rider");
            }
            ride.start(clock.instant(), driver.location(), driver.lastSentAt());
            driver.startTrip(rideId);
            notifier.toRider(ride.rider(), "Your trip has started");
            return null;
        });
    }

    /**
     * Ends the trip at the driver's last good GPS point (a jump just before is ignored). Ending at the quoted
     * drop-off charges the upfront price; ending elsewhere is priced again from the GPS distance and time at the
     * quote's surge. Waiting beyond the free minutes is added. The card hold covers the upfront price; anything
     * more is charged separately. If the provider doesn't answer, the receipt counts the amount as paid; if the
     * card is declined later, the rider owes it.
     */
    public Receipt completeTrip(String driverId, String rideId) {
        Driver driver = driver(driverId);
        Ride ride = ride(rideId);
        return ride.locked(() -> {
            requireDriverOf(ride, driver);
            if (ride.status() == RideStatus.COMPLETED) {
                return ride.receipt().orElseThrow();
            }
            requireStatus(ride, RideStatus.IN_PROGRESS, "completed");
            Instant now = clock.instant();
            Quote quote = ride.quote();
            FareCard card = fareCard(quote.type());
            GeoPoint dropoff = ride.lastTrackedPoint() != null ? ride.lastTrackedPoint() : driver.location();
            Duration tripTime = Duration.between(ride.startedAt(), now);
            double km = round2(tripKm(ride, dropoff));
            boolean repriced = dropoff.distanceKm(quote.dropoff()) > settings.sameDropOffKm();
            Money fare = repriced ? card.price(km, tripTime, quote.surge()) : quote.fare();
            Money waiting = card.waiting(Duration.between(ride.arrivedAt(), ride.startedAt()), settings.freeWaiting());
            Money total = fare.plus(waiting);
            Money held = Money.min(total, quote.fare());
            pay(() -> payments.capture(ride.authorizationId(), held));
            Money unpaid = chargeExtra(ride, ride.rider().cardToken(), total.minus(held));
            Money earnings = total.minus(card.bookingFee()).percent(settings.driverSharePercent());
            Receipt receipt = new Receipt(rideId, ride.rider().name(), driver.name(), quote.type(), km, tripTime,
                    repriced, fare, waiting, total, total.minus(unpaid), unpaid, earnings, total.minus(earnings));
            driver.finishTrip(rideId);
            ride.complete(receipt);
            closed(ride);
            notifier.toRider(ride.rider(), "Thanks for riding with " + driver.name() + ". Total " + total);
            return receipt;
        });
    }

    /** The GPS distance; if the GPS dropped out (shorter than the straight line), the route estimate. */
    private double tripKm(Ride ride, GeoPoint dropoff) {
        double driven = ride.kmDriven();
        return driven >= ride.pickup().distanceKm(dropoff) ? driven : travel.routeKm(ride.pickup(), dropoff);
    }

    private Money chargeExtra(Ride ride, String card, Money extra) {
        if (!extra.isPositive()) {
            return Money.ZERO;
        }
        try {
            payments.charge(ride.id() + "/extra", card, extra);
            return Money.ZERO;
        } catch (PaymentDeclinedException e) {
            ride.rider().owe(extra);
            notifier.toRider(ride.rider(), "We could not charge " + extra + " for your ride; please update your card");
            return extra;
        } catch (RuntimeException noAnswer) {
            unansweredPayments.add(() -> chargeExtra(ride, card, extra));
            return Money.ZERO;
        }
    }

    /** Sends a payment that is safe to repeat. Without an answer it is kept for the next timer tick. */
    private void pay(Runnable payment) {
        try {
            payment.run();
        } catch (RuntimeException noAnswer) {
            unansweredPayments.add(payment);
        }
    }

    // ---------------------------------------------------------------- cancellations

    /**
     * Free while looking for a driver, for a short time after one accepts, and whenever the driver is much later
     * than promised; otherwise the ride type's cancellation fee. Cancelling again returns the first result.
     */
    public Cancellation cancelRide(String riderId, String rideId) {
        Ride ride = ride(rideId);
        requireRiderOf(ride, riderId);
        return ride.locked(() -> {
            if (ride.status() == RideStatus.CANCELLED) {
                return ride.cancellation().orElseThrow();
            }
            if (!Set.of(RideStatus.MATCHING, RideStatus.ACCEPTED, RideStatus.ARRIVED).contains(ride.status())) {
                throw new RideSharingException("Ride " + rideId + " is " + ride.status().label()
                        + " and cannot be cancelled");
            }
            Money fee = riderCancellationFee(ride, clock.instant());
            ride.pendingOffer().ifPresent(offer -> {
                endOffer(ride);
                notifier.toDriver(driver(offer.driverId()), "The rider cancelled the request");
            });
            ride.driver().ifPresent(assigned -> {
                assigned.leaveRide(rideId);
                notifier.toDriver(assigned, fee.isPositive()
                        ? "The rider cancelled; you will receive the cancellation fee" : "The rider cancelled the ride");
            });
            Cancellation cancellation = new Cancellation(rideId, "cancelled by the rider", fee);
            ride.cancel(cancellation);
            closed(ride);
            if (fee.isPositive()) {
                pay(() -> payments.capture(ride.authorizationId(), fee));
            } else {
                pay(() -> payments.voidAuthorization(ride.authorizationId()));
            }
            notifier.toRider(ride.rider(), fee.isPositive()
                    ? "Ride cancelled; a cancellation fee of " + fee + " was charged" : "Ride cancelled free of charge");
            return cancellation;
        });
    }

    private Money riderCancellationFee(Ride ride, Instant now) {
        if (ride.status() == RideStatus.MATCHING) {
            return Money.ZERO;
        }
        Instant driverThere = ride.arrivedAt() != null ? ride.arrivedAt() : now;
        if (driverThere.isAfter(ride.pickupDueBy().plus(settings.driverLateGrace()))) {
            return Money.ZERO;
        }
        if (ride.status() == RideStatus.ACCEPTED && now.isBefore(ride.acceptedAt().plus(settings.freeCancellation()))) {
            return Money.ZERO;
        }
        return cancellationFee(ride);
    }

    private Money cancellationFee(Ride ride) {
        return Money.min(fareCard(ride.type()).cancellationFee(), ride.upfrontPrice());
    }

    /** After waiting long enough at the pickup, the driver may leave; the rider pays the cancellation fee. */
    public Cancellation reportNoShow(String driverId, String rideId) {
        Driver driver = driver(driverId);
        Ride ride = ride(rideId);
        return ride.locked(() -> {
            requireDriverOf(ride, driver);
            requireStatus(ride, RideStatus.ARRIVED, "reported as a no-show");
            if (clock.instant().isBefore(ride.arrivedAt().plus(settings.noShowWait()))) {
                throw new RideSharingException("You can report a no-show after waiting "
                        + settings.noShowWait().toMinutes() + " minutes");
            }
            Money fee = cancellationFee(ride);
            pay(() -> payments.capture(ride.authorizationId(), fee));
            driver.leaveRide(rideId);
            Cancellation cancellation = new Cancellation(rideId, "the rider did not show up", fee);
            ride.cancel(cancellation);
            closed(ride);
            notifier.toRider(ride.rider(), "Your driver waited " + settings.noShowWait().toMinutes()
                    + " minutes and could not find you; a no-show fee of " + fee + " was charged");
            return cancellation;
        });
    }

    /** The driver gives the ride up before pickup: the rider keeps the price and gets the next driver. */
    public void cancelByDriver(String driverId, String rideId) {
        Driver driver = driver(driverId);
        Ride ride = ride(rideId);
        ride.locked(() -> {
            requireDriverOf(ride, driver);
            if (ride.status() != RideStatus.ACCEPTED && ride.status() != RideStatus.ARRIVED) {
                throw new RideSharingException("Ride " + rideId + " is " + ride.status().label()
                        + " and cannot be cancelled");
            }
            Instant now = clock.instant();
            driver.leaveRide(rideId);
            driver.recordCancellation();
            ride.rematch(now.plus(settings.matchingTimeout()));
            matching.add(rideId);
            notifier.toRider(ride.rider(), "Your driver cancelled; we are finding you another driver at the same price");
            dispatch(ride, now);
            return null;
        });
    }

    // ---------------------------------------------------------------- ratings and balances

    public void rateDriver(String riderId, String rideId, int stars) {
        Ride ride = ride(rideId);
        requireRiderOf(ride, riderId);
        rate(ride, stars, ride::markRatedByRider, () -> ride.driver().orElseThrow().rating());
    }

    public void rateRider(String driverId, String rideId, int stars) {
        Driver driver = driver(driverId);
        Ride ride = ride(rideId);
        requireDriverOf(ride, driver);
        rate(ride, stars, ride::markRatedByDriver, () -> ride.rider().rating());
    }

    private void rate(Ride ride, int stars, BooleanSupplier firstTime, Supplier<Rating> rating) {
        if (stars < 1 || stars > 5) {
            throw new RideSharingException("Ratings are 1 to 5 stars");
        }
        if (ride.status() != RideStatus.COMPLETED) {
            throw new RideSharingException("You can rate a ride once it is completed");
        }
        if (!firstTime.getAsBoolean()) {
            throw new RideSharingException("You have already rated this ride");
        }
        rating.get().add(stars);
    }

    /**
     * Charges what a declined card left unpaid, on the rider's current card, and returns the amount paid. If an
     * earlier try got no answer, that same payment is sent again.
     */
    public Money settleBalance(String riderId) {
        Rider rider = rider(riderId);
        synchronized (rider) {
            if (!rider.unpaid().isPositive()) {
                return Money.ZERO;
            }
            Rider.Settlement settlement = rider.settlement();
            try {
                payments.charge(settlement.key(), settlement.card(), settlement.amount());
            } catch (PaymentDeclinedException e) {
                rider.settlementDeclined();
                throw e;
            }
            rider.settled();
            notifier.toRider(rider, "Thank you: " + settlement.amount() + " of your balance is paid");
            return settlement.amount();
        }
    }

    // ---------------------------------------------------------------- lookups and helpers

    public Ride ride(String rideId) {
        return find(rides, rideId, "ride");
    }

    public Driver driver(String driverId) {
        return find(drivers, driverId, "driver");
    }

    public Rider rider(String riderId) {
        return find(riders, riderId, "rider");
    }

    private static <T> T find(Map<String, T> all, String id, String what) {
        T found = all.get(id);
        if (found == null) {
            throw new RideSharingException("Unknown " + what + " " + id);
        }
        return found;
    }

    private Ride once(RideRequest request, Supplier<Ride> action) {
        CompletableFuture<Ride> result = new CompletableFuture<>();
        Claim mine = new Claim(request, result);
        Claim first = requests.putIfAbsent(request.idempotencyKey(), mine);
        if (first != null) {
            if (!first.request().equals(request)) {
                throw new RideSharingException("Request " + request.idempotencyKey()
                        + " was already used for a different ride");
            }
            try {
                return first.result().join();
            } catch (CompletionException e) {
                throw e.getCause() instanceof RuntimeException cause ? cause : e;
            }
        }
        try {
            Ride ride = action.get();
            result.complete(ride);
            return ride;
        } catch (RuntimeException e) {
            requests.remove(request.idempotencyKey(), mine); // refusals are not remembered: the rider can retry
            result.completeExceptionally(e);
            throw e;
        }
    }

    /** The driver's app repeating an accept that already went through, after a timeout. */
    private static boolean isRetryBy(Ride ride, Driver driver) {
        return ride.driver().filter(assigned -> assigned == driver).isPresent()
                && Set.of(RideStatus.ACCEPTED, RideStatus.ARRIVED, RideStatus.IN_PROGRESS, RideStatus.COMPLETED)
                        .contains(ride.status());
    }

    private void closed(Ride ride) {
        matching.remove(ride.id());
        activeRideOf.remove(ride.rider().id(), ride.id());
    }

    private void requireDriverOf(Ride ride, Driver driver) {
        if (ride.driver().filter(assigned -> assigned == driver).isEmpty()) {
            throw new RideSharingException("This is not your ride");
        }
    }

    private static void requireRiderOf(Ride ride, String riderId) {
        if (!ride.rider().id().equals(riderId)) {
            throw new RideSharingException("This is not your ride");
        }
    }

    private static void requireStatus(Ride ride, RideStatus expected, String action) {
        if (ride.status() != expected) {
            throw new RideSharingException("Ride " + ride.id() + " is " + ride.status().label()
                    + " and cannot be " + action);
        }
    }

    private FareCard fareCard(RideType type) {
        FareCard card = fares.get(type);
        if (card == null) {
            throw new RideSharingException(type.label() + " rides are not offered here");
        }
        return card;
    }

    private double widestRadius() {
        return settings.searchRadiiKm().getLast();
    }

    private String newPin() {
        return String.format("%04d", random.nextInt(10_000));
    }

    private static double round2(double km) {
        return Math.round(km * 100) / 100.0;
    }

    /** Whole minutes, rounded up, at least one. */
    static String minutes(Duration duration) {
        return Math.max(1, (duration.toSeconds() + 59) / 60) + " min";
    }
}
