package com.lld.atm.machine;

import com.lld.atm.host.HostGateway;
import com.lld.atm.host.HostUnavailableException;
import com.lld.atm.model.CardData;
import com.lld.atm.model.Money;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.List;
import java.util.function.Consumer;

/**
 * Store-and-forward for messages that report something that already happened (cash taken, cash retracted,
 * notes deposited). They must reach the bank eventually, so they are queued and resent in order until the bank
 * answers; the bank applies each transaction id once, so resending is safe. One the bank refuses is set aside
 * for reconciliation instead of blocking everything behind it. Not thread-safe: used under the ATM's lock.
 */
final class AdviceQueue {

    sealed interface Advice {
        String txnId();

        void sendTo(HostGateway host);
    }

    record Completion(String txnId, CardData card, Money amount) implements Advice {
        @Override
        public void sendTo(HostGateway host) {
            host.completeWithdrawal(txnId, card, amount);
        }

        @Override
        public String toString() {
            return txnId + " completion " + amount;
        }
    }

    record Reversal(String txnId, CardData card) implements Advice {
        @Override
        public void sendTo(HostGateway host) {
            host.reverse(txnId, card);
        }

        @Override
        public String toString() {
            return txnId + " reversal";
        }
    }

    record DepositCredit(String txnId, CardData card, String accountId, Money amount) implements Advice {
        @Override
        public void sendTo(HostGateway host) {
            host.deposit(txnId, card, accountId, amount);
        }

        @Override
        public String toString() {
            return txnId + " deposit " + amount;
        }
    }

    private final Deque<Advice> pending = new ArrayDeque<>();
    private final List<Advice> refused = new ArrayList<>();

    /** Queues the advice behind earlier ones and tries to send them all; true if this one was applied. */
    boolean submit(Advice advice, HostGateway host, Consumer<String> journal) {
        pending.addLast(advice);
        flush(host, journal);
        return !pending.contains(advice) && !refused.contains(advice);
    }

    /** Sends queued advices oldest first and stops at the first one the bank does not answer. */
    void flush(HostGateway host, Consumer<String> journal) {
        while (!pending.isEmpty()) {
            Advice next = pending.peekFirst();
            try {
                next.sendTo(host);
                journal.accept("advice sent: " + next);
            } catch (HostUnavailableException e) {
                return;
            } catch (RuntimeException e) {
                refused.add(next);
                journal.accept("advice refused, kept for reconciliation: " + next + " (" + e.getMessage() + ")");
            }
            pending.pollFirst();
        }
    }

    int size() {
        return pending.size();
    }

    List<Advice> refused() {
        return List.copyOf(refused);
    }
}
