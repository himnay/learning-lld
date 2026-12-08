package com.lld.movieticket.pricing;

import com.lld.movieticket.model.Seat;
import com.lld.movieticket.model.Show;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.util.List;

/** Sum of the show's base price for each seat's category. */
public final class CategoryPricingStrategy implements PricingStrategy {

    @Override
    public BigDecimal price(Show show, List<Seat> seats) {
        return seats.stream()
                .map(seat -> show.basePrice(seat.category()))
                .reduce(BigDecimal.ZERO, BigDecimal::add)
                .setScale(2, RoundingMode.HALF_UP);
    }
}
