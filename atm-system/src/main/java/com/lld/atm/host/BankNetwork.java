package com.lld.atm.host;

import com.lld.atm.model.Balance;
import com.lld.atm.model.CardData;
import com.lld.atm.model.LedgerEntry;
import com.lld.atm.model.Money;

import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/**
 * The switch between ATMs and banks: routes every message to the card's bank by the first six digits of the
 * card number. An ATM of one bank can serve cards of every connected bank.
 */
public final class BankNetwork implements HostGateway {

    private final Map<String, HostGateway> issuers = new ConcurrentHashMap<>();

    public void connect(String bin, HostGateway issuer) {
        if (issuers.putIfAbsent(bin, issuer) != null) {
            throw new IllegalArgumentException("BIN " + bin + " is already connected");
        }
    }

    @Override
    public PinCheck verifyPin(CardData card, String pin) {
        HostGateway issuer = issuers.get(card.bin());
        return issuer == null ? PinCheck.of(PinCheck.Outcome.UNKNOWN_CARD) : issuer.verifyPin(card, pin);
    }

    @Override
    public Balance balance(CardData card, String accountId) {
        return route(card).balance(card, accountId);
    }

    @Override
    public List<LedgerEntry> statement(CardData card, String accountId, int count) {
        return route(card).statement(card, accountId, count);
    }

    @Override
    public void authorizeWithdrawal(String txnId, CardData card, String accountId, Money amount, Money fee) {
        route(card).authorizeWithdrawal(txnId, card, accountId, amount, fee);
    }

    @Override
    public void completeWithdrawal(String txnId, CardData card, Money dispensed) {
        route(card).completeWithdrawal(txnId, card, dispensed);
    }

    @Override
    public void reverse(String txnId, CardData card) {
        route(card).reverse(txnId, card);
    }

    @Override
    public void deposit(String txnId, CardData card, String accountId, Money amount) {
        route(card).deposit(txnId, card, accountId, amount);
    }

    @Override
    public void transfer(String txnId, CardData card, String fromAccountId, String toAccountId, Money amount) {
        route(card).transfer(txnId, card, fromAccountId, toAccountId, amount);
    }

    @Override
    public void changePin(String txnId, CardData card, String oldPin, String newPin) {
        route(card).changePin(txnId, card, oldPin, newPin);
    }

    private HostGateway route(CardData card) {
        HostGateway issuer = issuers.get(card.bin());
        if (issuer == null) {
            throw new DeclinedException("This card is not supported at this ATM");
        }
        return issuer;
    }
}
