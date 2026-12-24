package com.lld.movieticket.service;

import com.lld.movieticket.exception.BookingException;
import com.lld.movieticket.exception.BookingExpiredException;
import com.lld.movieticket.exception.PaymentFailedException;
import com.lld.movieticket.exception.SeatUnavailableException;
import com.lld.movieticket.lock.SeatLockProvider;
import com.lld.movieticket.model.Booking;
import com.lld.movieticket.model.BookingStatus;
import com.lld.movieticket.model.Seat;
import com.lld.movieticket.model.Show;
import com.lld.movieticket.payment.PaymentGateway;
import com.lld.movieticket.payment.PaymentResult;
import com.lld.movieticket.pricing.PricingStrategy;
import com.lld.movieticket.pricing.RefundPolicy;

import java.math.BigDecimal;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.Consumer;

/**
 * Two-phase booking: {@link #holdSeats} locks seats with a TTL and prices them; {@link #confirm}
 * charges the user and commits the seats. Three layers keep a seat from being sold twice:
 * <ol>
 *   <li>TTL seat locks (fast, optimistic, all-or-nothing),</li>
 *   <li>a per-booking status CAS (no double confirm / double charge),</li>
 *   <li>{@link Show#tryCommitSeats} as the final unique-constraint check.</li>
 * </ol>
 *
 * <p>Money that has to go back is noted first and then sent, so a refund survives a provider that
 * is down: {@link #retryRefunds} sends it again.
 */
public final class BookingService {

    private static final System.Logger LOG = System.getLogger(BookingService.class.getName());

    private final CatalogService catalog;
    private final SeatLockProvider seatLocks;
    private final PricingStrategy pricing;
    private final PaymentGateway paymentGateway;
    private final RefundPolicy refundPolicy;
    private final Clock clock;
    private final Duration holdTtl;
    private final int maxSeatsPerBooking;

    private final Map<String, Booking> bookings = new ConcurrentHashMap<>();
    private final Map<String, BigDecimal> unsentRefunds = new ConcurrentHashMap<>(); // by booking id
    private final List<BookingEventListener> listeners = new CopyOnWriteArrayList<>();
    private final AtomicLong sequence = new AtomicLong();

    public BookingService(CatalogService catalog, SeatLockProvider seatLocks, PricingStrategy pricing,
                          PaymentGateway paymentGateway, RefundPolicy refundPolicy, Clock clock,
                          Duration holdTtl, int maxSeatsPerBooking) {
        this.catalog = Objects.requireNonNull(catalog, "catalog");
        this.seatLocks = Objects.requireNonNull(seatLocks, "seatLocks");
        this.pricing = Objects.requireNonNull(pricing, "pricing");
        this.paymentGateway = Objects.requireNonNull(paymentGateway, "paymentGateway");
        this.refundPolicy = Objects.requireNonNull(refundPolicy, "refundPolicy");
        this.clock = Objects.requireNonNull(clock, "clock");
        this.holdTtl = Objects.requireNonNull(holdTtl, "holdTtl");
        if (maxSeatsPerBooking < 1) {
            throw new IllegalArgumentException("maxSeatsPerBooking must be >= 1");
        }
        this.maxSeatsPerBooking = maxSeatsPerBooking;
    }

    /** Seats that are neither sold nor under an unexpired hold. */
    public List<Seat> availableSeats(String showId) {
        Show show = catalog.show(showId);
        return show.screen().seats().stream()
                .filter(seat -> !show.isBooked(seat.id()) && !seatLocks.isLocked(showId, seat.id()))
                .toList();
    }

    /** Phase 1: lock seats for {@code holdTtl} and lock in the price. */
    public Booking holdSeats(String userId, String showId, List<String> seatIds) {
        Show show = catalog.show(showId);
        Instant now = clock.instant();
        if (!now.isBefore(show.startTime())) {
            throw new BookingException("Show " + showId + " has already started");
        }
        if (seatIds == null || seatIds.isEmpty()) {
            throw new IllegalArgumentException("Select at least one seat");
        }
        if (seatIds.size() > maxSeatsPerBooking) {
            throw new IllegalArgumentException("At most " + maxSeatsPerBooking + " seats per booking");
        }
        Set<String> unique = new LinkedHashSet<>(seatIds);
        if (unique.size() != seatIds.size()) {
            throw new IllegalArgumentException("Duplicate seats in request: " + seatIds);
        }
        List<Seat> seats = unique.stream()
                .map(id -> show.screen().seat(id)
                        .orElseThrow(() -> new IllegalArgumentException("Seat " + id + " does not exist")))
                .toList();
        if (seats.stream().anyMatch(s -> show.isBooked(s.id()))) {
            throw new SeatUnavailableException("Some of " + unique + " are already sold");
        }

        String bookingId = "BK-" + sequence.incrementAndGet();
        if (!seatLocks.tryLock(showId, unique, bookingId, holdTtl)) {
            throw new SeatUnavailableException("Some of " + unique + " are held by another user");
        }
        // Re-check after locking: a confirm commits seats *before* releasing its locks, so a seat
        // that was sold in between is visible here.
        if (seats.stream().anyMatch(s -> show.isBooked(s.id()))) {
            seatLocks.unlock(showId, unique, bookingId);
            throw new SeatUnavailableException("Some of " + unique + " were just sold");
        }
        Booking booking = new Booking(bookingId, userId, show, seats, pricing.price(show, seats), now, now.plus(holdTtl));
        bookings.put(bookingId, booking);
        return booking;
    }

    /**
     * Phase 2: charge and commit. Idempotent: confirming a confirmed booking returns it, and the
     * booking id is the payment idempotency key, so a retry after a timeout never double-charges.
     */
    public Booking confirm(String bookingId) {
        Booking booking = booking(bookingId);
        if (booking.status() == BookingStatus.CONFIRMED) {
            return booking;
        }
        if (!booking.compareAndSetStatus(BookingStatus.PENDING_PAYMENT, BookingStatus.PAYMENT_IN_PROGRESS)) {
            if (booking.status() == BookingStatus.CONFIRMED) {
                return booking;
            }
            throw new BookingException("Booking " + bookingId + " cannot be confirmed in status " + booking.status());
        }
        String showId = booking.show().id();
        List<String> seatIds = booking.seatIds();
        try {
            if (!clock.instant().isBefore(booking.holdExpiresAt()) || !seatLocks.isHeldBy(showId, seatIds, bookingId)) {
                expire(booking, BookingStatus.PAYMENT_IN_PROGRESS);
                throw new BookingExpiredException(bookingId);
            }
            booking.setMaybeCharged(true); // if no answer comes, the money may be gone all the same
            PaymentResult payment = paymentGateway.charge(bookingId, booking.userId(), booking.amount());
            if (!payment.success()) {
                booking.setMaybeCharged(false);
                throw new PaymentFailedException(bookingId, payment.failureReason());
            }
            // Payment can be slow. Re-acquire (or extend) the locks: this fails only if another
            // user grabbed the seats after our TTL ran out. Then commit as the final check.
            boolean stillOurs = seatLocks.tryLock(showId, seatIds, bookingId, holdTtl);
            if (!stillOurs || !booking.show().tryCommitSeats(booking.seats(), bookingId)) {
                booking.recordRefund(booking.amount());
                booking.compareAndSetStatus(BookingStatus.PAYMENT_IN_PROGRESS, BookingStatus.CANCELLED);
                seatLocks.unlock(showId, seatIds, bookingId);
                giveBack(bookingId, booking.amount());
                throw new SeatUnavailableException("Seats of " + bookingId + " were taken after the hold expired; the payment is refunded");
            }
            booking.markConfirmed(payment.reference());
            seatLocks.unlock(showId, seatIds, bookingId); // the sold map is authoritative now
            notifyListeners(listener -> listener.onBookingConfirmed(booking));
            return booking;
        } catch (RuntimeException e) {
            // Payment failure or crash before commit: keep the hold so the user can retry until TTL.
            booking.compareAndSetStatus(BookingStatus.PAYMENT_IN_PROGRESS, BookingStatus.PENDING_PAYMENT);
            throw e;
        }
    }

    /** Cancels a pending hold (free) or a confirmed booking (refund by policy). Idempotent. */
    public Booking cancel(String bookingId) {
        Booking booking = booking(bookingId);
        switch (booking.status()) {
            case CANCELLED -> {
                return booking;
            }
            case PENDING_PAYMENT -> {
                if (booking.compareAndSetStatus(BookingStatus.PENDING_PAYMENT, BookingStatus.CANCELLED)) {
                    seatLocks.unlock(booking.show().id(), booking.seatIds(), bookingId);
                    undoUnclearCharge(booking);
                    notifyListeners(listener -> listener.onBookingCancelled(booking, BigDecimal.ZERO));
                    return booking;
                }
                return cancel(bookingId); // status changed under us; re-evaluate
            }
            case CONFIRMED -> {
                Instant now = clock.instant();
                if (!now.isBefore(booking.show().startTime())) {
                    throw new BookingException("Cannot cancel after the show has started");
                }
                if (!booking.compareAndSetStatus(BookingStatus.CONFIRMED, BookingStatus.CANCELLED)) {
                    return cancel(bookingId);
                }
                BigDecimal refund = refundPolicy.refundFor(booking.amount(), now, booking.show().startTime());
                booking.recordRefund(refund);
                booking.show().releaseSeats(booking.seats(), bookingId);
                giveBack(bookingId, refund);
                notifyListeners(listener -> listener.onBookingCancelled(booking, refund));
                return booking;
            }
            default -> throw new BookingException("Cannot cancel booking " + bookingId + " in status " + booking.status());
        }
    }

    /**
     * Scheduled job (e.g. every 30s). Locks already expire lazily, so no seat waits for this. It
     * closes the bookings and gives back money that was taken without an answer.
     */
    public int expireStaleHolds() {
        Instant now = clock.instant();
        int expired = 0;
        for (Booking booking : bookings.values()) {
            if (booking.status() == BookingStatus.PENDING_PAYMENT && !now.isBefore(booking.holdExpiresAt())
                    && expire(booking, BookingStatus.PENDING_PAYMENT)) {
                expired++;
            }
        }
        seatLocks.purgeExpired();
        return expired;
    }

    /** Scheduled job: sends the refunds that did not get through. Returns how many are still open. */
    public int retryRefunds() {
        List.copyOf(unsentRefunds.keySet()).forEach(this::sendRefund);
        return unsentRefunds.size();
    }

    public void addListener(BookingEventListener listener) {
        listeners.add(Objects.requireNonNull(listener, "listener"));
    }

    private boolean expire(Booking booking, BookingStatus from) {
        if (booking.compareAndSetStatus(from, BookingStatus.EXPIRED)) {
            seatLocks.unlock(booking.show().id(), booking.seatIds(), booking.id());
            undoUnclearCharge(booking);
            notifyListeners(listener -> listener.onBookingExpired(booking));
            return true;
        }
        return false;
    }

    /** The booking ends unpaid, but an earlier charge got no answer. If it went through, the money goes back. */
    private void undoUnclearCharge(Booking booking) {
        if (booking.maybeCharged()) {
            giveBack(booking.id(), booking.amount());
        }
    }

    private void giveBack(String bookingId, BigDecimal amount) {
        if (amount.signum() > 0) {
            unsentRefunds.put(bookingId, amount);
            sendRefund(bookingId);
        }
    }

    private void sendRefund(String bookingId) {
        BigDecimal amount = unsentRefunds.get(bookingId);
        if (amount == null) {
            return; // another thread sent it
        }
        try {
            paymentGateway.refund(bookingId, amount);
            unsentRefunds.remove(bookingId);
        } catch (RuntimeException e) {
            LOG.log(System.Logger.Level.WARNING, "Refund for " + bookingId + " not sent, will be retried: " + e);
        }
    }

    private Booking booking(String bookingId) {
        Booking booking = bookings.get(bookingId);
        if (booking == null) {
            throw new IllegalArgumentException("Unknown booking " + bookingId);
        }
        return booking;
    }

    private void notifyListeners(Consumer<BookingEventListener> event) {
        for (BookingEventListener listener : listeners) {
            try {
                event.accept(listener);
            } catch (RuntimeException e) {
                LOG.log(System.Logger.Level.WARNING, "Listener failed", e);
            }
        }
    }
}
