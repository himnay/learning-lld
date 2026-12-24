package com.lld.fooddelivery.dispatch;

import com.lld.fooddelivery.FoodDeliveryException;
import com.lld.fooddelivery.geo.GeoPoint;
import com.lld.fooddelivery.geo.GridIndex;
import com.lld.fooddelivery.geo.TravelEstimator;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicLong;

/**
 * Finds partners for orders. One order is offered to one partner at a time; the partner accepts or
 * declines within the offer timeout, otherwise the order moves to the next best partner. Partners who
 * declined or let an offer expire are not asked again for that order. Orders nobody can take wait and are
 * retried whenever a partner becomes free.
 * <p>
 * Concurrency: every change to one order's dispatch (offer, accept, decline, expiry, cancel) runs while
 * holding that order's {@link DispatchRequest} monitor; a partner's state changes only by compare-and-set,
 * so two orders can never reserve the same partner. Offers are pushed to partners after the monitor is
 * released, so a partner app that answers straight away cannot deadlock with dispatch.
 */
public final class DispatchService {

    private static final System.Logger LOG = System.getLogger(DispatchService.class.getName());

    /** Orders still without a partner, and available partners, around a point. Feeds surge pricing. */
    public record DemandSupply(int waitingOrders, int availablePartners) { }

    private final Clock clock;
    private final TravelEstimator travel;
    private final AssignmentStrategy strategy;
    private final List<Double> searchRadiiKm;
    private final Duration offerTimeout;
    private final OfferListener listener;
    private final GridIndex index = new GridIndex(0.01); // about 1.1 km cells
    private final Map<String, DeliveryPartner> partners = new ConcurrentHashMap<>();
    private final Map<String, DispatchRequest> requests = new ConcurrentHashMap<>(); // not yet accepted
    private final Map<String, Offer> offers = new ConcurrentHashMap<>();             // order id -> open offer
    private final Map<String, Set<String>> excluded = new ConcurrentHashMap<>();     // order id -> do not ask again,
                                                                                     // kept until the order is over
    private final AtomicLong partnerIds = new AtomicLong();

    public DispatchService(Clock clock, TravelEstimator travel, AssignmentStrategy strategy, List<Double> searchRadiiKm,
                           Duration offerTimeout, OfferListener listener) {
        this.clock = clock;
        this.travel = travel;
        this.strategy = strategy;
        this.searchRadiiKm = List.copyOf(searchRadiiKm);
        this.offerTimeout = offerTimeout;
        this.listener = listener;
    }

    // ---- partners ---------------------------------------------------------------------------------

    public DeliveryPartner registerPartner(String name) {
        DeliveryPartner partner = new DeliveryPartner("p" + partnerIds.incrementAndGet(), name);
        partners.put(partner.id(), partner);
        return partner;
    }

    public DeliveryPartner partner(String partnerId) {
        DeliveryPartner partner = partners.get(partnerId);
        if (partner == null) {
            throw new FoodDeliveryException("Unknown partner " + partnerId);
        }
        return partner;
    }

    public void goOnline(String partnerId, GeoPoint location) {
        DeliveryPartner partner = partner(partnerId);
        PartnerState state = partner.state();
        if (state.status() != PartnerStatus.OFFLINE) {
            return;
        }
        index.put(partnerId, location);
        if (partner.transition(state, PartnerState.availableSince(clock.instant()))) {
            dispatchWaiting();
        }
    }

    public void goOffline(String partnerId) {
        DeliveryPartner partner = partner(partnerId);
        while (true) {
            PartnerState state = partner.state();
            switch (state.status()) {
                case OFFLINE -> {
                    return;
                }
                case BUSY -> throw new FoodDeliveryException(
                        "Deliver or hand back order " + state.orderId() + " before going offline");
                case OFFERED -> withdrawOffer(state.orderId(), partnerId);
                case AVAILABLE -> {
                    if (partner.transition(state, PartnerState.offline())) {
                        index.remove(partnerId);
                        return;
                    }
                }
            }
        }
    }

    public void updateLocation(String partnerId, GeoPoint location) {
        if (partner(partnerId).status() == PartnerStatus.OFFLINE) {
            throw new FoodDeliveryException("Go online to share your location");
        }
        index.put(partnerId, location);
    }

    public Optional<GeoPoint> location(String partnerId) {
        return Optional.ofNullable(index.position(partnerId));
    }

    // ---- orders ------------------------------------------------------------------------------------

    /** Starts looking for a partner, skipping {@code excludedPartners} and everyone who declined this order before. */
    public Optional<Offer> request(DispatchRequest request, Set<String> excludedPartners) {
        Optional<Offer> offer;
        synchronized (request) { // published under its monitor: nobody can offer it before the exclusions are set
            if (requests.putIfAbsent(request.orderId(), request) != null) {
                throw new FoodDeliveryException("Already looking for a partner for " + request.orderId());
            }
            excluded.computeIfAbsent(request.orderId(), id -> ConcurrentHashMap.newKeySet()).addAll(excludedPartners);
            offer = offerNext(request);
        }
        offer.ifPresent(this::push);
        return offer;
    }

    /** The partner takes the order. Throws if the offer is not theirs or has expired. Never calls out. */
    public void accept(String partnerId, String orderId) {
        DispatchRequest request = activeRequest(orderId);
        synchronized (request) {
            Offer offer = offers.get(orderId);
            if (offer == null || !offer.partnerId().equals(partnerId)) {
                throw new FoodDeliveryException("You have no open offer for order " + orderId);
            }
            if (!clock.instant().isBefore(offer.expiresAt())) {
                throw new FoodDeliveryException("The offer for order " + orderId + " has expired");
            }
            DeliveryPartner partner = partner(partnerId);
            PartnerState state = partner.state();
            if (state.status() != PartnerStatus.OFFERED || !orderId.equals(state.orderId())
                    || !partner.transition(state, state.busyWith(orderId))) {
                throw new FoodDeliveryException("You have no open offer for order " + orderId);
            }
            offers.remove(orderId);
            requests.remove(orderId);
        }
    }

    public void decline(String partnerId, String orderId) {
        DispatchRequest request = activeRequest(orderId);
        Optional<Offer> next;
        synchronized (request) {
            Offer offer = offers.get(orderId);
            if (offer == null || !offer.partnerId().equals(partnerId)) {
                throw new FoodDeliveryException("You have no open offer for order " + orderId);
            }
            next = passOn(request, offer);
        }
        next.ifPresent(this::push);
        dispatchWaiting(); // the partner who declined is free for other orders
    }

    /** The order no longer needs a partner (cancelled or rejected): withdraws any open offer. Idempotent. */
    public void cancel(String orderId) {
        DispatchRequest request = requests.get(orderId);
        if (request == null) {
            excluded.remove(orderId);
            return;
        }
        synchronized (request) {
            if (requests.remove(orderId, request)) {
                excluded.remove(orderId);
                Offer offer = offers.remove(orderId);
                if (offer != null) {
                    freeOfferedPartner(offer);
                }
            }
        }
        dispatchWaiting();
    }

    /** The partner is done with the order (delivered, handed back, or the order was cancelled). */
    public void release(String partnerId, String orderId, boolean delivered) {
        DeliveryPartner partner = partner(partnerId);
        PartnerState state = partner.state();
        if (state.status() == PartnerStatus.BUSY && orderId.equals(state.orderId())
                && partner.transition(state, PartnerState.availableSince(clock.instant()))) {
            if (delivered) {
                partner.countDelivery();
                excluded.remove(orderId);
            }
            dispatchWaiting();
        }
    }

    /** Expires offers that were not answered in time and offers those orders to the next partner. */
    public int expireOffers() {
        Instant now = clock.instant();
        List<Offer> made = new ArrayList<>();
        int expired = 0;
        for (Offer offer : List.copyOf(offers.values())) {
            DispatchRequest request = requests.get(offer.orderId());
            if (now.isBefore(offer.expiresAt()) || request == null) {
                continue;
            }
            synchronized (request) {
                if (offers.get(offer.orderId()) == offer) {
                    expired++;
                    passOn(request, offer).ifPresent(made::add);
                }
            }
        }
        made.forEach(this::push);
        dispatchWaiting();
        return expired;
    }

    public Optional<Offer> openOffer(String orderId) {
        return Optional.ofNullable(offers.get(orderId));
    }

    public boolean isWaiting(String orderId) {
        return requests.containsKey(orderId) && !offers.containsKey(orderId);
    }

    public DemandSupply demandSupply(GeoPoint point, double radiusKm) {
        int waiting = (int) requests.values().stream()
                .filter(r -> r.pickup().distanceKm(point) <= radiusKm)
                .count();
        int available = (int) index.within(point, radiusKm).stream()
                .filter(hit -> partners.get(hit.id()).status() == PartnerStatus.AVAILABLE)
                .count();
        return new DemandSupply(waiting, available);
    }

    // ---- internals ---------------------------------------------------------------------------------

    private DispatchRequest activeRequest(String orderId) {
        DispatchRequest request = requests.get(orderId);
        if (request == null) {
            throw new FoodDeliveryException("Order " + orderId + " is not looking for a partner");
        }
        return request;
    }

    /** Best available partner within the smallest radius that has one, reserved by compare-and-set. */
    private Optional<Offer> offerNext(DispatchRequest request) {
        Instant now = clock.instant();
        Set<String> skip = excluded.getOrDefault(request.orderId(), Set.of());
        for (double radius : searchRadiiKm) {
            for (Candidate candidate : strategy.rank(request, candidates(request, radius, skip, now), now)) {
                DeliveryPartner partner = candidate.partner();
                PartnerState state = partner.state();
                if (state.status() == PartnerStatus.AVAILABLE
                        && partner.transition(state, state.offered(request.orderId()))) {
                    Offer offer = new Offer(request.orderId(), partner.id(), now, now.plus(offerTimeout));
                    offers.put(request.orderId(), offer);
                    return Optional.of(offer);
                }
            }
        }
        return Optional.empty();
    }

    private List<Candidate> candidates(DispatchRequest request, double radiusKm, Set<String> skip, Instant now) {
        List<Candidate> candidates = new ArrayList<>();
        for (GridIndex.Hit hit : index.within(request.pickup(), radiusKm)) {
            DeliveryPartner partner = partners.get(hit.id());
            PartnerState state = partner.state();
            if (state.status() == PartnerStatus.AVAILABLE && !skip.contains(partner.id())) {
                candidates.add(new Candidate(partner, hit.distanceKm(), travel.travelTime(hit.point(), request.pickup()),
                        Duration.between(state.freeSince(), now)));
            }
        }
        return candidates;
    }

    /** Takes the offer back, never asks that partner again for this order, and tries the next one. */
    private Optional<Offer> passOn(DispatchRequest request, Offer offer) {
        offers.remove(request.orderId());
        excluded.computeIfAbsent(request.orderId(), id -> ConcurrentHashMap.newKeySet()).add(offer.partnerId());
        freeOfferedPartner(offer);
        return offerNext(request);
    }

    private void freeOfferedPartner(Offer offer) {
        DeliveryPartner partner = partners.get(offer.partnerId());
        PartnerState state = partner.state();
        if (state.status() == PartnerStatus.OFFERED && offer.orderId().equals(state.orderId())) {
            partner.transition(state, state.offerWithdrawn());
        }
    }

    private void withdrawOffer(String orderId, String partnerId) {
        DispatchRequest request = requests.get(orderId);
        if (request == null) {
            return; // the offer ended meanwhile; the caller re-reads the partner state
        }
        Optional<Offer> next = Optional.empty();
        synchronized (request) {
            Offer offer = offers.get(orderId);
            if (offer != null && offer.partnerId().equals(partnerId)) {
                next = passOn(request, offer);
            }
        }
        next.ifPresent(this::push);
    }

    /** A push that fails is like one the partner never answers: the offer expires and moves on. */
    private void push(Offer offer) {
        try {
            listener.onOffer(offer);
        } catch (RuntimeException e) {
            LOG.log(System.Logger.Level.WARNING, "Could not push the offer for " + offer.orderId() + ": " + e);
        }
    }

    /** Offers waiting orders, oldest first, to partners who are free now. */
    private void dispatchWaiting() {
        List<Offer> made = new ArrayList<>();
        List<DispatchRequest> waiting = requests.values().stream()
                .filter(r -> !offers.containsKey(r.orderId()))
                .sorted(Comparator.comparing(DispatchRequest::requestedAt).thenComparing(DispatchRequest::orderId))
                .toList();
        for (DispatchRequest request : waiting) {
            synchronized (request) {
                if (requests.get(request.orderId()) == request && !offers.containsKey(request.orderId())) {
                    offerNext(request).ifPresent(made::add);
                }
            }
        }
        made.forEach(this::push);
    }
}
