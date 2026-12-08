package com.lld.splitwise.simplify;

import com.lld.splitwise.model.Money;
import com.lld.splitwise.model.Transaction;

import java.util.List;
import java.util.Map;

/**
 * Turns net balances (positive = is owed) into payments that settle everyone. Only net balances
 * matter: who originally owed whom is irrelevant once debts are simplified.
 */
@FunctionalInterface
public interface DebtSimplifier {

    List<Transaction> simplify(Map<String, Money> netBalances);
}
