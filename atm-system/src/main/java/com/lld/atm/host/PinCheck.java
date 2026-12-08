package com.lld.atm.host;

import com.lld.atm.model.AccountSummary;

import java.util.List;

/** The bank's answer to a PIN: go ahead with these accounts, try again, or keep the card. */
public record PinCheck(Outcome outcome, int attemptsLeft, List<AccountSummary> accounts) {

    public enum Outcome { OK, WRONG_PIN, RETAIN_CARD, EXPIRED, UNKNOWN_CARD }

    public PinCheck {
        accounts = List.copyOf(accounts);
    }

    public static PinCheck ok(List<AccountSummary> accounts) {
        return new PinCheck(Outcome.OK, 0, accounts);
    }

    public static PinCheck wrongPin(int attemptsLeft) {
        return new PinCheck(Outcome.WRONG_PIN, attemptsLeft, List.of());
    }

    public static PinCheck of(Outcome outcome) {
        return new PinCheck(outcome, 0, List.of());
    }
}
