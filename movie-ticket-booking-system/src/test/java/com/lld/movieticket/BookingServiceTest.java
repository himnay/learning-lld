package com.lld.movieticket;

import com.lld.movieticket.exception.BookingException;
import com.lld.movieticket.exception.BookingExpiredException;
import com.lld.movieticket.exception.PaymentFailedException;
import com.lld.movieticket.exception.SeatUnavailableException;
import com.lld.movieticket.lock.InMemorySeatLockProvider;
import com.lld.movieticket.model.Booking;
import com.lld.movieticket.model.BookingStatus;
import com.lld.movieticket.model.Cinema;
import com.lld.movieticket.model.Movie;
import com.lld.movieticket.model.SeatCategory;
import com.lld.movieticket.model.Screen;
import com.lld.movieticket.model.Show;
import com.lld.movieticket.payment.FakePaymentGateway;
import com.lld.movieticket.payment.PaymentGateway;
import com.lld.movieticket.payment.PaymentResult;
import com.lld.movieticket.pricing.CategoryPricingStrategy;
import com.lld.movieticket.pricing.DemandPricingDecorator;
import com.lld.movieticket.pricing.TieredRefundPolicy;
import com.lld.movieticket.service.BookingService;
import com.lld.movieticket.service.CatalogService;
import com.lld.movieticket.support.FlakyPayments;
import com.lld.movieticket.support.MutableClock;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.math.BigDecimal;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicInteger;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class BookingServiceTest {

    private static final Instant NOW = Instant.parse("2026-06-01T10:00:00Z");
    private static final Instant SHOW_START = NOW.plus(Duration.ofHours(30));
    private static final Duration HOLD = Duration.ofMinutes(8);

    private MutableClock clock;
    private CatalogService catalog;
    private FakePaymentGateway gateway;
    private BookingService service;
    private Show show;

    @BeforeEach
    void setUp() {
        clock = new MutableClock(NOW);
        catalog = new CatalogService(Duration.ofMinutes(15));
        catalog.addMovie(new Movie("M1", "Dune", Duration.ofMinutes(150), "EN"));
        catalog.addCinema(new Cinema("C1", "Cinema One", "Pune", List.of(Screen.of("S1", "Audi 1", 4, 10, 1))));
        show = catalog.addShow("SH1", "M1", "C1", "S1", SHOW_START,
                Map.of(SeatCategory.REGULAR, new BigDecimal("200"), SeatCategory.PREMIUM, new BigDecimal("350")));
        gateway = new FakePaymentGateway();
        service = newService(gateway);
    }

    private BookingService newService(PaymentGateway paymentGateway) {
        return new BookingService(catalog, new InMemorySeatLockProvider(clock), new CategoryPricingStrategy(),
                paymentGateway, new TieredRefundPolicy(), clock, HOLD, 6);
    }

    @Test
    @DisplayName("Hold then confirm sells seats exactly once")
    void holdThenConfirmSellsSeatsExactlyOnce() {
        // When
        Booking booking = service.holdSeats("u1", "SH1", List.of("A1", "D1"));

        // Then
        assertThat(booking.amount()).isEqualByComparingTo("550.00"); // regular + premium (row D)
        assertThat(service.availableSeats("SH1")).extracting(s -> s.id()).doesNotContain("A1", "D1");

        // When
        Booking confirmed = service.confirm(booking.id());

        // Then
        assertThat(confirmed.status()).isEqualTo(BookingStatus.CONFIRMED);
        assertThat(show.isBooked("A1")).isTrue();
        assertThat(gateway.chargeCount()).isEqualTo(1);
        assertThatThrownBy(() -> service.holdSeats("u2", "SH1", List.of("A1")))
                .isInstanceOf(SeatUnavailableException.class);
    }

    @Test
    @DisplayName("Only one of many concurrent users gets the same seat")
    void onlyOneOfManyConcurrentUsersGetsTheSameSeat() throws InterruptedException {
        // Given
        AtomicInteger winners = new AtomicInteger();
        CountDownLatch startGun = new CountDownLatch(1);

        // When
        try (ExecutorService pool = Executors.newVirtualThreadPerTaskExecutor()) {
            for (int i = 0; i < 100; i++) {
                String user = "u" + i;
                pool.submit(() -> {
                    startGun.await();
                    try {
                        service.confirm(service.holdSeats(user, "SH1", List.of("B5")).id());
                        winners.incrementAndGet();
                    } catch (BookingException ignored) {
                        // lost the race
                    }
                    return null;
                });
            }
            startGun.countDown();
        }

        // Then
        assertThat(winners.get()).isEqualTo(1);
        assertThat(gateway.chargeCount()).isEqualTo(1);
    }

    @Test
    @DisplayName("Overlapping multi-seat requests are all-or-nothing")
    void overlappingMultiSeatRequestsAreAllOrNothing() {
        // Given
        service.holdSeats("u1", "SH1", List.of("A1", "A2"));

        // When / Then
        assertThatThrownBy(() -> service.holdSeats("u2", "SH1", List.of("A2", "A3")))
                .isInstanceOf(SeatUnavailableException.class);
        // u2's failed attempt must not leave A3 locked
        assertThat(service.holdSeats("u3", "SH1", List.of("A3")).status()).isEqualTo(BookingStatus.PENDING_PAYMENT);
    }

    @Test
    @DisplayName("Expired hold releases seat and cannot be confirmed")
    void expiredHoldReleasesSeatAndCannotBeConfirmed() {
        // Given
        Booking slow = service.holdSeats("u1", "SH1", List.of("C3"));

        // When
        clock.advance(HOLD.plusSeconds(1));

        Booking fast = service.holdSeats("u2", "SH1", List.of("C3")); // lazy expiry: seat is free again

        // Then
        assertThatThrownBy(() -> service.confirm(slow.id())).isInstanceOf(BookingExpiredException.class);
        assertThat(slow.status()).isEqualTo(BookingStatus.EXPIRED);
        assertThat(service.confirm(fast.id()).status()).isEqualTo(BookingStatus.CONFIRMED);
        assertThat(gateway.chargeCount()).isEqualTo(1);
    }

    @Test
    @DisplayName("Scheduler marks stale holds expired")
    void schedulerMarksStaleHoldsExpired() {
        // Given
        Booking booking = service.holdSeats("u1", "SH1", List.of("C1"));

        // When
        clock.advance(HOLD);

        // Then
        assertThat(service.expireStaleHolds()).isEqualTo(1);
        assertThat(booking.status()).isEqualTo(BookingStatus.EXPIRED);
        assertThat(service.availableSeats("SH1")).extracting(s -> s.id()).contains("C1");
    }

    @Test
    @DisplayName("Declined payment keeps hold so user can retry")
    void declinedPaymentKeepsHoldSoUserCanRetry() {
        // Given
        Booking booking = service.holdSeats("u1", "SH1", List.of("A5"));
        gateway.setDeclineAll(true);

        // When / Then
        assertThatThrownBy(() -> service.confirm(booking.id())).isInstanceOf(PaymentFailedException.class);
        assertThat(booking.status()).isEqualTo(BookingStatus.PENDING_PAYMENT);
        assertThat(service.availableSeats("SH1")).extracting(s -> s.id()).doesNotContain("A5");

        // When
        gateway.setDeclineAll(false);

        // Then
        assertThat(service.confirm(booking.id()).status()).isEqualTo(BookingStatus.CONFIRMED);
    }

    @Test
    @DisplayName("Confirm is idempotent")
    void confirmIsIdempotent() {
        // Given
        Booking booking = service.holdSeats("u1", "SH1", List.of("A7"));

        Booking first = service.confirm(booking.id());

        // When
        Booking second = service.confirm(booking.id());

        // Then
        assertThat(second).isSameAs(first);
        assertThat(gateway.chargeCount()).isEqualTo(1);
    }

    @Test
    @DisplayName("Seats lost during slow payment are refunded")
    void seatsLostDuringSlowPaymentAreRefunded() {
        // Given
        FakePaymentGateway real = new FakePaymentGateway();
        BookingService[] holder = new BookingService[1];
        PaymentGateway slowGateway = new PaymentGateway() {
            @Override
            public PaymentResult charge(String key, String userId, BigDecimal amount) {
                if (userId.equals("slow")) {
                    // While "slow" is on the bank page, the hold expires and "fast" buys the seat.
                    clock.advance(HOLD.plusSeconds(5));
                    holder[0].confirm(holder[0].holdSeats("fast", "SH1", List.of("B2")).id());
                }
                return real.charge(key, userId, amount);
            }

            @Override
            public void refund(String reference, BigDecimal amount) {
                real.refund(reference, amount);
            }
        };
        holder[0] = newService(slowGateway);
        Booking slow = holder[0].holdSeats("slow", "SH1", List.of("B2"));

        // When / Then
        assertThatThrownBy(() -> holder[0].confirm(slow.id())).isInstanceOf(SeatUnavailableException.class);
        assertThat(slow.status()).isEqualTo(BookingStatus.CANCELLED);
        assertThat(slow.refundedAmount()).isEqualByComparingTo("200.00");
        assertThat(real.refundCount()).isEqualTo(1);
    }

    @Test
    @DisplayName("Cancellation refund depends on lead time")
    void cancellationRefundDependsOnLeadTime() {
        // Given
        Booking early = service.confirm(service.holdSeats("u1", "SH1", List.of("A1")).id());

        // When / Then
        assertThat(service.cancel(early.id()).refundedAmount()).isEqualByComparingTo("200.00"); // 30h before

        // When
        Booking late = service.confirm(service.holdSeats("u2", "SH1", List.of("A2")).id());
        clock.advance(Duration.ofHours(27));                                                  // 3h before

        // Then
        assertThat(service.cancel(late.id()).refundedAmount()).isEqualByComparingTo("100.00");
        assertThat(service.availableSeats("SH1")).extracting(s -> s.id()).contains("A1", "A2");

        // When
        Booking tooLate = service.confirm(service.holdSeats("u3", "SH1", List.of("A3")).id());
        clock.advance(Duration.ofHours(3));                                                    // show started

        // Then
        assertThatThrownBy(() -> service.cancel(tooLate.id())).isInstanceOf(BookingException.class);
    }

    @Test
    @DisplayName("Rejects invalid requests")
    void rejectsInvalidRequests() {
        // When / Then
        assertThatThrownBy(() -> service.holdSeats("u1", "SH1", List.of("A1", "A1")))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> service.holdSeats("u1", "SH1", List.of("Z99")))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> service.holdSeats("u1", "SH1", List.of("A1", "A2", "A3", "A4", "A5", "A6", "A7")))
                .isInstanceOf(IllegalArgumentException.class);

        // When
        clock.advance(Duration.ofHours(31));

        // Then
        assertThatThrownBy(() -> service.holdSeats("u1", "SH1", List.of("A1")))
                .isInstanceOf(BookingException.class).hasMessageContaining("started");
    }

    @Test
    @DisplayName("Demand pricing raises price as show fills")
    void demandPricingRaisesPriceAsShowFills() {
        // Given
        // fill 50% of 40 seats
        for (int i = 1; i <= 10; i++) {
            show.tryCommitSeats(List.of(show.screen().seat("A" + i).orElseThrow(), show.screen().seat("B" + i).orElseThrow()), "seed-" + i);
        }
        DemandPricingDecorator demand = new DemandPricingDecorator(new CategoryPricingStrategy());

        // When / Then
        assertThat(demand.price(show, List.of(show.screen().seat("C1").orElseThrow()))).isEqualByComparingTo("220.00");
    }

    @Test
    @DisplayName("Catalog rejects overlapping shows on same screen")
    void catalogRejectsOverlappingShowsOnSameScreen() {
        // Given
        Map<SeatCategory, BigDecimal> prices = Map.of(SeatCategory.REGULAR, BigDecimal.TEN, SeatCategory.PREMIUM, BigDecimal.TEN);

        // When / Then
        // SH1 runs 150 min + 15 min cleaning: next slot opens at +165 min
        assertThatThrownBy(() -> catalog.addShow("SH2", "M1", "C1", "S1", SHOW_START.plus(Duration.ofMinutes(160)), prices))
                .isInstanceOf(IllegalArgumentException.class).hasMessageContaining("Overlaps");
        assertThatThrownBy(() -> catalog.addShow("SH0", "M1", "C1", "S1", SHOW_START.minus(Duration.ofMinutes(100)), prices))
                .isInstanceOf(IllegalArgumentException.class);
        assertThat(catalog.addShow("SH3", "M1", "C1", "S1", SHOW_START.plus(Duration.ofMinutes(165)), prices)).isNotNull();
    }

    @Test
    @DisplayName("Money taken without an answer is given back when the hold runs out")
    void moneyTakenWithoutAnAnswerIsGivenBackWhenTheHoldRunsOut() {
        // Given
        FlakyPayments payments = new FlakyPayments();
        service = newService(payments);
        Booking booking = service.holdSeats("u1", "SH1", List.of("A1"));
        payments.loseNextAnswer();
        assertThatThrownBy(() -> service.confirm(booking.id())).hasMessageContaining("timed out");

        // When: the user gives up
        clock.advance(HOLD);
        service.expireStaleHolds();

        // Then
        assertThat(booking.status()).isEqualTo(BookingStatus.EXPIRED);
        assertThat(payments.kept()).isZero();
    }

    @Test
    @DisplayName("Money taken without an answer is given back when the user cancels")
    void moneyTakenWithoutAnAnswerIsGivenBackWhenTheUserCancels() {
        // Given
        FlakyPayments payments = new FlakyPayments();
        service = newService(payments);
        Booking booking = service.holdSeats("u1", "SH1", List.of("A1"));
        payments.loseNextAnswer();
        assertThatThrownBy(() -> service.confirm(booking.id())).hasMessageContaining("timed out");

        // When
        service.cancel(booking.id());

        // Then
        assertThat(payments.kept()).isZero();
    }

    @Test
    @DisplayName("Paying again after a lost answer charges once")
    void payingAgainAfterALostAnswerChargesOnce() {
        // Given
        FlakyPayments payments = new FlakyPayments();
        service = newService(payments);
        Booking booking = service.holdSeats("u1", "SH1", List.of("A1"));
        payments.loseNextAnswer();
        assertThatThrownBy(() -> service.confirm(booking.id())).hasMessageContaining("timed out");

        // When
        service.confirm(booking.id());

        // Then
        assertThat(booking.status()).isEqualTo(BookingStatus.CONFIRMED);
        assertThat(payments.kept()).isEqualByComparingTo("200");
    }

    @Test
    @DisplayName("Cancelling frees the seats even if the refund can't be sent, and the refund follows once")
    void cancellingFreesTheSeatsAndTheRefundFollows() {
        // Given
        FlakyPayments payments = new FlakyPayments();
        service = newService(payments);
        Booking booking = service.confirm(service.holdSeats("u1", "SH1", List.of("A1")).id());
        payments.setDown(true);

        // When
        service.cancel(booking.id());

        // Then
        assertThat(service.availableSeats("SH1")).extracting(s -> s.id()).contains("A1");
        assertThat(booking.refundedAmount()).isEqualByComparingTo("200");

        // When
        payments.setDown(false);
        payments.loseNextAnswer(); // the refund arrives, but nobody tells us: it is sent once more
        service.retryRefunds();
        service.retryRefunds();

        // Then
        assertThat(payments.kept()).isZero();
        assertThat(service.retryRefunds()).isZero();
    }

    @Test
    @DisplayName("A refund for lost seats is sent later if the provider is down")
    void aRefundForLostSeatsIsSentLaterIfTheProviderIsDown() {
        // Given
        FlakyPayments payments = new FlakyPayments();
        BookingService[] holder = new BookingService[1];
        holder[0] = newService(new PaymentGateway() {
            @Override
            public PaymentResult charge(String key, String userId, BigDecimal amount) {
                PaymentResult result = payments.charge(key, userId, amount);
                clock.advance(HOLD.plusSeconds(5));
                holder[0].holdSeats("fast", "SH1", List.of("B2"));
                payments.setDown(true);
                return result;
            }

            @Override
            public void refund(String key, BigDecimal amount) {
                payments.refund(key, amount);
            }
        });
        Booking slow = holder[0].holdSeats("slow", "SH1", List.of("B2"));

        // When / Then
        assertThatThrownBy(() -> holder[0].confirm(slow.id())).isInstanceOf(SeatUnavailableException.class);
        assertThat(slow.status()).isEqualTo(BookingStatus.CANCELLED);

        // When
        payments.setDown(false);
        holder[0].retryRefunds();

        // Then
        assertThat(payments.kept()).isZero();
    }

    @Test
    @DisplayName("When many users want overlapping pairs, every seat is sold once and none stays blocked")
    void overlappingPairsAreSoldOnceAndNoSeatStaysBlocked() {
        // Given
        List<Booking> sold = new CopyOnWriteArrayList<>();
        CountDownLatch startGun = new CountDownLatch(1);

        // When
        try (ExecutorService pool = Executors.newVirtualThreadPerTaskExecutor()) {
            for (int i = 0; i < 100; i++) {
                String user = "u" + i;
                int first = 1 + i % 9;
                pool.submit(() -> {
                    startGun.await();
                    try {
                        sold.add(service.confirm(service.holdSeats(user, "SH1", List.of("A" + (first + 1), "A" + first)).id()));
                    } catch (SeatUnavailableException ignored) {
                        // lost the race
                    }
                    return null;
                });
            }
            startGun.countDown();
        }

        // Then
        List<String> seats = sold.stream().flatMap(b -> b.seatIds().stream()).toList();
        assertThat(seats).isNotEmpty().doesNotHaveDuplicates();
        assertThat(service.availableSeats("SH1")).hasSize(40 - seats.size());
    }
}
