package com.lld.bookstore.order;

import com.lld.bookstore.model.Format;
import com.lld.bookstore.model.Money;

import java.math.BigDecimal;
import java.math.RoundingMode;

/**
 * Sales tax by format. Many places tax printed books and e-books differently (printed zero-rated, digital at a
 * reduced or full rate), so the rate depends on the edition, not the work. Tax is rounded half up on each line.
 */
@FunctionalInterface
public interface TaxPolicy {

    Money taxOn(Format format, Money amount);

    /** Printed books zero-rated, digital editions at 5%. */
    static TaxPolicy standard() {
        return rates(0, 5);
    }

    static TaxPolicy rates(int printPercent, int digitalPercent) {
        return (format, amount) -> new Money(BigDecimal.valueOf(amount.cents())
                .multiply(BigDecimal.valueOf(format.digital() ? digitalPercent : printPercent))
                .divide(BigDecimal.valueOf(100), 0, RoundingMode.HALF_UP).longValueExact());
    }
}
