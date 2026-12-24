package com.lld.splitwise.service;

import com.lld.splitwise.balance.BalanceSheet;
import com.lld.splitwise.model.Expense;
import com.lld.splitwise.model.ExpenseKind;
import com.lld.splitwise.model.ExpenseRequest;
import com.lld.splitwise.model.Group;
import com.lld.splitwise.model.Money;
import com.lld.splitwise.model.Split;
import com.lld.splitwise.model.SplitType;
import com.lld.splitwise.model.Transaction;
import com.lld.splitwise.model.User;
import com.lld.splitwise.simplify.DebtSimplifier;
import com.lld.splitwise.split.SplitStrategyRegistry;

import java.time.Clock;
import java.util.Collection;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.Supplier;

/**
 * Facade. Groups are independent, so each has its own lock: expenses in different groups never
 * contend, and all balance updates of one expense are atomic within its group.
 */
public final class SplitwiseService {

    private static final System.Logger LOG = System.getLogger(SplitwiseService.class.getName());

    private record SettlementRequest(String groupId, String from, String to, Money amount) {
    }

    private final Map<String, User> users = new ConcurrentHashMap<>();
    private final Map<String, String> userIdByEmail = new ConcurrentHashMap<>();
    private final Map<String, GroupLedger> groups = new ConcurrentHashMap<>();
    private final SplitStrategyRegistry splitStrategies;
    private final DebtSimplifier simplifier;
    private final Clock clock;
    private final List<ExpenseListener> listeners = new CopyOnWriteArrayList<>();
    private final AtomicLong ids = new AtomicLong();

    public SplitwiseService(SplitStrategyRegistry splitStrategies, DebtSimplifier simplifier, Clock clock) {
        this.splitStrategies = Objects.requireNonNull(splitStrategies, "splitStrategies");
        this.simplifier = Objects.requireNonNull(simplifier, "simplifier");
        this.clock = Objects.requireNonNull(clock, "clock");
    }

    public User registerUser(String name, String email) {
        String normalized = email.trim().toLowerCase(Locale.ROOT);
        User user = new User("U" + ids.incrementAndGet(), name, normalized);
        if (userIdByEmail.putIfAbsent(normalized, user.id()) != null) {
            throw new IllegalArgumentException("Email already registered: " + normalized);
        }
        users.put(user.id(), user);
        return user;
    }

    public Group createGroup(String name, Collection<String> memberIds) {
        if (memberIds.isEmpty()) {
            throw new IllegalArgumentException("A group needs members");
        }
        memberIds.forEach(this::requireUser);
        GroupLedger group = new GroupLedger("G" + ids.incrementAndGet(), name);
        group.members.addAll(memberIds);
        groups.put(group.id, group);
        return group.view();
    }

    public Group addMember(String groupId, String userId) {
        requireUser(userId);
        return withGroup(groupId, group -> {
            group.members.add(userId);
            return group.view();
        });
    }

    /** A member can only leave once they are fully settled in this group. */
    public Group removeMember(String groupId, String userId) {
        return withGroup(groupId, group -> {
            requireMember(group, userId);
            if (group.balances.hasOpenBalance(userId)) {
                throw new IllegalStateException(userId + " must settle up before leaving the group");
            }
            group.members.remove(userId);
            return group.view();
        });
    }

    /** Idempotent per {@code request.idempotencyKey()}; reusing a key for a different expense fails. */
    public Expense addExpense(ExpenseRequest request) {
        GroupLedger group = group(request.groupId());
        Expense[] created = new Expense[1];
        Expense result = withGroup(group, () -> {
            Expense existing = replay(group, request.idempotencyKey(), request);
            if (existing != null) {
                return existing;
            }
            requireMember(group, request.paidBy());
            List<Split> splits = splitStrategies.get(request.splitType()).split(request.amount(), request.participants());
            splits.forEach(split -> requireMember(group, split.userId()));
            Expense expense = new Expense(nextId("E"), group.id, request.description(), request.paidBy(),
                    request.amount(), request.splitType(), splits, ExpenseKind.EXPENSE, null, clock.instant());
            group.append(expense, request.idempotencyKey(), request);
            created[0] = expense;
            return expense;
        });
        if (created[0] != null) {
            notifyListeners(created[0]);
        }
        return result;
    }

    /**
     * "Delete" = append a reversal (the ledger is append-only, so history and audit survive).
     * Idempotent: deleting twice returns the same reversal. Editing = delete + add. Everyone in the
     * entry must still be a member, or a person who left the group would get a balance again.
     */
    public Expense deleteExpense(String groupId, String expenseId) {
        GroupLedger group = group(groupId);
        Expense[] created = new Expense[1];
        Expense result = withGroup(group, () -> {
            Expense original = group.entriesById.get(expenseId);
            if (original == null || original.kind() == ExpenseKind.REVERSAL) {
                throw new IllegalArgumentException("No reversible entry " + expenseId + " in " + groupId);
            }
            Expense existing = group.reversalByOriginalId.get(expenseId);
            if (existing != null) {
                return existing;
            }
            requireMember(group, original.paidBy());
            original.splits().forEach(split -> requireMember(group, split.userId()));
            Expense reversal = new Expense(nextId("E"), group.id, "Reversal of: " + original.description(),
                    original.paidBy(), original.amount(), original.splitType(), original.splits(),
                    ExpenseKind.REVERSAL, original.id(), clock.instant());
            group.append(reversal, null, null);
            group.reversalByOriginalId.put(expenseId, reversal);
            created[0] = reversal;
            return reversal;
        });
        if (created[0] != null) {
            notifyListeners(created[0]);
        }
        return result;
    }

    /**
     * {@code from} pays {@code to}, either a direct debt or a payment from {@link #suggestedSettlements}.
     * Rejects paying more than is owed. Idempotent per key.
     */
    public Expense settleUp(String idempotencyKey, String groupId, String from, String to, Money amount) {
        Objects.requireNonNull(idempotencyKey, "idempotencyKey");
        if (from.equals(to) || amount == null || !amount.isPositive()) {
            throw new IllegalArgumentException("Invalid settlement");
        }
        GroupLedger group = group(groupId);
        SettlementRequest request = new SettlementRequest(groupId, from, to, amount);
        Expense[] created = new Expense[1];
        Expense result = withGroup(group, () -> {
            Expense existing = replay(group, idempotencyKey, request);
            if (existing != null) {
                return existing;
            }
            requireMember(group, from);
            requireMember(group, to);
            Money payable = group.balances.payable(from, to);
            if (amount.compareTo(payable) > 0) {
                throw new IllegalStateException(from + " can pay " + to + " only " + payable + ", not " + amount);
            }
            Expense settlement = new Expense(nextId("E"), group.id, "Settlement", from, amount, SplitType.EXACT,
                    List.of(new Split(to, amount)), ExpenseKind.SETTLEMENT, null, clock.instant());
            group.append(settlement, idempotencyKey, request);
            created[0] = settlement;
            return settlement;
        });
        if (created[0] != null) {
            notifyListeners(created[0]);
        }
        return result;
    }

    /** Net amount {@code debtor} owes {@code creditor} in the group (negative = other way round). */
    public Money amountOwed(String groupId, String debtor, String creditor) {
        return withGroup(groupId, group -> group.balances.netOwed(debtor, creditor));
    }

    public Map<String, Money> netBalances(String groupId) {
        return withGroup(groupId, group -> group.balances.netBalances());
    }

    public List<Transaction> pairwiseDebts(String groupId) {
        return withGroup(groupId, group -> group.balances.debts());
    }

    /** Fewest payments that settle the whole group (depends on the configured simplifier). */
    public List<Transaction> suggestedSettlements(String groupId) {
        return simplifier.simplify(netBalances(groupId));
    }

    /**
     * A user's position across every group (positive = is owed overall). Each group is read under
     * its own lock, so this is a per-group-consistent snapshot, which is what the dashboard needs.
     */
    public Money overallBalance(String userId) {
        requireUser(userId);
        Money total = Money.ZERO;
        for (GroupLedger group : groups.values()) {
            total = total.plus(withGroup(group, () -> group.balances.netBalances().getOrDefault(userId, Money.ZERO)));
        }
        return total;
    }

    public List<Expense> ledger(String groupId) {
        return withGroup(groupId, group -> List.copyOf(group.entries));
    }

    /** Consistency check: balances rebuilt from the ledger equal the incrementally maintained ones. */
    public boolean verifyLedger(String groupId) {
        return withGroup(groupId, group -> BalanceSheet.replay(group.entries).equals(group.balances));
    }

    public void addListener(ExpenseListener listener) {
        listeners.add(Objects.requireNonNull(listener, "listener"));
    }

    // ---- helpers ----

    private static Expense replay(GroupLedger group, String key, Object request) {
        Expense existing = group.entryByIdempotencyKey.get(key);
        if (existing == null) {
            return null;
        }
        if (!group.requestByIdempotencyKey.get(key).equals(request)) {
            throw new IllegalStateException("Idempotency key " + key + " was already used for a different request");
        }
        return existing;
    }

    private <T> T withGroup(String groupId, java.util.function.Function<GroupLedger, T> action) {
        GroupLedger group = group(groupId);
        return withGroup(group, () -> action.apply(group));
    }

    private static <T> T withGroup(GroupLedger group, Supplier<T> action) {
        group.lock.lock();
        try {
            return action.get();
        } finally {
            group.lock.unlock();
        }
    }

    private GroupLedger group(String groupId) {
        GroupLedger group = groups.get(groupId);
        if (group == null) {
            throw new IllegalArgumentException("Unknown group " + groupId);
        }
        return group;
    }

    private void requireUser(String userId) {
        if (!users.containsKey(userId)) {
            throw new IllegalArgumentException("Unknown user " + userId);
        }
    }

    private static void requireMember(GroupLedger group, String userId) {
        if (!group.members.contains(userId)) {
            throw new IllegalArgumentException(userId + " is not a member of " + group.id);
        }
    }

    private String nextId(String prefix) {
        return prefix + ids.incrementAndGet();
    }

    private void notifyListeners(Expense entry) {
        for (ExpenseListener listener : listeners) {
            try {
                listener.onLedgerEntry(entry);
            } catch (RuntimeException e) {
                LOG.log(System.Logger.Level.WARNING, "Listener failed: " + e);
            }
        }
    }
}
