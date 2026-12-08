package com.lld.atm.bank;

import com.lld.atm.model.AccountType;
import com.lld.atm.model.Balance;
import com.lld.atm.model.LedgerEntry;
import com.lld.atm.model.Money;

import java.time.Instant;
import java.util.ArrayList;
import java.util.List;

/** Ledger balance plus holds. Guarded by its own monitor; the bank locks accounts in id order. */
public final class Account {

    private final String id;
    private final AccountType type;
    private final List<LedgerEntry> ledger = new ArrayList<>();
    private Money balance = Money.ZERO;
    private Money held = Money.ZERO;

    Account(String id, AccountType type) {
        this.id = id;
        this.type = type;
    }

    public String id() {
        return id;
    }

    public AccountType type() {
        return type;
    }

    public synchronized Balance balance() {
        return new Balance(balance, available());
    }

    synchronized Money available() {
        return balance.minus(held);
    }

    synchronized void hold(Money amount) {
        held = held.plus(amount);
    }

    synchronized void release(Money amount) {
        held = held.minus(amount);
    }

    /** Positive credits, negative debits. */
    synchronized void post(Instant at, String description, Money amount) {
        balance = balance.plus(amount);
        ledger.add(new LedgerEntry(at, description, amount, balance));
    }

    synchronized List<LedgerEntry> newestFirst(int count) {
        List<LedgerEntry> result = new ArrayList<>(ledger.reversed().subList(0, Math.min(count, ledger.size())));
        return List.copyOf(result);
    }
}
