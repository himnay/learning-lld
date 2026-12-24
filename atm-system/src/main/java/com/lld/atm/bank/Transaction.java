package com.lld.atm.bank;

import com.lld.atm.model.Money;

import java.time.LocalDate;
import java.util.Objects;

/** A money message the bank has seen, kept by transaction id so repeats are answered without applying twice. */
final class Transaction {

    enum Type { WITHDRAWAL, DEPOSIT, TRANSFER, PIN_CHANGE, UNKNOWN }

    final String id;
    final Type type;
    final String cardNumber;
    final String accountId;
    final String toAccountId;
    final Money amount;
    final Money fee;
    final LocalDate day;
    volatile TransactionState state;
    String declineReason;
    Money settled = Money.ZERO;
    PinHash previousPin;
    PinHash newPin;

    Transaction(String id, Type type, String cardNumber, String accountId, String toAccountId, Money amount, Money fee,
                LocalDate day, TransactionState state) {
        this.id = id;
        this.type = type;
        this.cardNumber = cardNumber;
        this.accountId = accountId;
        this.toAccountId = toAccountId;
        this.amount = amount;
        this.fee = fee;
        this.day = day;
        this.state = state;
    }

    static Transaction tombstone(String id, String cardNumber) {
        return new Transaction(id, Type.UNKNOWN, cardNumber, null, null, Money.ZERO, Money.ZERO, null,
                TransactionState.REVERSED);
    }

    boolean sameRequestAs(Transaction other) {
        return type == other.type && cardNumber.equals(other.cardNumber) && Objects.equals(accountId, other.accountId)
                && Objects.equals(toAccountId, other.toAccountId) && amount.equals(other.amount) && fee.equals(other.fee);
    }

    void decline(String reason) {
        declineReason = reason;
        state = TransactionState.DECLINED;
    }
}
