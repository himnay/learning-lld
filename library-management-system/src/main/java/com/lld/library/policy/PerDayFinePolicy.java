package com.lld.library.policy;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.LocalDate;
import java.time.temporal.ChronoUnit;
import java.util.Objects;

/** {@code ratePerDay} for each day late beyond {@code graceDays}, capped at {@code cap}. */
public final class PerDayFinePolicy implements FinePolicy {

    private final BigDecimal ratePerDay;
    private final int graceDays;
    private final BigDecimal cap;

    public PerDayFinePolicy(BigDecimal ratePerDay, int graceDays, BigDecimal cap) {
        this.ratePerDay = Objects.requireNonNull(ratePerDay, "ratePerDay");
        this.cap = Objects.requireNonNull(cap, "cap");
        if (graceDays < 0) {
            throw new IllegalArgumentException("graceDays must be >= 0");
        }
        this.graceDays = graceDays;
    }

    @Override
    public BigDecimal fineFor(LocalDate dueOn, LocalDate returnedOn) {
        long daysLate = ChronoUnit.DAYS.between(dueOn, returnedOn) - graceDays;
        if (daysLate <= 0) {
            return BigDecimal.ZERO.setScale(2);
        }
        return ratePerDay.multiply(BigDecimal.valueOf(daysLate)).min(cap).setScale(2, RoundingMode.HALF_UP);
    }
}
