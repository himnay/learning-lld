package com.lld.airline.flight;

import com.lld.airline.model.Money;

/** One fare class on one flight: its price, seats sold in it, its booking limit and what it can still sell. */
public record BucketAvailability(char code, Money price, int sold, int limit, int available) {
}
