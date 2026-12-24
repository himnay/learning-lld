# <span style="color:hsl(201,80%,58%)">Splitwise: Expense Sharing</span>

Design an app for a group that shares costs: one person pays, the cost is split, and everybody can see who owes whom and settle up with few payments.

**The design in one breath:** money is a whole number of cents, and a split hands out every single cent. Each expense, payment and correction is one entry in a list that only grows, the ledger. The balances follow from the ledger and could be computed again at any time. Each group has one lock, so an entry and its balances change together. To settle up, only one number per person matters: how much they owe or are owed in total.

This page is the explanation you can give aloud. The questions that usually come next are in [FOLLOW-UPS.md](FOLLOW-UPS.md).

---

<a id="table-of-contents"></a>
## <a name="h-00-table-of-contents"><img src="images/icons/heading/README/00-table-of-contents.svg" height="36" align="middle" alt="Table of contents"></a>

1. [Requirements](#1-requirements)
2. [The main objects](#2-the-main-objects)
3. [The decisions that matter](#3-the-decisions-that-matter)
4. [How an expense is added](#4-how-an-expense-is-added)
5. [When two things happen at once](#5-when-two-things-happen-at-once)
6. [What changes at scale](#6-what-changes-at-scale)
7. [Run it](#7-run-it)

---

<a id="1-requirements"></a>
## 1. <a name="h-01-requirements"><img src="images/icons/heading/README/01-requirements.svg" height="36" align="middle" alt="Requirements"></a>

- **Create** groups, add members, and let members leave once they owe nothing and are owed nothing.
- **Add** an expense that one member paid, split equally, by exact amounts, by percent or by shares.
- **Show** who owes whom, and the total of one person across all groups.
- **Settle** a debt, fully or in part, and suggest the fewest payments that settle the whole group.
- **Delete** an expense without losing the history.

Assumptions to agree on first:

- There is one currency, and one person pays each expense.
- The app only writes down payments. The money itself moves outside.
- Nobody can pay more than is owed.
- Editing means deleting the expense and adding a new one.

<a id="2-the-main-objects"></a>
## 2. <a name="h-02-the-main-objects"><img src="images/icons/heading/README/02-the-main-objects.svg" height="36" align="middle" alt="The main objects"></a>

```mermaid
classDiagram
    class SplitwiseService {
        +addExpense(request) Expense
        +deleteExpense(groupId, expenseId) Expense
        +settleUp(key, groupId, from, to, amount) Expense
        +suggestedSettlements(groupId) List~Transaction~
    }
    class GroupLedger {
        members
        entries
        lock
        append(entry, key, request)
    }
    class Expense {
        paidBy
        amount
        splits
        kind
        reversalOf
    }
    class BalanceSheet {
        owes
        +apply(entry)
        +netBalances() Map
        +replay(ledger) BalanceSheet
    }
    class SplitStrategy {
        <<interface>>
        +split(total, participants) List~Split~
    }
    class DebtSimplifier {
        <<interface>>
        +simplify(netBalances) List~Transaction~
    }
    SplitwiseService *-- GroupLedger
    SplitwiseService --> SplitStrategy
    SplitwiseService --> DebtSimplifier
    GroupLedger *-- Expense
    GroupLedger *-- BalanceSheet
```

- `SplitwiseService` is the entry point. It finds the group, takes its lock and does the work.
- `GroupLedger` holds everything about one group: members, entries, balances and the lock.
- `Expense` is one entry of the ledger. Its kind is `EXPENSE`, `SETTLEMENT` (a payment) or `REVERSAL` (undoes an earlier entry). It never changes.
- `BalanceSheet` knows who owes whom, with at most one direction for each pair.
- `SplitStrategy` turns an amount into one share per person. There are four of them.
- `DebtSimplifier` turns the totals per person into a short list of payments.

<a id="3-the-decisions-that-matter"></a>
## 3. <a name="h-03-the-decisions-that-matter"><img src="images/icons/heading/README/03-the-decisions-that-matter.svg" height="36" align="middle" alt="The decisions that matter"></a>

### No cent is lost

`double` can't hold 0.10 exactly, so sums drift. `Money` is a `long` number of cents.

But 100.00 split among three people is still 33.333... each. So `Money.allocate` rounds every share down, which gives 99.99, and then hands out the cents that are left, one each. They go to the people who lost most by the rounding, and on a tie to the first user id. The result is 33.34, 33.33 and 33.33, and always adds up to the total.

Equal parts, percent and shares all use this one method. The participants are sorted first, so the same expense gives the same cents whatever order the app sends them in.

### The ledger only grows

Deleting an expense adds a `REVERSAL` with the opposite effect. Nothing is changed or removed, so everybody can see later what happened.

It also gives a strong check. The balances are only a result of the ledger, kept so that reading is fast. `verifyLedger` computes them again from the first entry and compares.

One rule belongs to it: an expense can only be deleted while everybody in it is still a member. Otherwise a person who left with nothing open would owe money again.

### Who owes whom, and the total per person

The balance sheet stores debts between pairs. If Bilal owes Asha 30 and then Asha owes Bilal 50, only "Asha owes Bilal 20" is left. That is what people want to see.

For settling up, the pairs don't matter, only each person's **net balance**: what they are owed minus what they owe. In a group, these always add up to zero.

### Few payments

Asha owes Bilal 10, and Bilal owes Chen 10. Bilal's net balance is zero, so one payment is enough: Asha pays Chen.

- `GreedyDebtSimplifier` lets the person who owes most pay the person who is owed most, and repeats. Each payment finishes at least one person, so `n` people need at most `n - 1` payments.
- `OptimalDebtSimplifier` finds the true minimum for up to 16 people. The idea: when the people can be divided into two teams, and the balances of each team add up to zero, one payment is saved. How it looks for such teams is explained in [FOLLOW-UPS.md](FOLLOW-UPS.md#2-the-fewest-payments).

Asha never had a debt to Chen, so `settleUp` can't only look at the pair. A payment is allowed up to the direct debt, or up to what Asha owes and Chen is owed in the whole group. The sheet then moves the debts behind it: Asha no longer owes Bilal, and Bilal no longer owes Chen.

<a id="4-how-an-expense-is-added"></a>
## 4. <a name="h-04-how-an-expense-is-added"><img src="images/icons/heading/README/04-how-an-expense-is-added.svg" height="36" align="middle" alt="How an expense is added"></a>

```mermaid
sequenceDiagram
    actor M as Member
    participant S as SplitwiseService
    participant G as GroupLedger
    participant P as SplitStrategy
    participant B as BalanceSheet
    M->>S: addExpense(request with key)
    S->>G: lock
    S->>G: was this key used before?
    G-->>S: no
    S->>P: split(100.00, three people)
    P-->>S: 33.34, 33.33, 33.33
    Note over S: payer and participants are members?
    S->>G: append(expense, key, request)
    G->>B: apply(expense)
    S->>G: unlock
    Note over S: now tell the listeners
    S-->>M: expense
```

The key is made by the app once per tap on "Save". If the answer gets lost and the app tries again, the same key returns the same expense. The same key with other data is refused, because that is a mistake in the app.

<a id="5-when-two-things-happen-at-once"></a>
## 5. <a name="h-05-when-two-things-happen-at-once"><img src="images/icons/heading/README/05-when-two-things-happen-at-once.svg" height="36" align="middle" alt="When two things happen at once"></a>

One expense changes several debts, and the group must add up to zero again afterwards. So the group is what gets locked, not the pair and not the whole app.

- **Many members add expenses at once.** They wait for each other for a moment, and every cent is right (`concurrentExpensesKeepBalancesExact`).
- **The same request arrives many times at the same moment.** The key is checked under the lock, so there is one expense (`simultaneousRetriesCreateOneExpense`).
- **Two payments for the same debt.** The second one sees the smaller debt and is refused if it is too much (`settleUpReducesDebtAndRejectsOverpayment` shows it one after the other).
- **A listener is slow or fails.** Listeners are called after the lock is released, and an error in one is only logged (`listenersSeeEachNewEntryExactlyOnce`).

The total across all groups locks one group after the other. It can miss an expense that is added while it runs, which is fine for a number on a start page.

<a id="6-what-changes-at-scale"></a>
## 6. <a name="h-06-what-changes-at-scale"><img src="images/icons/heading/README/06-what-changes-at-scale.svg" height="36" align="middle" alt="What changes at scale"></a>

- **The ledger and the balances** become tables, written in one transaction. Locking the group's row replaces the lock in memory.
- **The key** gets a unique index together with the group, and so does "reversal of", so an entry can be reversed only once.
- **Data is split by group**, because nothing needs two groups at once, except the total per person.
- **The total per person** is kept in its own table, updated from the ledger entries shortly after.
- **Messages to members** are saved in the same transaction and sent afterwards, so none is lost.
- **A nightly job** runs the check of `verifyLedger` on all groups that changed.

<a id="7-run-it"></a>
## 7. <a name="h-07-run-it"><img src="images/icons/heading/README/07-run-it.svg" height="36" align="middle" alt="Run it"></a>

From the repository root:

```bash
mvn -pl splitwise-expense-sharing-system verify                      # build and test
mvn -q -pl splitwise-expense-sharing-system compile exec:java        # demo: a trip with four people, settled at the end
```

Start reading at `SplitwiseService.addExpense()`, then `Money.allocate()` and `BalanceSheet.apply()`. In an interview, write `Money` with the leftover cents first, then the equal split, the ledger with its balances, and the greedy plan. Percent and shares are a few lines each after that.
