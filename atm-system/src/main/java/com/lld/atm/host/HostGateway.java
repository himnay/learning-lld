package com.lld.atm.host;

import com.lld.atm.model.Balance;
import com.lld.atm.model.CardData;
import com.lld.atm.model.LedgerEntry;
import com.lld.atm.model.Money;

import java.util.List;

/**
 * The messages an ATM exchanges with the card's bank (in real networks ISO 8583 over a switch). Every message
 * that changes money carries a transaction id unique per ATM, so the bank can apply it exactly once however
 * often it is resent. A request that gets no answer throws {@link HostUnavailableException}: the ATM then cannot
 * know whether it was applied and sends a reversal.
 */
public interface HostGateway {

    PinCheck verifyPin(CardData card, String pin);

    Balance balance(CardData card, String accountId);

    /** Newest first. */
    List<LedgerEntry> statement(CardData card, String accountId, int count);

    /** Holds {@code amount + fee}; nothing is taken until {@link #completeWithdrawal}. */
    void authorizeWithdrawal(String txnId, CardData card, String accountId, Money amount, Money fee);

    /** Advice after the cash was taken: charges what was actually paid out (plus the fee) and frees the rest. */
    void completeWithdrawal(String txnId, CardData card, Money dispensed);

    /** Advice: undo {@code txnId} if it was applied, or remember it so a late copy of the request is refused. */
    void reverse(String txnId, CardData card);

    /** Advice: the notes are already in the machine, so the bank must credit them; never reversed. */
    void deposit(String txnId, CardData card, String accountId, Money amount);

    void transfer(String txnId, CardData card, String fromAccountId, String toAccountId, Money amount);

    void changePin(String txnId, CardData card, String oldPin, String newPin);
}
