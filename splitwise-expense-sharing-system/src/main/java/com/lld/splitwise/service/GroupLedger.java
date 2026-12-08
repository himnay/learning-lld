package com.lld.splitwise.service;

import com.lld.splitwise.balance.BalanceSheet;
import com.lld.splitwise.model.Expense;
import com.lld.splitwise.model.Group;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.locks.ReentrantLock;

/**
 * Mutable state of one group. Every field is guarded by {@link #lock}: an expense touches several
 * pairwise balances, and they must change together (the per-group sum must stay zero).
 */
final class GroupLedger {

    final String id;
    final String name;
    final ReentrantLock lock = new ReentrantLock();
    final Set<String> members = new LinkedHashSet<>();
    final List<Expense> entries = new ArrayList<>();
    final Map<String, Expense> entriesById = new HashMap<>();
    final Map<String, Expense> entryByIdempotencyKey = new HashMap<>();
    final Map<String, Object> requestByIdempotencyKey = new HashMap<>();
    final Map<String, Expense> reversalByOriginalId = new HashMap<>();
    final BalanceSheet balances = new BalanceSheet();

    GroupLedger(String id, String name) {
        this.id = id;
        this.name = name;
    }

    void append(Expense entry, String idempotencyKey, Object request) {
        entries.add(entry);
        entriesById.put(entry.id(), entry);
        balances.apply(entry);
        if (idempotencyKey != null) {
            entryByIdempotencyKey.put(idempotencyKey, entry);
            requestByIdempotencyKey.put(idempotencyKey, request);
        }
    }

    Group view() {
        return new Group(id, name, members);
    }
}
