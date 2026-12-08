package com.lld.parkinglot.strategy.pricing;

import com.lld.parkinglot.model.VehicleType;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.Duration;
import java.time.Instant;
import java.util.EnumMap;
import java.util.Map;
import java.util.Objects;

/**
 * Per-vehicle hourly rate, charged per started hour after a free grace period, with a daily cap
 * (at most {@code dailyCapHours} are charged in any 24-hour block).
 */
public final class HourlyPricingStrategy implements PricingStrategy {

    private final Map<VehicleType, BigDecimal> hourlyRates;
    private final Duration gracePeriod;
    private final int dailyCapHours;

    public HourlyPricingStrategy(Map<VehicleType, BigDecimal> hourlyRates, Duration gracePeriod, int dailyCapHours) {
        this.hourlyRates = new EnumMap<>(hourlyRates);
        for (VehicleType type : VehicleType.values()) {
            if (!this.hourlyRates.containsKey(type)) {
                throw new IllegalArgumentException("Missing hourly rate for " + type);
            }
        }
        this.gracePeriod = Objects.requireNonNull(gracePeriod, "gracePeriod");
        if (gracePeriod.isNegative()) {
            throw new IllegalArgumentException("gracePeriod must not be negative");
        }
        if (dailyCapHours < 1 || dailyCapHours > 24) {
            throw new IllegalArgumentException("dailyCapHours must be between 1 and 24");
        }
        this.dailyCapHours = dailyCapHours;
    }

    public static HourlyPricingStrategy standard() {
        return new HourlyPricingStrategy(Map.of(
                VehicleType.MOTORCYCLE, new BigDecimal("10.00"),
                VehicleType.CAR, new BigDecimal("20.00"),
                VehicleType.ELECTRIC_CAR, new BigDecimal("25.00"),
                VehicleType.TRUCK, new BigDecimal("40.00")),
                Duration.ofMinutes(10), 10);
    }

    @Override
    public BigDecimal calculateFee(VehicleType vehicleType, Instant entryTime, Instant exitTime) {
        if (exitTime.isBefore(entryTime)) {
            throw new IllegalArgumentException("exitTime is before entryTime");
        }
        Duration stay = Duration.between(entryTime, exitTime);
        if (stay.compareTo(gracePeriod) <= 0) {
            return money(BigDecimal.ZERO);
        }
        long billableHours = Math.ceilDiv(stay.toSeconds(), 3600L);
        long fullDays = billableHours / 24;
        long remainderHours = Math.min(billableHours % 24, dailyCapHours);
        long chargedHours = fullDays * dailyCapHours + remainderHours;
        return money(hourlyRates.get(vehicleType).multiply(BigDecimal.valueOf(chargedHours)));
    }

    private static BigDecimal money(BigDecimal value) {
        return value.setScale(2, RoundingMode.HALF_UP);
    }
}
