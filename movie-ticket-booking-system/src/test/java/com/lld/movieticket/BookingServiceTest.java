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
import com.lld.movieticket.support.MutableClock;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.math.BigDecimal;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Map;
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
        Booking booking = service.holdSeats("u1", "SH1", List.of("A1", "D1"));
        assertThat(booking.amount()).isEqualByComparingTo("550.00"); // regular + premium (row D)
        assertThat(service.availableSeats("SH1")).extracting(s -> s.id()).doesNotContain("A1", "D1");

        Booking confirmed = service.confirm(booking.id());

        assertThat(confirmed.status()).isEqualTo(BookingStatus.CONFIRMED);
        assertThat(show.isBooked("A1")).isTrue();
        assertThat(gateway.chargeCount()).isEqualTo(1);
        assertThatThrownBy(() -> service.holdSeats("u2", "SH1", List.of("A1")))
                .isInstanceOf(SeatUnavailableException.class);
    }

    @Test
    @DisplayName("Only one of many concurrent users gets the same seat")
    void onlyOneOfManyConcurrentUsersGetsTheSameSeat() throws InterruptedException {
        AtomicInteger winners = new AtomicInteger();
        CountDownLatch startGun = new CountDownLatch(1);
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
        assertThat(winners.get()).isEqualTo(1);
        assertThat(gateway.chargeCount()).isEqualTo(1);
    }

    @Test
    @DisplayName("Overlapping multi-seat requests are all-or-nothing")
    void overlappingMultiSeatRequestsAreAllOrNothing() {
        service.holdSeats("u1", "SH1", List.of("A1", "A2"));

        assertThatThrownBy(() -> service.holdSeats("u2", "SH1", List.of("A2", "A3")))
                .isInstanceOf(SeatUnavailableException.class);
        // u2's failed attempt must not leave A3 locked
        assertThat(service.holdSeats("u3", "SH1", List.of("A3")).status()).isEqualTo(BookingStatus.PENDING_PAYMENT);
    }

    @Test
    @DisplayName("Expired hold releases seat and cannot be confirmed")
    void expiredHoldReleasesSeatAndCannotBeConfirmed() {
        Booking slow = service.holdSeats("u1", "SH1", List.of("C3"));
        clock.advance(HOLD.plusSeconds(1));

        Booking fast = service.holdSeats("u2", "SH1", List.of("C3")); // lazy expiry: seat is free again
        assertThatThrownBy(() -> service.confirm(slow.id())).isInstanceOf(BookingExpiredException.class);
        assertThat(slow.status()).isEqualTo(BookingStatus.EXPIRED);
        assertThat(service.confirm(fast.id()).status()).isEqualTo(BookingStatus.CONFIRMED);
        assertThat(gateway.chargeCount()).isEqualTo(1);
    }

    @Test
    @DisplayName("Scheduler marks stale holds expired")
    void schedulerMarksStaleHoldsExpired() {
        Booking booking = service.holdSeats("u1", "SH1", List.of("C1"));
        clock.advance(HOLD);

        assertThat(service.expireStaleHolds()).isEqualTo(1);
        assertThat(booking.status()).isEqualTo(BookingStatus.EXPIRED);
        assertThat(service.availableSeats("SH1")).extracting(s -> s.id()).contains("C1");
    }

    @Test
    @DisplayName("Declined payment keeps hold so user can retry")
    void declinedPaymentKeepsHoldSoUserCanRetry() {
        Booking booking = service.holdSeats("u1", "SH1", List.of("A5"));
        gateway.setDeclineAll(true);

        assertThatThrownBy(() -> service.confirm(booking.id())).isInstanceOf(PaymentFailedException.class);
        assertThat(booking.status()).isEqualTo(BookingStatus.PENDING_PAYMENT);
        assertThat(service.availableSeats("SH1")).extracting(s -> s.id()).doesNotContain("A5");

        gateway.setDeclineAll(false);
        assertThat(service.confirm(booking.id()).status()).isEqualTo(BookingStatus.CONFIRMED);
    }

    @Test
    @DisplayName("Confirm is idempotent")
    void confirmIsIdempotent() {
        Booking booking = service.holdSeats("u1", "SH1", List.of("A7"));

        Booking first = service.confirm(booking.id());
        Booking second = service.confirm(booking.id());

        assertThat(second).isSameAs(first);
        assertThat(gateway.chargeCount()).isEqualTo(1);
    }

    @Test
    @DisplayName("Seats lost during slow payment are refunded")
    void seatsLostDuringSlowPaymentAreRefunded() {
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

        assertThatThrownBy(() -> holder[0].confirm(slow.id())).isInstanceOf(SeatUnavailableException.class);
        assertThat(slow.status()).isEqualTo(BookingStatus.CANCELLED);
        assertThat(slow.refundedAmount()).isEqualByComparingTo("200.00");
        assertThat(real.refundCount()).isEqualTo(1);
    }

    @Test
    @DisplayName("Cancellation refund depends on lead time")
    void cancellationRefundDependsOnLeadTime() {
        Booking early = service.confirm(service.holdSeats("u1", "SH1", List.of("A1")).id());
        assertThat(service.cancel(early.id()).refundedAmount()).isEqualByComparingTo("200.00"); // 30h before

        Booking late = service.confirm(service.holdSeats("u2", "SH1", List.of("A2")).id());
        clock.advance(Duration.ofHours(27));                                                  // 3h before
        assertThat(service.cancel(late.id()).refundedAmount()).isEqualByComparingTo("100.00");
        assertThat(service.availableSeats("SH1")).extracting(s -> s.id()).contains("A1", "A2");

        Booking tooLate = service.confirm(service.holdSeats("u3", "SH1", List.of("A3")).id());
        clock.advance(Duration.ofHours(3));                                                    // show started
        assertThatThrownBy(() -> service.cancel(tooLate.id())).isInstanceOf(BookingException.class);
    }

    @Test
    @DisplayName("Rejects invalid requests")
    void rejectsInvalidRequests() {
        assertThatThrownBy(() -> service.holdSeats("u1", "SH1", List.of("A1", "A1")))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> service.holdSeats("u1", "SH1", List.of("Z99")))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> service.holdSeats("u1", "SH1", List.of("A1", "A2", "A3", "A4", "A5", "A6", "A7")))
                .isInstanceOf(IllegalArgumentException.class);
        clock.advance(Duration.ofHours(31));
        assertThatThrownBy(() -> service.holdSeats("u1", "SH1", List.of("A1")))
                .isInstanceOf(BookingException.class).hasMessageContaining("started");
    }

    @Test
    @DisplayName("Demand pricing raises price as show fills")
    void demandPricingRaisesPriceAsShowFills() {
        // fill 50% of 40 seats
        for (int i = 1; i <= 10; i++) {
            show.tryCommitSeats(List.of(show.screen().seat("A" + i).orElseThrow(), show.screen().seat("B" + i).orElseThrow()), "seed-" + i);
        }
        DemandPricingDecorator demand = new DemandPricingDecorator(new CategoryPricingStrategy());
        assertThat(demand.price(show, List.of(show.screen().seat("C1").orElseThrow()))).isEqualByComparingTo("220.00");
    }

    @Test
    @DisplayName("Catalog rejects overlapping shows on same screen")
    void catalogRejectsOverlappingShowsOnSameScreen() {
        Map<SeatCategory, BigDecimal> prices = Map.of(SeatCategory.REGULAR, BigDecimal.TEN, SeatCategory.PREMIUM, BigDecimal.TEN);
        // SH1 runs 150 min + 15 min cleaning: next slot opens at +165 min
        assertThatThrownBy(() -> catalog.addShow("SH2", "M1", "C1", "S1", SHOW_START.plus(Duration.ofMinutes(160)), prices))
                .isInstanceOf(IllegalArgumentException.class).hasMessageContaining("Overlaps");
        assertThatThrownBy(() -> catalog.addShow("SH0", "M1", "C1", "S1", SHOW_START.minus(Duration.ofMinutes(100)), prices))
                .isInstanceOf(IllegalArgumentException.class);
        assertThat(catalog.addShow("SH3", "M1", "C1", "S1", SHOW_START.plus(Duration.ofMinutes(165)), prices)).isNotNull();
    }
}
