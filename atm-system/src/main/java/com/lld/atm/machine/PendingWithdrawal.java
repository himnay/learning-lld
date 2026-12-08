package com.lld.atm.machine;

import com.lld.atm.model.CardData;
import com.lld.atm.model.Money;

import java.util.Map;

/** An approved withdrawal whose cash has not been taken yet: the bank holds {@code amount + fee}. */
public record PendingWithdrawal(String txnId, CardData card, String accountId, Money amount, Money fee,
                                Map<Integer, Integer> plan) {

    public PendingWithdrawal {
        plan = Map.copyOf(plan);
    }
}
