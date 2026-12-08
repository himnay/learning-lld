package com.lld.atm.model;

import java.time.LocalDate;
import java.time.YearMonth;
import java.util.Objects;

/**
 * What the ATM reads from a card: number and expiry. The PIN is never on the card. {@link #toString()} masks
 * the number so it cannot leak into logs or receipts by accident.
 */
public record CardData(String number, YearMonth expiry) {

    public CardData {
        Objects.requireNonNull(number, "number");
        Objects.requireNonNull(expiry, "expiry");
        if (!number.matches("\\d{12,19}")) {
            throw new IllegalArgumentException("A card number has 12 to 19 digits");
        }
    }

    /** Bank identification number: the first six digits, used by the network to find the card's bank. */
    public String bin() {
        return number.substring(0, 6);
    }

    public String masked() {
        return "**** " + number.substring(number.length() - 4);
    }

    public boolean isExpiredOn(LocalDate date) {
        return expiry.isBefore(YearMonth.from(date));
    }

    @Override
    public String toString() {
        return "Card[" + masked() + ", " + expiry + "]";
    }
}
