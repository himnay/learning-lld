package com.lld.hotel.booking;

import com.lld.hotel.model.Money;

import java.time.LocalDate;
import java.util.ArrayList;
import java.util.EnumSet;
import java.util.List;
import java.util.Set;

/**
 * The guest's bill: an append-only list of entries. Positive amounts are owed by the guest; payments are
 * negative and refunds positive, so the balance is what the guest still owes (negative means a credit).
 * Mistakes are corrected by new entries, never by editing old ones, which keeps the audit trail intact.
 */
public final class Folio {

    public enum Kind { ROOM, TAX, EXTRA, FEE, PAYMENT, REFUND }

    private static final Set<Kind> CHARGES = EnumSet.of(Kind.ROOM, Kind.TAX, Kind.EXTRA, Kind.FEE);

    public record Entry(LocalDate date, Kind kind, String description, Money amount) {

        @Override
        public String toString() {
            return String.format("%s  %-44s %9s", date, description, amount);
        }
    }

    private final List<Entry> entries = new ArrayList<>();

    synchronized void post(LocalDate date, Kind kind, String description, Money amount) {
        entries.add(new Entry(date, kind, description, amount));
    }

    public synchronized List<Entry> entries() {
        return List.copyOf(entries);
    }

    public synchronized Money balance() {
        return entries.stream().map(Entry::amount).reduce(Money.ZERO, Money::plus);
    }

    /** Everything charged: room nights, tax, extras and fees. */
    public synchronized Money charges() {
        return entries.stream().filter(entry -> CHARGES.contains(entry.kind()))
                .map(Entry::amount).reduce(Money.ZERO, Money::plus);
    }

    public synchronized Money total(Kind kind) {
        return entries.stream().filter(entry -> entry.kind() == kind)
                .map(Entry::amount).reduce(Money.ZERO, Money::plus);
    }
}
