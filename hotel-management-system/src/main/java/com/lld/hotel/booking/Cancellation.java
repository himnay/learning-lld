package com.lld.hotel.booking;

import com.lld.hotel.model.Money;

/** The outcome of a cancellation: what the guest was charged and what was given back to the card. */
public record Cancellation(Money penalty, Money refunded) { }
