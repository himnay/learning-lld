package com.lld.parkinglot.strategy.pricing;

import com.lld.parkinglot.model.VehicleType;

import java.math.BigDecimal;
import java.time.Instant;

/** Strategy pattern for fees. Takes plain values (not a Ticket) so it is trivially unit-testable. */
@FunctionalInterface
public interface PricingStrategy {

    BigDecimal calculateFee(VehicleType vehicleType, Instant entryTime, Instant exitTime);
}
