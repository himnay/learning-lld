package com.lld.parkinglot.strategy.pricing;

import com.lld.parkinglot.model.VehicleType;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.Instant;
import java.util.Objects;
import java.util.function.DoubleSupplier;

/**
 * Decorator pattern: wraps any {@link PricingStrategy} and applies an occupancy-based multiplier
 * (dynamic pricing). New rules (weekend, event day, member discount) stack the same way without
 * touching existing classes (Open/Closed principle).
 */
public final class SurgePricingDecorator implements PricingStrategy {

    private final PricingStrategy delegate;
    private final DoubleSupplier occupancy;

    public SurgePricingDecorator(PricingStrategy delegate, DoubleSupplier occupancy) {
        this.delegate = Objects.requireNonNull(delegate, "delegate");
        this.occupancy = Objects.requireNonNull(occupancy, "occupancy");
    }

    @Override
    public BigDecimal calculateFee(VehicleType vehicleType, Instant entryTime, Instant exitTime) {
        BigDecimal base = delegate.calculateFee(vehicleType, entryTime, exitTime);
        return base.multiply(multiplierFor(occupancy.getAsDouble())).setScale(2, RoundingMode.HALF_UP);
    }

    public static BigDecimal multiplierFor(double occupancy) {
        if (occupancy >= 0.90) {
            return new BigDecimal("1.50");
        }
        if (occupancy >= 0.70) {
            return new BigDecimal("1.25");
        }
        return BigDecimal.ONE;
    }
}
