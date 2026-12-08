package com.lld.atm.bank;

import com.lld.atm.model.Money;

import java.time.LocalDate;
import java.time.YearMonth;
import java.util.List;

/** The bank's side of a card. Guarded by its own monitor: the bank synchronizes on it for every change. */
final class CardRecord {

    final String number;
    final YearMonth expiry;
    final List<String> accountIds;
    PinHash pin;
    int failedPinAttempts;
    volatile CardStatus status = CardStatus.ACTIVE;
    private LocalDate usageDay;
    private Money withdrawnThatDay = Money.ZERO;

    CardRecord(String number, YearMonth expiry, List<String> accountIds, PinHash pin) {
        this.number = number;
        this.expiry = expiry;
        this.accountIds = List.copyOf(accountIds);
        this.pin = pin;
    }

    Money withdrawnOn(LocalDate day) {
        return day.equals(usageDay) ? withdrawnThatDay : Money.ZERO;
    }

    /** Adds to (or with a negative delta gives back) the cash taken on {@code day}; a past day is left alone. */
    void addWithdrawn(LocalDate day, Money delta) {
        if (!day.equals(usageDay)) {
            if (delta.isNegative()) {
                return; // giving back for a day that is over changes nothing
            }
            usageDay = day;
            withdrawnThatDay = Money.ZERO;
        }
        Money total = withdrawnThatDay.plus(delta);
        withdrawnThatDay = total.isNegative() ? Money.ZERO : total;
    }
}
