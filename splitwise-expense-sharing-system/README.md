# Splitwise / Expense Sharing System

> Design an expense-sharing app: users form groups, add expenses split equally, by exact amounts, by percentage or by shares, see who owes whom, settle up, and get a suggested list of the fewest payments that clears every debt.

Interviewers use this problem to test **money correctness** (rounding, no lost cents), **extensible split logic** (Strategy + Template Method), **auditability** (append-only ledger, idempotent writes) and an **algorithmic follow-up** (minimise the number of settlement payments, which is NP-hard).

---

## Table of Contents

1. [Problem Statement](#1-problem-statement)
2. [Clarifying Questions](#2-clarifying-questions)
3. [Requirements](#3-requirements)
4. [Use Case Diagram](#4-use-case-diagram)
5. [Core Entities](#5-core-entities)
6. [Class Diagram](#6-class-diagram)
7. [Sequence Diagram: Add Expense](#7-sequence-diagram-add-expense)
8. [State Machine Diagram: Ledger Entry](#8-state-machine-diagram-ledger-entry)
9. [Data Flow Diagram](#9-data-flow-diagram)
10. [Activity Diagram: Optimal Debt Simplification](#10-activity-diagram-optimal-debt-simplification)
11. [Key Algorithms](#11-key-algorithms)
12. [Design Patterns, Principles and Best Practices](#12-design-patterns-principles-and-best-practices)
13. [Concurrency and Thread Safety](#13-concurrency-and-thread-safety)
14. [Edge Cases and Cross-Questions](#14-edge-cases-and-cross-questions)
15. [Scaling to Production](#15-scaling-to-production)
16. [Design Decisions and Trade-offs](#16-design-decisions-and-trade-offs)
17. [Interview Q&A](#17-interview-qa)
    - [Q1. Why `long` cents and not `BigDecimal` or `double`?](#q1-why-long-cents-and-not-bigdecimal-or-double)
    - [Q2. How do you split 100.00 among three people?](#q2-how-do-you-split-10000-among-three-people)
    - [Q3. Why sort participants by user id before allocating?](#q3-why-sort-participants-by-user-id-before-allocating)
    - [Q4. Why is delete implemented as a reversal entry?](#q4-why-is-delete-implemented-as-a-reversal-entry)
    - [Q5. How is an edit done?](#q5-how-is-an-edit-done)
    - [Q6. What is netting and why do it?](#q6-what-is-netting-and-why-do-it)
    - [Q7. How do you know the balances are right?](#q7-how-do-you-know-the-balances-are-right)
    - [Q8. Show me a case where greedy simplification is not optimal.](#q8-show-me-a-case-where-greedy-simplification-is-not-optimal)
    - [Q9. Why is optimal simplification hard, and how does the DP work?](#q9-why-is-optimal-simplification-hard-and-how-does-the-dp-work)
    - [Q10. Simplification makes me pay someone I never shared an expense with. Is that acceptable?](#q10-simplification-makes-me-pay-someone-i-never-shared-an-expense-with-is-that-acceptable)
    - [Q11. Why a lock per group, not a global lock or a lock per pair?](#q11-why-a-lock-per-group-not-a-global-lock-or-a-lock-per-pair)
    - [Q12. Two retries of the same request arrive at the same time. What happens?](#q12-two-retries-of-the-same-request-arrive-at-the-same-time-what-happens)
    - [Q13. How do you compute one user's balance across 200 groups at scale?](#q13-how-do-you-compute-one-users-balance-across-200-groups-at-scale)
    - [Q14. How would you support multiple currencies?](#q14-how-would-you-support-multiple-currencies)
    - [Q15. How would you add recurring expenses (monthly rent)?](#q15-how-would-you-add-recurring-expenses-monthly-rent)
    - [Q16. Two people add the same dinner. Can you deduplicate it?](#q16-two-people-add-the-same-dinner-can-you-deduplicate-it)
    - [Q17. How did you test the algorithms?](#q17-how-did-you-test-the-algorithms)
18. [Complexity](#18-complexity)
19. [Interview Plan (60-90 min)](#19-interview-plan-60-90-min)
20. [Project Structure and How to Run](#20-project-structure-and-how-to-run)

---

## 1. Problem Statement

Users create groups (a trip, a flat). Any member can add an expense paid by one member and split among some members using one of four split types. The system tracks how much each person owes each other person, lets people settle up, supports deleting/editing expenses without losing history, and suggests the minimum set of payments that settles the group.

## 2. Clarifying Questions

| Question | Assumption |
|---|---|
| Split types? | EQUAL, EXACT, PERCENT, SHARE (weights). |
| Who gets the leftover cent of 100 / 3? | Deterministic: participants in user-id order. |
| One payer or several per expense? | One payer (multi-payer covered as an extension). |
| Single currency? | Yes; multi-currency is an extension. |
| Can expenses be edited or deleted? | Yes, by appending a reversal entry; history is never rewritten. |
| Should debts be simplified? | Yes, as a suggestion; pairwise debts are still available. |
| Overpaying when settling up? | Rejected. |

## 3. Requirements

**Functional**
- Register users (unique email), create groups, add/remove members.
- Add expenses with four split types; validate splits; payer need not participate.
- Pairwise balances (netted), net balance per user, overall balance across groups.
- Settle up (partial allowed, overpayment rejected); delete expense via reversal.
- Suggested settlements: greedy, or optimal for groups up to 16 people.
- Notify listeners about new ledger entries.

**Non-functional**
- **Exactness:** splits always add up to the total; group balances always sum to zero.
- **Idempotency:** retried "Save" never creates a duplicate expense.
- **Auditability:** append-only ledger; balances can be rebuilt from it at any time.
- **Concurrency:** many members adding expenses to one group at once.

## 4. Use Case Diagram

```mermaid
flowchart LR
    member(["Group member"])
    notifier(["Notification service"])
    subgraph system ["Splitwise"]
        uc1(["Register and create group"])
        uc2(["Add expense: equal, exact, percent, shares"])
        uc3(["Delete or edit expense"])
        uc4(["See balances: pairwise, net, overall"])
        uc5(["Settle up"])
        uc6(["Get fewest-payments plan"])
        uc7(["Leave group"])
    end
    member --> uc1
    member --> uc2
    member --> uc3
    member --> uc4
    member --> uc5
    member --> uc6
    member --> uc7
    uc2 --> notifier
    uc5 --> notifier
```

## 5. Core Entities

| Entity | Responsibility |
|---|---|
| `Money` (record) | Whole cents (`long`); exact arithmetic; largest-remainder `allocate`. |
| `User`, `Group` (records) | Identity; read-only group view. |
| `ExpenseRequest` | Client input incl. idempotency key and split inputs. |
| `Expense` (record) | Immutable ledger entry: `EXPENSE`, `SETTLEMENT` or `REVERSAL`. |
| `SplitStrategy` + `AbstractSplitStrategy` | Template method: shared validation, type-specific split. |
| `SplitStrategyRegistry` | Factory mapping `SplitType` to strategy. |
| `BalanceSheet` | Netted pairwise debts; `replay(ledger)` rebuilds from scratch. |
| `DebtSimplifier` | `GreedyDebtSimplifier`, `OptimalDebtSimplifier` (bitmask DP). |
| `GroupLedger` (internal) | Per-group lock, ledger, idempotency index, balances. |
| `SplitwiseService` | Facade. |

## 6. Class Diagram

```mermaid
classDiagram
    direction LR
    class SplitwiseService {
        +registerUser(name, email) User
        +createGroup(name, members) Group
        +addExpense(ExpenseRequest) Expense
        +deleteExpense(groupId, expenseId) Expense
        +settleUp(key, groupId, from, to, Money) Expense
        +netBalances(groupId) Map
        +overallBalance(userId) Money
        +suggestedSettlements(groupId) List
        +verifyLedger(groupId) boolean
    }
    class GroupLedger {
        -ReentrantLock lock
        -List~Expense~ entries
        -Map entryByIdempotencyKey
        -BalanceSheet balances
    }
    class BalanceSheet {
        -Map owes
        +apply(Expense)
        +record(debtor, creditor, Money)
        +netOwed(debtor, creditor) Money
        +netBalances() Map
        +replay(List)$ BalanceSheet
    }
    class SplitStrategy {
        <<interface>>
        +type() SplitType
        +split(Money, List) List
    }
    class AbstractSplitStrategy {
        <<abstract>>
        +split(Money, List) List
        #doSplit(Money, List) List
    }
    class DebtSimplifier {
        <<interface>>
        +simplify(Map) List
    }
    class Money {
        <<record>>
        +long cents
        +allocate(List) List
    }
    class Expense {
        <<record>>
        +String paidBy
        +Money amount
        +List~Split~ splits
        +ExpenseKind kind
    }
    SplitwiseService "1" *-- "*" GroupLedger
    SplitwiseService --> SplitStrategyRegistry
    SplitwiseService --> DebtSimplifier
    GroupLedger *-- BalanceSheet
    GroupLedger "1" o-- "*" Expense
    SplitStrategyRegistry o-- SplitStrategy
    SplitStrategy <|.. AbstractSplitStrategy
    AbstractSplitStrategy <|-- EqualSplitStrategy
    AbstractSplitStrategy <|-- ExactSplitStrategy
    AbstractSplitStrategy <|-- PercentSplitStrategy
    AbstractSplitStrategy <|-- ShareSplitStrategy
    DebtSimplifier <|.. GreedyDebtSimplifier
    DebtSimplifier <|.. OptimalDebtSimplifier
    OptimalDebtSimplifier --> GreedyDebtSimplifier : per segment / fallback
```

## 7. Sequence Diagram: Add Expense

```mermaid
sequenceDiagram
    actor U as Member
    participant S as SplitwiseService
    participant G as GroupLedger
    participant R as SplitStrategyRegistry
    participant St as SplitStrategy
    participant B as BalanceSheet
    participant L as Listeners
    U->>S: addExpense(request with idempotencyKey)
    S->>G: lock()
    S->>G: entryByIdempotencyKey.get(key)
    alt key seen before
        S-->>U: same Expense (or conflict if payload differs)
    else new key
        S->>R: get(splitType)
        R-->>S: strategy
        S->>St: split(total, participants)
        St->>St: validate, sort by user id, allocate exact cents
        St-->>S: List of Split
        S->>S: payer and participants are members?
        S->>G: append(expense) to ledger
        G->>B: apply(expense): each participant owes payer, netted per pair
        S->>G: unlock()
        S-)L: onLedgerEntry(expense)
        S-->>U: Expense
    end
```

## 8. State Machine Diagram: Ledger Entry

Entries are immutable; "deleting" only adds a reversal that points at the original.

```mermaid
stateDiagram-v2
    [*] --> Active : addExpense or settleUp
    Active --> Reversed : deleteExpense appends REVERSAL
    Reversed --> Reversed : deleteExpense again returns same reversal
    Reversed --> [*]
    note right of Reversed : Edit = delete + add a new expense
```

## 9. Data Flow Diagram

```mermaid
flowchart LR
    member["Member"] -- "expense request" --> p1(("1. Validate and split"))
    p1 -- "exact splits" --> p2(("2. Append to ledger"))
    p2 --> ledger[("Ledger: append-only entries")]
    p2 -- "entry" --> p3(("3. Update netted pairwise balances"))
    p3 --> sheet[("Balance sheet")]
    sheet -- "net balances" --> p4(("4. Simplify debts"))
    p4 -- "fewest payments" --> member
    ledger -- "replay" --> p5(("5. Verify or rebuild"))
    p5 -- "compare" --> sheet
    p2 -- "event" --> notify["Notification service"]
```

## 10. Activity Diagram: Optimal Debt Simplification

```mermaid
flowchart TD
    start(["Net balances"]) --> nz["Drop zero balances: k people left"]
    nz --> big{"k > maxPeople?"}
    big -- yes --> greedy(["Greedy: largest creditor with largest debtor"])
    big -- no --> sums["sum[mask] for all 2^k subsets"]
    sums --> dp["dp[mask] = max over i of dp[mask without i], +1 if sum[mask] = 0"]
    dp --> order["Rebuild best ordering from the full mask backwards"]
    order --> cut["Cut ordering wherever the prefix sum is 0: zero-sum segments"]
    cut --> settle["Settle each segment greedily: s - 1 payments"]
    settle --> done(["k - number_of_segments payments = minimum"])
```

## 11. Key Algorithms

**Exact allocation (largest remainder).** To split 100.00 by weights, each part is `floor(total × w / Σw)` computed with integers, then the leftover cents go to the parts with the largest remainders. Parts always add up to the total. `100 / 3 = 33.34 + 33.33 + 33.33`; `33.33% / 33.33% / 33.34%` of 100 = `33.33 / 33.33 / 33.34`.

**Netting.** If Bilal owes Asha 30 and then Asha owes Bilal 50, the sheet stores only "Asha owes Bilal 20". For each pair at most one direction is non-zero.

**Greedy simplification.** Max-heap of creditors and debtors; match the largest of each, settle the smaller amount, push back the remainder. O(n log n); at most n−1 payments, but not always the minimum. Example where greedy needs 4 but 3 is enough: `A +10, B +9, C +8, D −17, E −10` (pair A with E, and B, C with D).

**Optimal simplification.** A zero-sum group of size s needs exactly s−1 payments, so the minimum is `k − (max number of disjoint zero-sum groups)`. Deciding that is NP-hard (it contains subset sum). For small k a bitmask DP solves it in O(2^k · k): `dp[mask]` is the largest number of zero-sum prefixes over orderings of `mask`. The best ordering is rebuilt and cut into zero-sum segments, each settled greedily. Tests check on 300 random cases that the optimal plan always settles everything and is never longer than greedy.

## 12. Design Patterns, Principles and Best Practices

### Design patterns

| Pattern | Where | Why it fits here |
|---|---|---|
| **Strategy** | `SplitStrategy` (`Equal`, `Exact`, `Percent`, `Share`), `DebtSimplifier` (`Greedy`, `Optimal`) | Split rules and simplification algorithms vary independently of the service. |
| **Template method** | `AbstractSplitStrategy.split` | Validation, duplicate checks, participant ordering and the sum-equals-total check live once; subclasses implement only the math. |
| **Registry (factory)** | `SplitStrategyRegistry.withDefaults()` | Maps `SplitType` to its strategy; new types are registered at startup. |
| **Event sourcing (lite)** | Append-only ledger, `BalanceSheet.replay` | Full audit trail, delete by reversal, balances that can be rebuilt and verified. |
| **Observer** | `ExpenseListener` | Notifications and activity feeds without coupling. |
| **Value object** | `Money`, `Split`, `Expense`, `Transaction`, `ExpenseRequest` records | Immutable, compared by value, safe across threads. |
| **Facade** | `SplitwiseService` | One entry point; `GroupLedger` stays package-private. |
| **Static factory** | `Money.of`, `Money.ofCents`, `ExpenseRequest.equal(...)` | Named, validated construction. |

### Principles

| Principle | How it shows up | Why |
|---|---|---|
| **Single responsibility** | Split math (`split`), bookkeeping (`BalanceSheet`), simplification (`simplify`) and workflow (`SplitwiseService`) are separate. | A new simplification algorithm cannot break expense entry. |
| **Open/closed** | New split type = new `AbstractSplitStrategy` subclass + registry entry. | No `switch` statements to edit. |
| **Liskov substitution** | Every strategy must return splits that add up exactly to the total; the template method enforces it. | Callers trust any strategy without re-checking. |
| **Dependency inversion** | The service receives the registry, a `DebtSimplifier` and a `Clock`. | Tests swap simplifiers and freeze time. |
| **Aggregate as consistency boundary (DDD)** | The group owns its ledger and balances; one lock per group. | The invariant "a group's balances sum to zero" is protected exactly where it lives. |
| **Make illegal states unrepresentable** | `Money` rejects fractions of a cent; percent splits must total exactly 100; a reversal cannot be reversed. | Invalid data is rejected at creation, not discovered at settle-up time. |
| **Immutability** | Ledger entries are records and never change; corrections are new entries. | History cannot be rewritten; readers need no locks on entries. |
| **DRY** | Validation and the invariant check exist once, in the template method. | Four strategies cannot each get rounding slightly wrong. |

### Best practices

| Practice | Where | Why |
|---|---|---|
| Integer money with exact arithmetic | `Money` (`long` cents, overflow-checked) | No floating-point drift; overflow fails loudly instead of wrapping. |
| Deterministic rounding | Largest remainder, ties to the earliest participant by user id | The same input always gives the same cents, and shares always sum to the total. |
| Idempotency keys with payload comparison | `addExpense`, `settleUp` | Retries are safe; reusing a key for different data is reported as a bug. |
| Verifiable state | `verifyLedger` replays the ledger and compares it with the live sheet | Detects corruption; the same check runs as a nightly job in production. |
| Listeners after unlock, isolated | `SplitwiseService` | A slow or failing notification cannot block or roll back an expense. |
| Property-style tests | 300 random groups: the optimal plan settles everything and is never longer than greedy | Covers cases nobody would write by hand. |
| Concurrency test | 1,000 virtual threads add expenses to one group | Balances stay exact and the ledger replay still matches. |

## 13. Concurrency and Thread Safety

- **One lock per group** (`GroupLedger.lock`). An expense updates several pairwise balances, and they must change together so the group still sums to zero. Groups never contend with each other.
- **Idempotency check inside the lock**, so two retries of the same request racing each other still create one expense. A `ConcurrentHashMap.computeIfAbsent` that takes the group lock inside its callback could deadlock, so the index lives under the group lock instead.
- **Listeners run after the lock is released**, and each is isolated with try/catch.
- `overallBalance` reads each group under its own lock: consistent per group, no global lock.
- `concurrentExpensesKeepBalancesExact`: 1,000 virtual threads add expenses to one group; balances are exact and `verifyLedger` (replay equals live sheet) holds.

## 14. Edge Cases and Cross-Questions

| # | Interviewer asks | Answer | Code / test |
|---|---|---|---|
| 1 | Split 100 three ways. | 33.34 + 33.33 + 33.33; parts always sum to the total. | `equalSplitGivesLeftoverCentsToTheFirstParticipants` |
| 2 | Who gets the extra cent, and is it stable? | First by user id, independent of input order. Rotating the extra cent is a policy tweak. | `leftoverCentDependsOnUserIdNotOnInputOrder` |
| 3 | Percentages add up to 90, exact amounts to 90 of 100. | Rejected with a clear message. | `percentSplit...`, `exactSplitMustAddUpToTheTotal` |
| 4 | 33.33% three times plus rounding. | Fractional percentages allowed; must total exactly 100. | `percentSplitHandlesFractionalPercentages...` |
| 5 | Why not `double`? | `0.1 + 0.2 != 0.3`. Long cents with `Math.addExact` (overflow throws). | `Money` |
| 6 | Payer does not participate (buys a gift). | Allowed; all participants owe the payer. | `payerDoesNotHaveToBeAParticipant` |
| 7 | Same person twice, zero or negative shares. | Rejected. | `rejectsDuplicateOrNonPositiveParticipants` |
| 8 | Non-member pays or participates. | Rejected. | `outsidersCannotPayOrParticipate` |
| 9 | User taps Save twice / network retry. | Idempotency key per request: same key returns the same expense; same key with a different payload is a conflict. | `retriedRequestDoesNotCreateASecondExpense` |
| 10 | Edit or delete an expense. | Append a reversal (history kept, idempotent); edit = delete + add. Reversals cannot be reversed. | `deleteAppendsAReversalAndRestoresBalances` |
| 11 | A owes B 30, then B owes A 50. | Netted: A owes B 20. | `opposingDebtsBetweenTwoPeopleAreNetted` |
| 12 | Settle more than you owe, or in the wrong direction. | Rejected; partial settlements allowed. | `settleUpReducesDebtAndRejectsOverpayment` |
| 13 | Member leaves with money outstanding. | Rejected until fully settled. | `memberWithAnOpenBalanceCannotLeave` |
| 14 | Fewest payments to settle the group. | Optimal DP (NP-hard in general); greedy fallback above 16 people. | `DebtSimplifierTest` |
| 15 | "I never owed Dee, why pay her?" | Simplified plans change counterparties; keep pairwise view and make simplification opt-in per group. | `pairwiseDebts` vs `suggestedSettlements` |
| 16 | Many members add expenses at once. | Per-group lock; exact under 1,000 concurrent writes. | `concurrentExpensesKeepBalancesExact` |
| 17 | My total across all groups. | Sum of per-group net balances. | `overallBalanceSumsEveryGroup` |
| 18 | Balances table got corrupted. | Rebuild by replaying the ledger; `verifyLedger` compares. | `verifyLedger` |
| 19 | Notification service is down. | Listener failures are isolated; production uses an outbox and retries. | `listenersSeeEachNewEntryExactlyOnce` |
| 20 | Two people paid one bill. | Extension: store payers with amounts; first compute each person's owed share exactly, then spread each debtor's share over payers in proportion to what they paid (same `allocate`). | Extension |
| 21 | Multi-currency trip. | Store currency and FX rate on each expense; convert into the group currency at expense time, or keep balances per currency and convert only when settling. | Extension |
| 22 | Monthly rent added automatically. | Scheduler with deterministic idempotency key `group:template:2026-03`, so a re-run never doubles the rent. | Extension |
| 23 | Backdated expense. | Separate `expenseDate` (business date) from `createdAt` (ledger order). | Extension |

## 15. Scaling to Production

**API**

```
POST /groups/{groupId}/expenses        Idempotency-Key: <uuid>   {description, paidBy, amount, splitType, participants}
DELETE /groups/{groupId}/expenses/{id}                             -> reversal entry
POST /groups/{groupId}/settlements     Idempotency-Key: <uuid>   {from, to, amount}
GET  /groups/{groupId}/balances                                    -> pairwise and net
GET  /groups/{groupId}/settlement-plan                             -> simplified payments
GET  /users/{userId}/balance                                       -> across groups
```

**Schema**

```sql
CREATE TABLE ledger_entry (
    id              BIGINT PRIMARY KEY,
    group_id        BIGINT NOT NULL,
    kind            VARCHAR NOT NULL,          -- EXPENSE | SETTLEMENT | REVERSAL
    paid_by         BIGINT NOT NULL,
    amount_cents    BIGINT NOT NULL,
    reversal_of     BIGINT UNIQUE,             -- one reversal per entry
    idempotency_key VARCHAR,
    created_at      TIMESTAMPTZ NOT NULL,
    UNIQUE (group_id, idempotency_key)
);
CREATE TABLE entry_split (entry_id BIGINT, user_id BIGINT, amount_cents BIGINT, PRIMARY KEY (entry_id, user_id));
CREATE TABLE balance (group_id BIGINT, debtor BIGINT, creditor BIGINT, amount_cents BIGINT,
                      PRIMARY KEY (group_id, debtor, creditor));
```

- Insert the entry, its splits and the balance updates in **one transaction**; serialise per group with `SELECT ... FROM groups WHERE id = ? FOR UPDATE` (the database version of the group lock) or an optimistic `version` column.
- Shard by `group_id`. A user's overall balance spans shards, so maintain it as an asynchronous read model fed by ledger events (CQRS).
- Outbox table plus Kafka for notifications and the activity feed.
- Periodic job replays ledgers and compares them with the balance table.

## 16. Design Decisions and Trade-offs

No design is best in every setting. Each row records what this solution chose, what else was considered, why the choice fits these requirements, and what it costs or when the alternative wins.

### Money and splitting

| Decision | Chosen | Alternatives | Why | Cost / when the alternative wins |
|---|---|---|---|---|
| Money representation | `long` cents | `BigDecimal`; `double` | Exact, fast, simple equality and hashing; overflow-checked | Multi-currency needs a currency field and per-currency minor units (JPY has 0 decimals, BHD has 3) |
| Rounding leftovers | Largest remainder, ties to the earliest participant (sorted by user id) | Round each share; leftover to the payer; random | Shares always add up; deterministic and explainable | The same person can absorb the extra cent repeatedly; rotate the tie-break if fairness over time matters |
| Percent splits | Must total exactly 100 | Normalise whatever total is given | Catches typos like 30/30/30 | Stricter UX |
| Split types | Strategy + template method + registry | `switch` on `SplitType` | New types without touching existing code; invariant checked once | More classes than four cases strictly need |

### Ledger and balances

| Decision | Chosen | Alternatives | Why | Cost / when the alternative wins |
|---|---|---|---|---|
| Delete and edit | Append a `REVERSAL` entry (edit = reversal + new expense) | Update or delete rows | Audit trail, undo, replayable history | The ledger grows; views must hide reversed pairs |
| Balance storage | Pairwise sheet updated incrementally with netting, rebuildable by replay | Recompute from the ledger on every read; net balance per user only | O(1) reads and an exact "who owes whom" view | Two representations to keep consistent (checked by `verifyLedger`) |
| Pairwise vs net | Pairwise stored, net derived | Net per user only | Users need "you owe Bilal 20", not just "you owe 20" | O(n²) pairs per group in the worst case |
| Idempotency | Per-group key index storing the request | Database unique key only | Retries return the original; conflicting reuse is detected | Request fingerprints must be stored (with a TTL in production) |
| Settle-up overpayment | Rejected | Allowed, creating a reverse debt | Prevents accidental credit from typos | User must enter the exact amount or less |
| Leaving a group | Only when settled | Allowed with an open balance | No orphaned debts | Users must settle first |

### Algorithms

| Decision | Chosen | Alternatives | Why | Cost / when the alternative wins |
|---|---|---|---|---|
| Debt simplification | Bitmask DP (optimal) up to 16 people, greedy above | Always greedy; integer programming | Minimum number of payments for real-world group sizes | O(2^n · n) time and memory; greedy can need more payments |
| Who pays whom after simplifying | Minimise payment count, even between people who never shared an expense | Only net existing pairs | Fewer transfers | Surprising to users; real apps make simplification an opt-in group setting |

### Concurrency

| Decision | Chosen | Alternatives | Why | Cost / when the alternative wins |
|---|---|---|---|---|
| Locking | `ReentrantLock` per group | Global lock; lock per pair; optimistic versioning | Matches the consistency boundary (group sum = 0); groups never contend | A very busy group is serialised; fine because people add expenses slowly |
| Idempotency check | Inside the group lock | `ConcurrentHashMap.computeIfAbsent` | Avoids taking the group lock inside a map callback (deadlock risk) | Lookups wait for the group lock |
| Cross-group views | Each group read under its own lock | Global snapshot | No global lock | `overallBalance` is consistent per group, not across all groups at one instant |

## 17. Interview Q&A

Follow-up questions an interviewer typically asks once the design is on the board. Try answering before reading the answer.

### Money

#### Q1. Why `long` cents and not `BigDecimal` or `double`?

`double` cannot represent 0.10 exactly, so sums drift. `BigDecimal` is exact but slower and has equality traps (`2.0` vs `2.00`). Cents in a `long` are exact, fast and compare simply; overflow is checked. For multiple currencies, store the currency and its minor-unit scale with the amount.

#### Q2. How do you split 100.00 among three people?

Largest remainder: each share is `floor(total × weight / Σweights)` in cents, then the leftover cents go to the shares with the largest remainders, ties to the earliest participant. 100.00 becomes 33.34, 33.33 and 33.33, and the shares always sum to the total.

#### Q3. Why sort participants by user id before allocating?

Determinism: the same expense produces the same cents whatever order the client sent participants in. Idempotent retries, replay and tests stay stable.

### Ledger

#### Q4. Why is delete implemented as a reversal entry?

Deleting a row rewrites history: balances can no longer be explained or rebuilt, and concurrent readers may see half-applied changes. A reversal is a new entry with the opposite effect, so the ledger stays append-only, auditable and replayable. Reversing a reversal is rejected.

#### Q5. How is an edit done?

Reverse the old expense and add the corrected one, each with its own idempotency key. The history shows exactly what changed and when.

#### Q6. What is netting and why do it?

If Bilal owes Asha 30 and later Asha owes Bilal 50, store only "Asha owes Bilal 20". Each pair has at most one non-zero direction, which keeps the sheet small and the "who owes whom" view honest.

#### Q7. How do you know the balances are right?

Two invariants: every expense's splits sum to its total, and every group's net balances sum to zero. `verifyLedger` replays the ledger into a fresh sheet and compares it with the live one; the concurrency test runs it after 1,000 parallel expenses.

### Simplification

#### Q8. Show me a case where greedy simplification is not optimal.

Balances A +10, B +9, C +8, D −17, E −10. Greedy pairs the largest creditor with the largest debtor and needs 4 payments. Optimal finds two zero-sum groups, {A, E} and {B, C, D}, and needs 3: E pays A 10, D pays B 9 and C 8.

#### Q9. Why is optimal simplification hard, and how does the DP work?

A zero-sum group of size s needs s−1 payments, so the minimum is `n − (maximum number of disjoint zero-sum groups)`. Finding that maximum generalises subset sum, so it is NP-hard. For n ≤ 16, `dp[mask]` stores the largest number of zero-sum prefixes over orderings of the people in `mask`, in O(2^n · n). The best ordering is rebuilt and cut at zero-sum boundaries, and each segment is settled greedily.

#### Q10. Simplification makes me pay someone I never shared an expense with. Is that acceptable?

Mathematically it is equivalent, but it can confuse people. That is why real apps make "simplify debts" a group setting. The service always offers the raw pairwise debts as well.

### Concurrency and scale

#### Q11. Why a lock per group, not a global lock or a lock per pair?

One expense changes several pairs at once and the group must still sum to zero, so the group is the consistency boundary (the aggregate, in DDD terms). A global lock serialises unrelated groups; locks per pair would need multi-lock ordering for every expense.

#### Q12. Two retries of the same request arrive at the same time. What happens?

The idempotency check runs inside the group lock, so the second finds the first one's entry and returns it. If the payload differs, it fails with "different request".

#### Q13. How do you compute one user's balance across 200 groups at scale?

Groups are sharded by group id, so a user's groups live on many shards. Maintain a per-user balance read model, updated asynchronously from ledger events (CQRS); the authoritative numbers stay per group.

#### Q14. How would you support multiple currencies?

Store the currency per expense, keep balances per (pair, currency), and never add different currencies. Settle-up can convert at a stated rate recorded on the settlement entry for audit.

### Extensions and testing

#### Q15. How would you add recurring expenses (monthly rent)?

A scheduler creates the expense each period with a deterministic idempotency key such as `rent-<groupId>-2026-06`, so a re-run or retry cannot create it twice.

#### Q16. Two people add the same dinner. Can you deduplicate it?

Not automatically: different idempotency keys mean different requests. Detect likely duplicates (same payer, amount and day) and warn; users delete one by reversal.

#### Q17. How did you test the algorithms?

Known examples (the 4-versus-3 case) plus 300 random groups: every plan must settle all balances to zero, and the optimal plan must never be longer than greedy.

## 18. Complexity

| Operation | Time |
|---|---|
| Add expense (p participants) | O(p log p) sort + O(p) balance updates |
| Net balances | O(pairs) |
| Greedy simplification | O(k log k) |
| Optimal simplification | O(2^k · k) time, O(2^k) memory (k ≤ 16 by default) |
| Replay ledger | O(entries × participants) |

## 19. Interview Plan (60-90 min)

| Minutes | Focus |
|---|---|
| 0-5 | Clarify split types, rounding, editing, simplification. |
| 5-12 | Requirements, use cases. |
| 12-25 | Entities: User, Group, Expense, Split, BalanceSheet; class diagram. |
| 25-45 | Code: `Money.allocate`, split strategies (template method), `addExpense`, netting. |
| 45-60 | Ledger and idempotency: reversal-based delete, settle up, invariants. |
| 60-75 | Debt simplification: greedy, counter-example, NP-hardness, bitmask DP. |
| 75-90 | Concurrency and production schema; multi-payer and multi-currency. |

## 20. Project Structure and How to Run

```
splitwise-expense-sharing-system/
├── src/main/java/com/lld/splitwise/
│   ├── SplitwiseDemo.java
│   ├── model/     Money, User, Group, Expense, ExpenseKind, ExpenseRequest, Split, SplitInput, SplitType, Transaction
│   ├── split/     SplitStrategy, AbstractSplitStrategy, Equal/Exact/Percent/ShareSplitStrategy, SplitStrategyRegistry, InvalidSplitException
│   ├── balance/   BalanceSheet
│   ├── simplify/  DebtSimplifier, GreedyDebtSimplifier, OptimalDebtSimplifier
│   └── service/   SplitwiseService, GroupLedger, ExpenseListener
└── src/test/java/com/lld/splitwise/
    ├── MoneyAndSplitTest.java
    ├── DebtSimplifierTest.java
    └── SplitwiseServiceTest.java
```

```bash
mvn -pl splitwise-expense-sharing-system test
mvn -q -pl splitwise-expense-sharing-system compile exec:java
```
