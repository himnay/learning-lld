package com.lld.movieticket;

import com.lld.movieticket.exception.BookingException;
import com.lld.movieticket.lock.InMemorySeatLockProvider;
import com.lld.movieticket.model.Booking;
import com.lld.movieticket.model.Cinema;
import com.lld.movieticket.model.Movie;
import com.lld.movieticket.model.SeatCategory;
import com.lld.movieticket.model.Screen;
import com.lld.movieticket.model.Show;
import com.lld.movieticket.payment.FakePaymentGateway;
import com.lld.movieticket.pricing.CategoryPricingStrategy;
import com.lld.movieticket.pricing.DemandPricingDecorator;
import com.lld.movieticket.pricing.TieredRefundPolicy;
import com.lld.movieticket.service.BookingEventListener;
import com.lld.movieticket.service.BookingService;
import com.lld.movieticket.service.CatalogService;

import java.math.BigDecimal;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicInteger;

public final class MovieTicketBookingDemo {

    public static void main(String[] args) {
        Clock clock = Clock.fixed(Instant.parse("2026-06-01T10:00:00Z"), ZoneOffset.UTC);
        CatalogService catalog = new CatalogService(Duration.ofMinutes(15));
        catalog.addMovie(new Movie("M1", "Interstellar", Duration.ofMinutes(169), "EN"));
        catalog.addCinema(new Cinema("C1", "Starlight Cinemas", "Bengaluru", List.of(Screen.of("S1", "Audi 1", 5, 8, 2))));
        Show show = catalog.addShow("SH1", "M1", "C1", "S1", Instant.parse("2026-06-02T18:30:00Z"),
                Map.of(SeatCategory.REGULAR, new BigDecimal("250"), SeatCategory.PREMIUM, new BigDecimal("400")));

        FakePaymentGateway gateway = new FakePaymentGateway();
        BookingService bookings = new BookingService(catalog, new InMemorySeatLockProvider(clock),
                new DemandPricingDecorator(new CategoryPricingStrategy()), gateway, new TieredRefundPolicy(),
                clock, Duration.ofMinutes(8), 10);
        bookings.addListener(new BookingEventListener() {
            @Override
            public void onBookingConfirmed(Booking booking) {
                System.out.println("  [event] e-ticket sent for " + booking.id());
            }
        });

        System.out.println("Search: " + catalog.searchShows("bengaluru", "interstellar", LocalDate.of(2026, 6, 2), ZoneId.of("UTC")));
        System.out.println("Free seats: " + bookings.availableSeats(show.id()).size());

        // 20 users click "book E4" at the same instant.
        AtomicInteger winners = new AtomicInteger();
        try (ExecutorService users = Executors.newVirtualThreadPerTaskExecutor()) {
            for (int i = 0; i < 20; i++) {
                String user = "user-" + i;
                users.submit(() -> {
                    try {
                        Booking held = bookings.holdSeats(user, show.id(), List.of("E4", "E5"));
                        bookings.confirm(held.id());
                        winners.incrementAndGet();
                        System.out.println("Winner: " + held);
                    } catch (BookingException e) {
                        // lost the race
                    }
                });
            }
        }
        System.out.println("Users who got E4+E5: " + winners.get());

        Booking family = bookings.holdSeats("alice", show.id(), List.of("A1", "A2", "A3"));
        System.out.println("Held: " + family + " expires " + family.holdExpiresAt());
        bookings.confirm(family.id());
        bookings.confirm(family.id()); // double click: same booking, one charge
        System.out.println("Confirmed: " + family + " | gateway charges so far: " + gateway.chargeCount());

        Booking cancelled = bookings.cancel(family.id());
        System.out.println("Cancelled with refund " + cancelled.refundedAmount() + " (24h+ before show = full refund)");
        System.out.println("Free seats now: " + bookings.availableSeats(show.id()).size());
    }
}
