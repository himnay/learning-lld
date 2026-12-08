package com.lld.movieticket.pricing;

import com.lld.movieticket.model.Seat;
import com.lld.movieticket.model.Show;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.util.List;
import java.util.Objects;

/** Decorator: raises prices as a show fills up (dynamic pricing). */
public final class DemandPricingDecorator implements PricingStrategy {

    private final PricingStrategy delegate;

    public DemandPricingDecorator(PricingStrategy delegate) {
        this.delegate = Objects.requireNonNull(delegate, "delegate");
    }

    @Override
    public BigDecimal price(Show show, List<Seat> seats) {
        return delegate.price(show, seats)
                .multiply(multiplierFor(show.occupancy()))
                .setScale(2, RoundingMode.HALF_UP);
    }

    public static BigDecimal multiplierFor(double occupancy) {
        if (occupancy >= 0.8) {
            return new BigDecimal("1.20");
        }
        if (occupancy >= 0.5) {
            return new BigDecimal("1.10");
        }
        return BigDecimal.ONE;
    }
}
