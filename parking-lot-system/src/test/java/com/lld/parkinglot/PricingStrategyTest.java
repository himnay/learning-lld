package com.lld.parkinglot;

import com.lld.parkinglot.model.VehicleType;
import com.lld.parkinglot.strategy.pricing.HourlyPricingStrategy;
import com.lld.parkinglot.strategy.pricing.PricingStrategy;
import com.lld.parkinglot.strategy.pricing.SurgePricingDecorator;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.time.Duration;
import java.time.Instant;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class PricingStrategyTest {

    private static final Instant ENTRY = Instant.parse("2026-03-01T09:00:00Z");
    private final HourlyPricingStrategy hourly = HourlyPricingStrategy.standard();

    @Test
    @DisplayName("Stays within grace period are free")
    void staysWithinGracePeriodAreFree() {
        // When / Then
        assertThat(hourly.calculateFee(VehicleType.CAR, ENTRY, ENTRY.plus(Duration.ofMinutes(10))))
                .isEqualByComparingTo("0.00");
    }

    @Test
    @DisplayName("Charges every started hour")
    void chargesEveryStartedHour() {
        // When / Then
        assertThat(hourly.calculateFee(VehicleType.CAR, ENTRY, ENTRY.plus(Duration.ofMinutes(61))))
                .isEqualByComparingTo("40.00");
        assertThat(hourly.calculateFee(VehicleType.TRUCK, ENTRY, ENTRY.plus(Duration.ofMinutes(150))))
                .isEqualByComparingTo("120.00");
    }

    @Test
    @DisplayName("Applies the daily cap per 24-hour block")
    void appliesDailyCapPerTwentyFourHourBlock() {
        // When / Then
        // 26 billable hours = one capped day (10h) + 2h = 12h * 20.00
        assertThat(hourly.calculateFee(VehicleType.CAR, ENTRY, ENTRY.plus(Duration.ofHours(26))))
                .isEqualByComparingTo("240.00");
    }

    @Test
    @DisplayName("Surge decorator multiplies base fee")
    void surgeDecoratorMultipliesBaseFee() {
        // Given
        PricingStrategy busy = new SurgePricingDecorator(hourly, () -> 0.95);
        PricingStrategy quiet = new SurgePricingDecorator(hourly, () -> 0.10);
        Instant exit = ENTRY.plus(Duration.ofMinutes(150));

        // When / Then
        assertThat(busy.calculateFee(VehicleType.CAR, ENTRY, exit)).isEqualByComparingTo("90.00");
        assertThat(quiet.calculateFee(VehicleType.CAR, ENTRY, exit)).isEqualByComparingTo("60.00");
        assertThat(SurgePricingDecorator.multiplierFor(0.75)).isEqualByComparingTo("1.25");
    }

    @Test
    @DisplayName("Rejects exit before entry")
    void rejectsExitBeforeEntry() {
        // When / Then
        assertThatThrownBy(() -> hourly.calculateFee(VehicleType.CAR, ENTRY, ENTRY.minusSeconds(1)))
                .isInstanceOf(IllegalArgumentException.class);
    }
}
