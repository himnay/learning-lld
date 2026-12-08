package com.lld.atm.machine;

import com.lld.atm.AtmException;
import com.lld.atm.model.AccountSummary;
import com.lld.atm.model.CardData;

import java.time.Duration;
import java.time.Instant;
import java.util.List;

/** One customer's visit: the card, the accounts the bank allowed after the PIN, and the last key press. */
public record Session(CardData card, List<AccountSummary> accounts, boolean otherBankCard, Instant lastActivity) {

    public Session {
        accounts = List.copyOf(accounts);
    }

    Session touch(Instant now) {
        return new Session(card, accounts, otherBankCard, now);
    }

    Session signedIn(List<AccountSummary> allowed, Instant now) {
        return new Session(card, allowed, otherBankCard, now);
    }

    void requireAccount(String accountId) {
        if (accounts.stream().noneMatch(account -> account.id().equals(accountId))) {
            throw new AtmException("Choose one of your accounts");
        }
    }

    boolean idleFor(Duration timeout, Instant now) {
        return !now.isBefore(lastActivity.plus(timeout));
    }
}
