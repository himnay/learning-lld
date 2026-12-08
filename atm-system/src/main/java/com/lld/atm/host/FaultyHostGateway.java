package com.lld.atm.host;

import com.lld.atm.model.Balance;
import com.lld.atm.model.CardData;
import com.lld.atm.model.LedgerEntry;
import com.lld.atm.model.Money;

import java.util.List;
import java.util.Map;
import java.util.Queue;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.function.Supplier;

/**
 * Decorator that simulates an unreliable network for demos and tests: a message can be lost on the way to the
 * bank (never applied) or on the way back (applied, but the ATM never hears so). Both look the same to the ATM.
 */
public final class FaultyHostGateway implements HostGateway {

    public enum Operation { VERIFY_PIN, BALANCE, STATEMENT, AUTHORIZE, COMPLETE, REVERSE, DEPOSIT, TRANSFER, CHANGE_PIN }

    public enum Fault { LOSE_REQUEST, LOSE_REPLY }

    private final HostGateway target;
    private final Map<Operation, Queue<Fault>> faults = new ConcurrentHashMap<>();
    private volatile boolean down;

    public FaultyHostGateway(HostGateway target) {
        this.target = target;
    }

    /** The next call of {@code operation} suffers {@code fault}. */
    public void failNext(Operation operation, Fault fault) {
        faults.computeIfAbsent(operation, o -> new ConcurrentLinkedQueue<>()).add(fault);
    }

    /** While down, every request is lost before reaching the bank. */
    public void setDown(boolean down) {
        this.down = down;
    }

    @Override
    public PinCheck verifyPin(CardData card, String pin) {
        return call(Operation.VERIFY_PIN, () -> target.verifyPin(card, pin));
    }

    @Override
    public Balance balance(CardData card, String accountId) {
        return call(Operation.BALANCE, () -> target.balance(card, accountId));
    }

    @Override
    public List<LedgerEntry> statement(CardData card, String accountId, int count) {
        return call(Operation.STATEMENT, () -> target.statement(card, accountId, count));
    }

    @Override
    public void authorizeWithdrawal(String txnId, CardData card, String accountId, Money amount, Money fee) {
        run(Operation.AUTHORIZE, () -> target.authorizeWithdrawal(txnId, card, accountId, amount, fee));
    }

    @Override
    public void completeWithdrawal(String txnId, CardData card, Money dispensed) {
        run(Operation.COMPLETE, () -> target.completeWithdrawal(txnId, card, dispensed));
    }

    @Override
    public void reverse(String txnId, CardData card) {
        run(Operation.REVERSE, () -> target.reverse(txnId, card));
    }

    @Override
    public void deposit(String txnId, CardData card, String accountId, Money amount) {
        run(Operation.DEPOSIT, () -> target.deposit(txnId, card, accountId, amount));
    }

    @Override
    public void transfer(String txnId, CardData card, String fromAccountId, String toAccountId, Money amount) {
        run(Operation.TRANSFER, () -> target.transfer(txnId, card, fromAccountId, toAccountId, amount));
    }

    @Override
    public void changePin(String txnId, CardData card, String oldPin, String newPin) {
        run(Operation.CHANGE_PIN, () -> target.changePin(txnId, card, oldPin, newPin));
    }

    private void run(Operation operation, Runnable action) {
        call(operation, () -> {
            action.run();
            return null;
        });
    }

    private <T> T call(Operation operation, Supplier<T> action) {
        if (down) {
            throw new HostUnavailableException();
        }
        Queue<Fault> queue = faults.get(operation);
        Fault fault = queue == null ? null : queue.poll();
        if (fault == Fault.LOSE_REQUEST) {
            throw new HostUnavailableException();
        }
        T result = action.get();
        if (fault == Fault.LOSE_REPLY) {
            throw new HostUnavailableException();
        }
        return result;
    }
}
