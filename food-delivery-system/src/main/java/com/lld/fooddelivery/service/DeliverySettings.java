package com.lld.fooddelivery.service;

import com.lld.fooddelivery.geo.TravelEstimator;
import com.lld.fooddelivery.order.CancellationPolicy;
import com.lld.fooddelivery.pricing.DeliveryFeePolicy;
import com.lld.fooddelivery.pricing.SurgePolicy;

import java.time.Duration;
import java.util.List;

/** Business knobs in one place, so tests and cities can tune them without code changes. */
public record DeliverySettings(int taxPercent, Duration quoteTtl, Duration acceptTimeout, Duration offerTimeout,
                               List<Double> searchRadiiKm, double surgeRadiusKm, Duration assignmentBuffer,
                               Duration missingItemWindow, int maxQuantityPerItem, DeliveryFeePolicy fees,
                               SurgePolicy surge, CancellationPolicy cancellation, TravelEstimator travel) {

    public DeliverySettings {
        searchRadiiKm = List.copyOf(searchRadiiKm);
    }

    public static DeliverySettings defaults() {
        return new DeliverySettings(5, Duration.ofMinutes(5), Duration.ofMinutes(5), Duration.ofSeconds(30),
                List.of(3.0, 6.0, 10.0), 3.0, Duration.ofMinutes(5), Duration.ofHours(2), 20,
                DeliveryFeePolicy.standard(), SurgePolicy.standard(), CancellationPolicy.standard(),
                TravelEstimator.cityRiding());
    }
}
