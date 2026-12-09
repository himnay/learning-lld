package com.lld.ecommerce;

import com.lld.ecommerce.model.Money;

import java.time.Duration;

/**
 * The shop's rules.
 *
 * @param reservationHold          how long checkout holds stock while the card is authorized
 * @param claimHold                how long a flash-sale claim lasts before it must be checked out
 * @param claimBurst               flash-sale attempts a customer may make at once ...
 * @param claimRefill              ... and how often one more attempt is allowed after that
 * @param saleShards               counters that each flash sale's units are spread over
 * @param maxPerLine               the most units of one product in one order
 * @param freeShippingFrom         the order value from which shipping is free
 * @param shippingFee              the shipping charged below that, once per order
 * @param returnWindow             how long after delivery an item can be returned
 * @param recoverAfter             how long a checkout may sit unfinished before the recovery job takes it over
 * @param maxAuthorizationAttempts how many times the card provider is asked before the checkout gives up
 */
public record ShopSettings(Duration reservationHold, Duration claimHold, int claimBurst, Duration claimRefill,
                           int saleShards, int maxPerLine, Money freeShippingFrom, Money shippingFee,
                           Duration returnWindow, Duration recoverAfter, int maxAuthorizationAttempts) {

    public static ShopSettings defaults() {
        return new ShopSettings(Duration.ofMinutes(15), Duration.ofMinutes(5), 3, Duration.ofSeconds(1), 8, 10,
                Money.of("35.00"), Money.of("5.99"), Duration.ofDays(30), Duration.ofMinutes(1), 3);
    }
}
