package com.lld.movieticket.pricing;

import com.lld.movieticket.model.Seat;
import com.lld.movieticket.model.Show;

import java.math.BigDecimal;
import java.util.List;

@FunctionalInterface
public interface PricingStrategy {

    BigDecimal price(Show show, List<Seat> seats);
}
