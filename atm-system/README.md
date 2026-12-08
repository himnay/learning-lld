# ATM System

> Design the software of a cash machine and its conversation with banks: card and PIN, withdrawals, deposits, transfers, PIN change, and everything that can go wrong in between.

An ATM looks like a simple menu, but it is a distributed system with physical side effects. Cash that left the machine cannot be "rolled back", the network can lose any message in either direction, and a card can be used at two machines at once. The design hinges on four ideas: a **State pattern** that makes illegal button presses impossible, a **hold-then-complete** protocol with the bank, **reversals and store-and-forward advices** keyed by transaction id so every message is applied exactly once, and a **dynamic-programming note planner** that never refuses an amount the cassettes can actually pay.

---

## Table of Contents

1. [Problem Statement](#1-problem-statement)
2. [Clarifying Questions](#2-clarifying-questions)
3. [Requirements](#3-requirements)
4. [Use Case Diagram](#4-use-case-diagram)
5. [Core Entities](#5-core-entities)
6. [Class Diagram](#6-class-diagram)
7. [Sequence Diagram: Withdrawal](#7-sequence-diagram-withdrawal)
8. [Sequence Diagram: Lost Messages](#8-sequence-diagram-lost-messages)
9. [State Machine Diagrams](#9-state-machine-diagrams)
10. [Activity Diagram: Withdrawal Checks](#10-activity-diagram-withdrawal-checks)
11. [Cash, Money Messages and PINs in Detail](#11-cash-money-messages-and-pins-in-detail)
12. [Design Patterns, Principles and Best Practices](#12-design-patterns-principles-and-best-practices)
13. [Concurrency and Thread Safety](#13-concurrency-and-thread-safety)
14. [Edge Cases and Cross-Questions](#14-edge-cases-and-cross-questions)
15. [Scaling to Production](#15-scaling-to-production)
16. [Design Decisions and Trade-offs](#16-design-decisions-and-trade-offs)
17. [Interview Q&A](#17-interview-qa)
    - [Q1. Why the State pattern for an ATM?](#q1-why-the-state-pattern-for-an-atm)
    - [Q2. How does a new service, say bill payment, fit in?](#q2-how-does-a-new-service-say-bill-payment-fit-in)
    - [Q3. Why return the card before the cash?](#q3-why-return-the-card-before-the-cash)
    - [Q4. Why not just use greedy for choosing notes?](#q4-why-not-just-use-greedy-for-choosing-notes)
    - [Q5. What does the DP cost, and what does it optimise?](#q5-what-does-the-dp-cost-and-what-does-it-optimise)
    - [Q6. What happens on a jam?](#q6-what-happens-on-a-jam)
    - [Q7. Where does retracted cash go, and why not back into the cassette?](#q7-where-does-retracted-cash-go-and-why-not-back-into-the-cassette)
    - [Q8. Why hold first and charge later?](#q8-why-hold-first-and-charge-later)
    - [Q9. The authorisation got no answer. What does the ATM do?](#q9-the-authorisation-got-no-answer-what-does-the-atm-do)
    - [Q10. How is each message applied exactly once?](#q10-how-is-each-message-applied-exactly-once)
    - [Q11. What is store-and-forward and why is the completion an advice?](#q11-what-is-store-and-forward-and-why-is-the-completion-an-advice)
    - [Q12. What if the ATM loses power with cash in the tray?](#q12-what-if-the-atm-loses-power-with-cash-in-the-tray)
    - [Q13. Can a taken withdrawal be reversed?](#q13-can-a-taken-withdrawal-be-reversed)
    - [Q14. A cloned card is used at ten ATMs at the same instant. Can it exceed the daily limit?](#q14-a-cloned-card-is-used-at-ten-atms-at-the-same-instant-can-it-exceed-the-daily-limit)
    - [Q15. Two cards withdraw from one joint account at the same moment?](#q15-two-cards-withdraw-from-one-joint-account-at-the-same-moment)
    - [Q16. How do you avoid deadlock in transfers?](#q16-how-do-you-avoid-deadlock-in-transfers)
    - [Q17. Why is one lock enough inside the ATM?](#q17-why-is-one-lock-enough-inside-the-atm)
    - [Q18. How are PINs protected?](#q18-how-are-pins-protected)
    - [Q19. What stops someone guessing PINs on many machines?](#q19-what-stops-someone-guessing-pins-on-many-machines)
    - [Q20. How would you add cardless withdrawal or cheque deposits?](#q20-how-would-you-add-cardless-withdrawal-or-cheque-deposits)
18. [Complexity](#18-complexity)
19. [Interview Plan (60-90 min)](#19-interview-plan-60-90-min)
20. [Project Structure and How to Run](#20-project-structure-and-how-to-run)

---

## 1. Problem Statement

A customer inserts a card, enters a PIN and chooses a service: cash withdrawal, cash deposit, balance, mini statement, transfer between their own accounts or PIN change. The ATM belongs to one bank but serves cards of every bank on the network, routing each request to the card's bank (the issuer). The issuer owns accounts, PIN checks, daily limits and fraud blocks. The ATM owns the hardware: card reader, PIN pad, cash cassettes, deposit module, receipt printer and the electronic journal. The system must stay correct when messages are lost, hardware jams, customers walk away, or the same card is used at several ATMs simultaneously.

## 2. Clarifying Questions

| Question | Assumption |
|---|---|
| One customer at a time per ATM? | Yes. The bank serves thousands of ATMs concurrently. |
| Who verifies the PIN and counts wrong tries? | The card's bank, so tries add up across ATMs. Third wrong PIN blocks the card; the ATM keeps it. |
| When is the account charged for a withdrawal? | The bank holds the amount on approval and charges what was actually paid out once the cash is taken. |
| Which notes? | Whatever the cassettes hold (here 50s and 20s). Amounts must be payable from the notes loaded, at most 40 notes. |
| Limits? | 500.00 per withdrawal at this ATM; 500.00 per card per day at the bank (in the bank's time zone). |
| Other banks' cards? | Served, with a 2.50 fee shown before the customer confirms. |
| Deposits? | Cash only, validated note by note, held in escrow until the customer confirms the count. |
| Network failure? | Any request may get no answer. Money-changing requests are then reversed; reports of things that already happened are queued and resent. |
| Out of scope | Cheque deposits, cardless (QR/OTP) withdrawals, currency exchange, bill payments. Discussed in the Q&A. |

## 3. Requirements

**Functional**
- Insert card (Luhn and expiry checked locally), enter PIN (checked by the issuer), choose an account the card may use.
- Withdraw: check the amount is payable with the notes loaded (suggest the nearest payable amounts if not), disclose fees, hold, return the card, pay out, complete.
- Deposit: count notes, hand back counterfeit or unknown ones, confirm, credit.
- Balance, mini statement, transfer between own accounts, PIN change with strength rules.
- Timeouts: idle session ends and returns the card; card not taken is kept; cash not taken is retracted.
- Operator maintenance between customers: refill cassettes, empty the deposit bin, collect kept cards, clear faults.

**Non-functional**
- Nobody pays for cash they did not get; no cash leaves without the account being charged.
- Every money message is applied exactly once, whatever the network does.
- A card's daily limit and an account's balance hold even under simultaneous use at many ATMs.
- PINs are never stored or logged in clear; card numbers are masked in journals and receipts.
- Every note is accounted for: in a cassette, taken by a customer, or in the purge bin.

## 4. Use Case Diagram

```mermaid
flowchart LR
    customer(["Customer"])
    operator(["Operator"])
    timer(["ATM timer"])
    bank(["Card's bank (issuer)"])
    subgraph atm ["ATM System"]
        signIn(["Insert card, enter PIN"])
        withdraw(["Withdraw cash"])
        deposit(["Deposit cash"])
        info(["Balance, mini statement"])
        transfer(["Transfer between own accounts"])
        pin(["Change PIN"])
        finish(["Take card, take cash, cancel"])
        timeouts(["Session, card and cash timeouts; resend advices"])
        service(["Refill, empty deposits, collect cards, clear faults"])
    end
    customer --> signIn
    customer --> withdraw
    customer --> deposit
    customer --> info
    customer --> transfer
    customer --> pin
    customer --> finish
    timer --> timeouts
    operator --> service
    signIn --> bank
    withdraw --> bank
    deposit --> bank
    transfer --> bank
    pin --> bank
```

## 5. Core Entities

| Entity | Responsibility |
|---|---|
| `Atm` | Context of the State pattern: buttons, slots, timer, operator actions; one lock for the machine. |
| `AtmState` (sealed) | `Idle`, `AwaitingPin`, `Menu`, `DepositEscrow`, `CardEjected`, `CashPresented`, `Maintenance`. Each handles only its own events. |
| `Session`, `PendingWithdrawal` | Card, allowed accounts, last activity; an approved withdrawal waiting for its cash to be taken. |
| `AdviceQueue` | Store-and-forward of completions, reversals and deposit credits, resent in order until the bank answers. |
| `Journal` | Append-only electronic journal for disputes and reconciliation. |
| `CashDispenser` | Cassettes, note planning through a strategy, jams, retraction, counters. |
| `DispenseStrategy` | `GreedyStrategy` (baseline), `MinCostStrategy` (DP: `fewestNotes`, `evenWear`). |
| `DepositModule`, `ReceiptPrinter` | Note validation, escrow capacity and bin; paper. |
| `HostGateway` | The ATM-bank protocol: PIN check, balance, statement, authorise, complete, reverse, deposit, transfer, PIN change. |
| `BankNetwork` | Switch: routes each message to the card's bank by BIN (first six digits). |
| `FaultyHostGateway` | Decorator that loses requests or replies, for demos and tests. |
| `Bank` | Issuer: accounts, cards, PIN tries, daily limits, holds, transactions by id. |
| `Account`, `CardRecord`, `Transaction` | Balance and holds; PIN hash, tries, status, daily usage; one money message and its state. |
| `PinHasher`, `PinPolicy`, `Luhn` | Salted PBKDF2 with constant-time compare; PIN strength rules; card number check digit. |

## 6. Class Diagram

```mermaid
classDiagram
    direction LR
    class Atm {
        -AtmState state
        -ReentrantLock lock
        +insertCard(card) Screen
        +enterPin(pin) Screen
        +withdraw(account, amount, acceptedFee) Screen
        +depositNotes(account, notes) Screen
        +takeCard() Screen
        +takeCash() Screen
        +tick() Optional~Screen~
    }
    class AtmState {
        <<sealed interface>>
        +insertCard(atm, card) Transition
        +withdraw(atm, ...) Transition
        +timeout(atm, now) Optional~Transition~
    }
    class Idle
    class AwaitingPin
    class Menu
    class DepositEscrow
    class CardEjected
    class CashPresented
    class Maintenance
    class AdviceQueue {
        +submit(advice, host) boolean
        +flush(host)
    }
    class CashDispenser {
        +plan(amount) Optional~Map~
        +nearestPayable(amount, max) List
        +dispense(plan) Map
        +retract(notes)
    }
    class DispenseStrategy {
        <<interface>>
        +plan(amount, loaded, maxNotes) Optional~Map~
    }
    class HostGateway {
        <<interface>>
        +verifyPin(card, pin) PinCheck
        +authorizeWithdrawal(txnId, card, account, amount, fee)
        +completeWithdrawal(txnId, card, paid)
        +reverse(txnId, card)
        +deposit(txnId, card, account, amount)
        +transfer(txnId, card, from, to, amount)
    }
    class BankNetwork
    class FaultyHostGateway
    class Bank {
        -Map transactions
        +openAccount(type, opening) Account
        +issueCard(pin, expiry, accounts) CardData
    }
    Atm --> AtmState
    AtmState <|.. Idle
    AtmState <|.. AwaitingPin
    AtmState <|.. Menu
    AtmState <|.. DepositEscrow
    AtmState <|.. CardEjected
    AtmState <|.. CashPresented
    AtmState <|.. Maintenance
    Atm --> AdviceQueue
    Atm --> CashDispenser
    Atm --> HostGateway
    CashDispenser --> DispenseStrategy
    DispenseStrategy <|.. GreedyStrategy
    DispenseStrategy <|.. MinCostStrategy
    HostGateway <|.. BankNetwork
    HostGateway <|.. FaultyHostGateway
    HostGateway <|.. Bank
    BankNetwork --> Bank : routes by BIN
    FaultyHostGateway --> HostGateway : decorates
```

## 7. Sequence Diagram: Withdrawal

```mermaid
sequenceDiagram
    participant C as Customer
    participant A as Atm
    participant N as BankNetwork
    participant B as Card's bank
    participant D as CashDispenser
    C->>A: insertCard, enterPin
    A->>N: verifyPin(card, pin)
    N->>B: route by BIN
    B-->>A: OK, accounts
    C->>A: withdraw(checking, 100)
    A->>D: plan(100) -> 2 x 50
    A->>B: authorizeWithdrawal(ATM-7-000001, 100, fee 0)
    Note over B: card lock: daily limit, then account lock: available >= 100, hold 100
    B-->>A: approved
    A-->>C: Please take your card
    C->>A: takeCard
    A->>D: dispense(2 x 50)
    A-->>C: Please take your cash
    C->>A: takeCash
    A->>B: advice completeWithdrawal(ATM-7-000001, paid 100)
    Note over B: release hold, debit 100
    A-->>C: Thank you (receipt)
```

## 8. Sequence Diagram: Lost Messages

```mermaid
sequenceDiagram
    participant A as Atm
    participant Q as AdviceQueue
    participant N as Network
    participant B as Bank
    A->>N: authorizeWithdrawal(T2, 100)
    N->>B: delivered
    B->>B: hold 100
    B--xA: reply lost
    Note over A: cannot know if the hold exists
    A->>Q: Reversal(T2)
    Q->>B: reverse(T2)
    B->>B: hold released
    A-->>A: "You have not been charged"
    Note over A,B: if the request had been lost instead, reverse(T2) stores a tombstone and a late T2 is refused
    A->>Q: Completion(T3, 100) after cash taken
    Q-xN: network down: stays queued
    Note over Q: timer resends every tick, oldest first
    Q->>B: completeWithdrawal(T3, 100)
    B->>B: applied once (a resend finds T3 COMPLETED)
```

## 9. State Machine Diagrams

**ATM** (`AtmState`; each state accepts only the events shown, everything else is refused):

```mermaid
stateDiagram-v2
    [*] --> Idle
    Idle --> AwaitingPin : card inserted (Luhn and expiry OK)
    Idle --> CardEjected : unreadable or expired card
    Idle --> Maintenance : operator
    Maintenance --> Idle : operator done
    AwaitingPin --> AwaitingPin : wrong PIN (tries left)
    AwaitingPin --> Menu : PIN accepted
    AwaitingPin --> Idle : tries exhausted, card kept
    AwaitingPin --> CardEjected : cancel, timeout, bank unreachable
    Menu --> Menu : balance, statement, transfer, PIN change, declined, no answer
    Menu --> DepositEscrow : notes counted
    DepositEscrow --> Menu : confirm (credit advice) or cancel (notes back)
    DepositEscrow --> CardEjected : timeout (notes back)
    Menu --> CardEjected : withdrawal approved (pending), cancel, timeout
    Menu --> Idle : bank says keep the card
    CardEjected --> CashPresented : card taken, notes paid out
    CardEjected --> Idle : card taken (no withdrawal) or nothing paid out (reversal)
    CardEjected --> Idle : 30 s, card kept (reversal if pending)
    CashPresented --> Idle : cash taken (completion advice)
    CashPresented --> Idle : 30 s, cash retracted (reversal)
```

**A money message at the bank** (`TransactionState`, keyed by transaction id):

```mermaid
stateDiagram-v2
    [*] --> PENDING : first copy arrives (under the card's lock)
    [*] --> REVERSED : reversal arrives first (tombstone)
    PENDING --> HELD : withdrawal approved
    PENDING --> COMPLETED : deposit, transfer, PIN change applied
    PENDING --> DECLINED : limit, funds, wrong PIN, blocked card
    HELD --> COMPLETED : completion advice (charges what was paid out)
    HELD --> REVERSED : reversal (no answer, card kept, cash retracted, jam)
    COMPLETED --> REVERSED : reversal of a transfer or PIN change only
```

**Card at the bank:**

```mermaid
stateDiagram-v2
    [*] --> ACTIVE : issued
    ACTIVE --> ACTIVE : wrong PIN (tries 1, 2) / right PIN resets tries
    ACTIVE --> BLOCKED : third wrong PIN, or reported stolen
    BLOCKED --> [*] : any ATM that sees it keeps it
```

## 10. Activity Diagram: Withdrawal Checks

```mermaid
flowchart TD
    start(["withdraw(account, amount, acceptedFee)"]) --> mine{"Account allowed for this card?"}
    mine -- no --> refuse(["Choose one of your accounts"])
    mine -- yes --> hw{"Dispenser healthy and loaded?"}
    hw -- no --> nohw(["Cash withdrawal is not available"])
    hw -- yes --> whole{"Whole amount, at most 500.00?"}
    whole -- no --> badAmount(["Enter whole notes / at most 500.00"])
    whole -- yes --> plan{"DP plan within the notes loaded and 40 notes?"}
    plan -- no --> suggest(["Cannot pay; try nearest lower and higher amounts"])
    plan -- yes --> fee{"Other bank's card and fee not yet confirmed?"}
    fee -- yes --> disclose(["Show fee, ask to confirm"])
    fee -- no --> auth["authorizeWithdrawal(new txn id)"]
    auth --> answer{"Bank answer"}
    answer -- "no answer" --> reverse(["Queue reversal; not charged"])
    answer -- declined --> declined(["Show reason, stay in menu"])
    answer -- "keep card" --> keep(["Retain card"])
    answer -- approved --> eject(["Return card; pay out when it is taken"])
```

## 11. Cash, Money Messages and PINs in Detail

**Choosing notes (bounded change-making).** Greedy (largest note first) is optimal for full cassettes of a canonical set such as 100/50/20/10, but breaks as soon as a cassette runs low: with one 50 and three 20s left, greedy takes the 50 and is stuck at 10, while 3 x 20 pays 60. `MinCostStrategy` runs a DP over amounts in steps of the denominations' greatest common divisor: one layer per denomination, trying 0..n notes from that cassette, keeping the cheapest way to reach every amount, and reconstructing the plan backwards. With amounts up to 500 in steps of 10 that is a few thousand operations. The cost function is a strategy too: `fewestNotes` (one per note: faster to count, fits the presenter) or `evenWear` (notes from emptier cassettes cost more, so cassettes run down evenly and the machine can keep paying most amounts until the next refill), falling back to fewest notes if even wear would exceed 40 notes. When an amount cannot be paid, the dispenser searches the nearest lower and higher payable amounts.

**Hold, then complete.** Approval only holds the money (available drops, the ledger does not). The card goes back first, then the cash comes out, and only when the customer takes it does the ATM send a completion with the amount actually paid. A jam that pays 40 of 80 completes for 40; a jam before the first note, a card left in the slot, or cash left in the tray each send a reversal. The fee is held with the amount and charged only if some cash was paid out.

**Exactly once, whatever the network does.** Every money message carries a transaction id unique to the ATM (its id plus a sequence, like the trace numbers in ISO 8583). The bank records the id under the card's lock before acting:

| Situation | What happens |
|---|---|
| Duplicate of a succeeded request | Answered as success, nothing applied again |
| Duplicate of a declined request | Declined again with the same reason |
| Same id, different request | Refused as an error |
| Reversal of a held withdrawal | Hold released, daily allowance given back |
| Reversal of a completed transfer or PIN change | Undone (money moved back, old PIN hash restored) |
| Reversal of an id never seen | Tombstone stored; the late request is refused ("was cancelled") |
| Reversal of a completed withdrawal or deposit | Refused: cash taken or notes deposited cannot be undone by a message |

Requests the customer waits for (PIN check, authorisation, transfer, PIN change) are synchronous; if no answer comes, a money-changing request is reversed because the ATM cannot know whether it was applied. Reports of facts that already happened (cash taken, cash retracted, notes deposited) are **advices**: queued in `AdviceQueue` and resent in order on every timer tick until the bank answers. An advice the bank refuses (a programming or data error) is set aside for reconciliation instead of blocking the queue behind it.

**Data flow of one withdrawal** (where each piece of information lives):

```mermaid
flowchart LR
    reader["Card reader: number, expiry"] --> atm["ATM state machine"]
    pad["PIN pad: PIN (never stored)"] --> atm
    atm -- "PIN check, authorise (txn id)" --> network["Network: route by BIN"]
    network --> bank[("Issuer: cards, accounts, holds, transactions by id")]
    atm -- "plan" --> cassettes[("Cassettes and counters")]
    cassettes -- "notes paid, retracted" --> atm
    atm -- "completion / reversal advices" --> queue[("Advice queue")]
    queue --> network
    atm --> journal[("Journal: masked card, txn ids, notes")]
    atm --> receipt["Receipt: masked card, amount, fee, txn id"]
```

**PIN security.** The bank stores a salted PBKDF2 hash per card and compares in constant time (`MessageDigest.isEqual`). A 4-digit PIN has only 10,000 values, so the hash slows down someone who stole the database but cannot stop them; what protects a PIN is the online limit of three tries, counted by the bank across every ATM. Real systems go further: the encrypting PIN pad turns the PIN into an encrypted PIN block, hardware security modules translate it between keys along the way, and the issuer verifies it inside its own HSM. The journal and receipts never contain the PIN or the full card number.

**Deposits.** The validator accepts genuine notes of known denominations and hands back the rest. Accepted notes wait in escrow while the customer checks the count; cancel returns them. On confirmation the notes go into the bin first and the credit is sent as an advice: the cash is already in the machine, so the bank must credit it even if the card was blocked a second later or the network is down right now.

## 12. Design Patterns, Principles and Best Practices

### Design patterns

| Pattern | Where | Why it fits here |
|---|---|---|
| **State** | `AtmState` and its seven records; `Atm` is the context | An ATM is a textbook state machine. Each state implements only its events; defaults refuse the rest, so "withdraw before PIN" or "take cash twice" cannot happen. |
| **Strategy** | `DispenseStrategy` (`GreedyStrategy`, `MinCostStrategy.fewestNotes/evenWear`) and `MinCostStrategy.NoteCost` | Banks tune payouts (fewest notes, even wear, keep small notes for small amounts); the dispenser does not change. |
| **Decorator** | `FaultyHostGateway` wraps any `HostGateway` | Adds failure simulation without touching the network or the bank. |
| **Gateway / adapter** | `HostGateway`, implemented by `BankNetwork` and `Bank` | The ATM speaks one protocol; real ISO 8583 over a switch plugs in behind it. |
| **Store-and-forward (outbox)** | `AdviceQueue` | Facts that already happened reach the bank eventually, in order, despite outages. |
| **Idempotent receiver** | `Bank.claim` keyed by transaction id; tombstones for reversals | Resends and late messages are harmless. |
| **Compensating action** | Reversals of holds, transfers and PIN changes | No distributed transaction across ATM and bank; undo instead. |
| **Escrow** | `DepositEscrow` | Notes are only committed after the customer confirms the count. |
| **Value object** | `Money`, `CardData`, `Balance`, `PinCheck`, `Screen`, `Transition`, states | Immutable, safe to share, easy to assert on. |
| **Facade** | `Atm` public methods | One small API for hardware, timer and operator. |

### Principles

| Principle | How it shows up | Why |
|---|---|---|
| **Single responsibility** | ATM controls hardware and flow; bank owns money and PINs; network routes; dispenser plans notes; queue delivers advices. | Each part is testable alone: 12 component tests, 12 bank tests, 25 ATM tests. |
| **Open/closed** | New service = a default method on `AtmState` plus an override in `Menu`; new payout rule = new `NoteCost`. | Existing states are untouched when the menu grows. |
| **Liskov substitution** | `Bank`, `BankNetwork` and `FaultyHostGateway` are interchangeable `HostGateway`s. | Tests swap in faults without code changes. |
| **Dependency inversion** | Clock, host, hardware and settings are injected. | Deterministic timeouts and failure scenarios in tests. |
| **Least privilege for data** | The ATM never sees PIN hashes; the journal and receipts only see masked numbers. | Limits the damage of a compromised machine or log. |
| **Fail safe** | Uncertain money requests are reversed; physical facts are reported, never undone. | When in doubt the customer is not charged, and cash never vanishes from the books. |

### Best practices

| Practice | Where | Why |
|---|---|---|
| Money in cents with exact arithmetic | `Money` | No rounding drift; overflow throws. |
| One transaction id per money message | `Atm.nextTxnId` | Enables exactly-once at the bank and matching in reconciliation. |
| Card before cash | `Menu.withdraw` -> `CardEjected` -> `CashPresented` | People forget the card once they hold the money. |
| Lock order: card, then accounts by id | `Bank` | Simultaneous use is serialised only where it conflicts; no deadlocks. |
| Constant-time comparison, salted slow hash | `PinHasher` | No timing leaks; rainbow tables useless. |
| Mask card numbers in `toString` | `CardData` | Accidental logging cannot leak the number. |
| Append-only journal and note counters | `Journal`, `CashDispenser` | Disputes and end-of-day balancing have evidence. |
| Deterministic, adversarial tests | `MutableClock`, `FaultyHostGateway`, latch-started virtual threads | Lost replies, outages, jams and races are shown, not assumed. |

## 13. Concurrency and Thread Safety

| Shared state | Protection | Guarantee |
|---|---|---|
| ATM state, session, hardware, advice queue | One `ReentrantLock` per ATM | Customer actions, the timer and the operator never interleave; "take cash" racing the cash timeout has exactly one outcome (tested over 20 races). |
| Card: PIN tries, status, daily usage | Card monitor at the bank | Tries add up across ATMs; the daily limit holds when one card is used at 10 ATMs at once (exactly 3 of 10 x 150 approved under a 500 limit). |
| Account balance and holds | Account monitor, taken after the card's | A joint account with 200.00 approves exactly 10 of 20 simultaneous 20.00 withdrawals from two cards. |
| Two accounts in a transfer | Monitors taken in account-id order | 400 opposite transfers between the same accounts complete without deadlock and keep the total. |
| Transaction ids | `ConcurrentHashMap.putIfAbsent`, inside the card lock | A reversal racing its own request: whoever registers the id first wins, and the other sees it. |

**Why one lock per ATM is enough.** An ATM serves one person; contention only exists between that person, the timer and an operator. Bank calls happen under the lock but are bounded by the network timeout, so a slow bank delays only this machine. The bank, by contrast, is shared by thousands of ATMs, so its locks are fine-grained (per card, per account).

## 14. Edge Cases and Cross-Questions

| # | Interviewer asks | Answer | Test |
|---|---|---|---|
| 1 | Happy path and when the account is charged? | Hold on approval, card first, charge on cash taken. | `aWithdrawalReturnsTheCardBeforeTheCashAndChargesTheAccountOnlyOnceTheCashIsTaken` |
| 2 | Wrong PINs at different ATMs? | Counted by the bank; third keeps the card. | `threeWrongPinsEvenSpreadOverTwoAtmsMakeTheAtmKeepTheCard`, `theBankCountsWrongPinsAcrossAtmsResetsTheCountOnSuccessAndBlocksTheCardOnTheThird` |
| 3 | Amount the notes cannot make? | Refused with the nearest payable amounts; whole notes only; per-withdrawal cap. | `amountsTheMachineCannotPayAreRefusedWithTheNearestAmountsItCan` |
| 4 | Greedy fails? | DP over bounded cassettes finds 3 x 20 for 60. | `greedyGivesUpWhenLargeNotesRunShortWhileDynamicProgrammingFindsAPayout` |
| 5 | Fewest notes vs even wear, presenter limit? | Cost functions; fallback when over 40 notes. | `theEvenWearPlanDrawsOnFullerCassettesUnlessThatWouldOverfillThePresenter`, `aPayoutNeverHasMoreNotesThanThePresenterHolds` |
| 6 | Insufficient funds, daily limit? | Declined by the bank; customer stays in the menu. | `declinesFromTheBankAreShownAndTheCustomerStaysSignedIn` |
| 7 | Other bank's card? | Fee disclosed, charged only after confirmation. | `aCardFromAnotherBankIsShownTheFeeFirstAndPaysItOnlyAfterConfirming` |
| 8 | Bank reply lost? Request lost? | Reversal; tombstone refuses the late request. | `aRequestWhoseReplyIsLostIsReversedSoNobodyPaysForCashTheyDidNotGet` |
| 9 | Network down after cash taken? | Completion queued, resent, applied once. | `advicesWaitWhileTheBankIsDownAndAreAppliedExactlyOnceWhenItIsBack` |
| 10 | Duplicate messages? | Applied once; reused id for another request refused. | `resentMessagesAreAppliedExactlyOnceAndAReusedIdForAnotherRequestIsRefused` |
| 11 | Jam halfway? | Pay what came out, charge only that, dispenser out of order. | `aJamPaysOutPartOfTheCashChargesOnlyThatAndStopsWithdrawalsUntilItIsCleared` |
| 12 | Jam before any note? | Reversal; not charged. | `aJamBeforeTheFirstNoteReversesTheWithdrawal` |
| 13 | Customer walks away from the cash? | Retracted after 30 s into the purge bin; reversal. | `cashLeftInTheTrayIsRetractedAfter30SecondsAndTheWithdrawalReversed` |
| 14 | Customer walks away from the card? | Kept after 30 s; pending cash never paid out. | `aCardLeftInTheSlotIsKeptAndItsApprovedWithdrawalIsNeverPaidOut` |
| 15 | Idle customer? | Session ends after 60 s without a key press. | `anIdleSessionTimesOutAndReturnsTheCardAndEveryKeyPressRestartsTheTimer` |
| 16 | Takes the cash exactly at the timeout? | One lock: either completed or retracted, never both. | `takingTheCashAtTheVeryMomentItTimesOutHasExactlyOneOutcome` |
| 17 | Counterfeit notes, cancel, timeout in escrow? | Handed back; nothing credited until confirmed. | `depositedNotesAreCountedIntoEscrowBadOnesHandedBackAndCreditedOnlyAfterConfirming` |
| 18 | Deposit while the bank is down? | Notes kept, credit advice delivered later, once. | `aDepositMadeWhileTheBankIsDownIsCreditedLaterExactlyOnce` |
| 19 | Card blocked right after a deposit? | Deposit still credited; nothing else allowed. | `notesDepositedBeforeACardWasBlockedAreStillCreditedButTheCardCanDoNothingElse` |
| 20 | Card reported stolen mid-session? | Next request answered "keep the card". | `aCardReportedStolenWhileItIsInTheMachineIsKeptAtTheNextRequest` |
| 21 | Transfer reply lost? | Reversed (money moved back). | `transfersMoveMoneyBetweenTheCustomersAccountsAndOneWhoseReplyIsLostIsReversed` |
| 22 | PIN change rules? | Old PIN required (counts as a try), easy PINs refused. | `changingThePinNeedsTheOldOneRefusesEasyPinsAndTheNewPinWorksNextTime` |
| 23 | Same card at many ATMs at once? | Daily limit exact under concurrency; resets at the bank's midnight. | `theDailyLimitHoldsEvenWhenOneCardIsUsedAtTenAtmsAtTheSameMoment` |
| 24 | Joint account, two cards, same moment? | Never overdrawn. | `aJointAccountIsNeverOverdrawnBySimultaneousWithdrawalsWithTwoCards` |
| 25 | Deadlock between opposite transfers? | Accounts locked in id order. | `oppositeTransfersBetweenTheSameTwoAccountsNeverDeadlockAndKeepTheTotal` |
| 26 | Can a taken withdrawal be reversed? | No; disputes go through the journal. | `cashThatWasTakenCannotBeReversedByAMessage` |
| 27 | Button pressed in the wrong state? | Refused by the state's defaults. | `actionsThatDoNotFitTheCurrentStepAreRefused` |
| 28 | Unreadable or expired card? | Returned without contacting the bank. | `unreadableAndExpiredCardsComeStraightBack` |
| 29 | Refill while a customer is there? | Only from idle; operator actions only in maintenance. | `maintenanceHappensBetweenCustomersRefillEmptyTheDepositBinAndCollectKeptCards` |
| 30 | End-of-day balancing? | Loaded = left + taken + retracted; taken = charged. | `everyNoteIsAccountedForAndWhatCustomersTookMatchesWhatTheBankCharged` |
| 31 | No cash, deposit bin full, no paper? | Menu shows only what works; no paper only drops receipts. | `theMenuOffersOnlyWhatTheHardwareCanServeAndNoPaperOnlyMeansNoReceipts` |
| 32 | What goes into logs? | Masked card, txn ids, notes; never the PIN. | `theJournalRecordsEveryStepButNeverAPinOrAFullCardNumber` |

## 15. Scaling to Production

**Message flow**

```
ATM --(TLS/MAC, ISO 8583 0200/0210)--> acquirer host --> card network switch --> issuer host --> core banking
     <-- 0420/0430 reversal advices and 0220 completion advices, stored and forwarded until acknowledged
```

**Shape**
- **ATM software** persists its state (session step, pending withdrawal, advice queue, sequence number) to local storage before each physical action, so a power cut mid-withdrawal can be resolved on restart: presenter sensors say whether cash was taken, and the queued advice is sent.
- **Acquirer host** (the ATM owner's bank) drives thousands of machines, routes by BIN to networks, applies surcharges and monitors cash levels to plan refills.
- **Issuer host** authorises against core banking with per-account locks or optimistic versions, enforces limits and fraud rules (velocity, geography: a card used in two cities ten minutes apart), and stores transaction ids for idempotency with a retention window.
- **HSMs** at both ends handle PIN blocks and keys; the ATM's PIN pad encrypts the PIN at the keypad.
- **Settlement and reconciliation** run daily: the ATM journal and counters, the acquirer's records and the issuer's postings must agree; mismatches become cases (often with CCTV and journal evidence).
- **Monitoring**: cassette levels, fault codes, dispense-retract ratios and outage alerts feed field service.

## 16. Design Decisions and Trade-offs

No design is best in every setting. Each row records what this solution chose, what else was considered, why the choice fits these requirements, and what it costs or when the alternative wins.

### Machine and flow

| Decision | Chosen | Alternatives | Why | Cost / when the alternative wins |
|---|---|---|---|---|
| Flow control | State pattern with immutable sealed records | Enum + switch in one class; flags | Illegal actions impossible; each state small; transitions explicit | More types; an enum switch is shorter for 3-4 states |
| Card before cash | Return card, then pay out | Cash first, then card | Far fewer forgotten cards | One more step; some markets keep cash-first |
| Concurrency in the ATM | One lock for the machine | Actor / single event loop; fine-grained locks | One user per machine, so contention is trivial; simple to reason about | Bank calls under the lock; an event loop scales better for many devices per process |
| Timeouts | `tick()` driven by the machine's timer | Scheduled futures per state | Deterministic, testable, no timer cancellation races | Up to one tick of delay |
| Dispensing | DP (bounded change-making) with pluggable cost | Greedy; precomputed tables | Never misses a payable amount; tunable | Slightly more CPU than greedy (negligible at ATM sizes) |
| Unpayable amount | Suggest nearest payable amounts | Just refuse | Customer gets a path forward | A small search per refusal |

### Bank protocol

| Decision | Chosen | Alternatives | Why | Cost / when the alternative wins |
|---|---|---|---|---|
| Charging | Hold on approval, complete with the amount paid | Debit on approval, refund on failure | Partial payouts and failures settle naturally; no refunds visible to the customer | Holds tie up available balance until completion arrives |
| Uncertain outcome | Reverse by transaction id | Query status then decide; retry the request | One rule for all requests; always safe for the customer | A reversal of a request that was never applied costs a message (and a tombstone) |
| Facts that happened | Store-and-forward advices, FIFO | Synchronous with retries while the customer waits | Customer is never stuck; ordering preserved | Brief window where the bank has a hold but not the charge |
| Refused advice | Set aside for reconciliation | Block the queue; drop silently | Other advices keep flowing; nothing lost | Needs an operations process |
| Idempotency | Bank keeps every transaction id | Time-limited cache | Exact; simple | Storage grows; production keeps ids for a retention window |
| Deadlock avoidance | Card lock, then accounts by id | Global lock; try-lock with backoff | Correct and parallel across cards | Must be followed by every code path |
| Transfer reversal overdraw | Allowed (system correction) | Refuse reversal if funds were spent | Books stay correct | Account may go negative briefly; collected like an overdraft |

### Security

| Decision | Chosen | Alternatives | Why | Cost / when the alternative wins |
|---|---|---|---|---|
| PIN storage | Salted PBKDF2, constant-time compare | Plain SHA-256; HSM PIN offset (IBM 3624) / PVV | No clear PINs, no timing leaks, no hardware needed here | A 4-digit PIN is brute-forceable offline; real issuers use HSMs |
| Wrong-PIN tries | Counted by the issuer, 3 then block | Counted per ATM session | Attackers cannot spread guesses over machines | A customer locked out must call the bank |
| PIN strength | Reject repeated and sequential digits | No rules; blacklist of top-100 PINs | Removes the most guessed PINs cheaply | Still allows birthdays; a blacklist catches more |
| Card number exposure | Masked in `toString`, journal, receipts | Tokenise everywhere | Simple and effective for logs | Full PCI scope still applies to the ATM |

## 17. Interview Q&A

Follow-up questions an interviewer typically asks once the design is on the board. Try answering before reading the answer.

### Design

#### Q1. Why the State pattern for an ATM?

Every button is legal in some states and meaningless in others: you cannot withdraw before the PIN, take cash twice, or insert a second card. With one class per state, each state implements only its events and the interface defaults refuse the rest, so illegal sequences are impossible by construction rather than guarded by flags. States here are immutable records, so a transition is a single assignment under the ATM's lock.

#### Q2. How does a new service, say bill payment, fit in?

Add a default method `payBill` to `AtmState` (refusing, like the others), override it in `Menu`, add a `Service` entry and a message to `HostGateway`. No existing state changes: the default methods keep the hierarchy open for extension.

#### Q3. Why return the card before the cash?

People leave with whatever they came for. If the cash comes first, cards get forgotten; if the card comes first, the cash is the reason to wait. Here the notes are only counted out once the card is taken, so a forgotten card means no cash was ever paid out and the hold is simply reversed.

### Cash

#### Q4. Why not just use greedy for choosing notes?

Greedy is optimal only for full cassettes of a canonical set. Cassettes run unevenly: with one 50 and three 20s, greedy cannot pay 60 although 3 x 20 works. A DP over amounts (bounded change-making) finds a combination whenever one exists, respecting how many notes each cassette holds and the 40-note presenter limit.

#### Q5. What does the DP cost, and what does it optimise?

Amounts are counted in steps of the denominations' GCD (10 for 50/20), so 500 is 50 steps; for each denomination and each reachable amount it tries 0..n notes. That is a few thousand operations. The cost function is pluggable: fewest notes, or even wear (notes from emptier cassettes cost more, so the machine keeps a mix and can pay more amounts until the next refill).

#### Q6. What happens on a jam?

The dispenser stops, reports the notes that came out and marks itself out of order. The customer gets what came out and is charged only that: the completion carries the paid amount, the rest of the hold is released. If nothing came out, the withdrawal is reversed. Withdrawals disappear from the menu until an engineer clears the fault; deposits and balances still work.

#### Q7. Where does retracted cash go, and why not back into the cassette?

Into a separate purge bin. The machine cannot verify those notes (the customer may have taken some or swapped them), so they are counted separately and reconciled by staff. Counters keep the books exact: loaded = in cassettes + taken + retracted.

### Bank messages and failures

#### Q8. Why hold first and charge later?

Because the final amount is unknown until the cash is in the customer's hand: a jam, a forgotten card or forgotten cash all change it. A hold reserves the money (available drops, the ledger does not); completion charges exactly what was paid out; a reversal releases it. The customer never sees a debit followed by a refund.

#### Q9. The authorisation got no answer. What does the ATM do?

It cannot know whether the bank placed the hold, so it never pays out and sends a reversal for that transaction id, then tells the customer they have not been charged. If the bank had applied the request, the reversal releases the hold; if the request was lost, the reversal leaves a tombstone so a delayed copy of the request is refused when it finally arrives.

#### Q10. How is each message applied exactly once?

Every money message carries a transaction id unique per ATM. The bank registers the id (under the card's lock) before acting. A duplicate of a success returns success without acting, a duplicate of a decline is declined again, the same id with different content is an error, and a reversal of an unknown id stores a tombstone. The ATM can therefore resend freely.

#### Q11. What is store-and-forward and why is the completion an advice?

The completion reports a fact: the cash is gone. The customer should not wait for the bank, and the fact must not be lost, so the ATM queues it and resends it on every tick until the bank answers. Advices go out in order. One the bank refuses for a data error is set aside for reconciliation so it cannot block everything behind it.

#### Q12. What if the ATM loses power with cash in the tray?

In production the ATM writes its pending step and queued advices to disk before each physical action. On restart it reads the presenter sensors: cash taken means send the completion; cash still there means retract it and send a reversal. Here everything is in memory; the design keeps every such decision in one place (`CashPresented`), which is what makes persistence straightforward.

#### Q13. Can a taken withdrawal be reversed?

Not by a message: the bank refuses it. If a customer claims no cash came out, the dispute is settled from evidence: the journal shows the notes presented and whether they were taken or retracted, the counters at balancing show whether the machine has extra cash, and CCTV may help. A confirmed fault is then refunded through a manual adjustment.

### Concurrency and limits

#### Q14. A cloned card is used at ten ATMs at the same instant. Can it exceed the daily limit?

No. The daily usage lives on the card record at the issuer and is checked and increased under the card's lock together with the hold. The test fires ten simultaneous 150.00 withdrawals under a 500.00 limit and exactly three are approved. Usage is per calendar day in the bank's time zone and is given back when a hold is reversed or only partly paid out.

#### Q15. Two cards withdraw from one joint account at the same moment?

Different cards, different card locks, so both proceed until the account lock, which serialises the balance check and the hold. A 200.00 account approves exactly ten of twenty simultaneous 20.00 withdrawals.

#### Q16. How do you avoid deadlock in transfers?

Always lock the card first, then the two accounts in id order. Two transfers in opposite directions then take the account locks in the same order, so neither can hold one lock while waiting for the other. The test runs 400 opposite transfers concurrently under a timeout.

#### Q17. Why is one lock enough inside the ATM?

One customer uses a machine at a time; the only other actors are the timer and an operator. A single lock makes "take cash" and "cash timeout" mutually exclusive, which is exactly the guarantee needed. The bank, shared by thousands of machines, uses fine-grained locks instead.

### Security

#### Q18. How are PINs protected?

The bank stores a salted PBKDF2 hash and compares in constant time; the ATM never sees it, and the journal never sees the PIN. Because a 4-digit PIN has only 10,000 values, the real protection is the online limit of three tries counted at the bank across all ATMs. Production adds an encrypting PIN pad, PIN blocks and HSMs so the PIN is never in clear outside secure hardware.

#### Q19. What stops someone guessing PINs on many machines?

Tries are counted by the issuer, not the ATM, and survive sessions and machines. On the third wrong PIN the card is blocked and the ATM that sees it keeps it; any later use anywhere is answered "keep the card". A correct PIN resets the count.

### Extensions

#### Q20. How would you add cardless withdrawal or cheque deposits?

Cardless: the customer starts a withdrawal in the banking app, which creates a one-time code tied to an amount and expiry; a new `AwaitingCode` state replaces card and PIN, and the rest of the withdrawal flow (hold, pay out, complete) is unchanged. Cheques: the deposit module images the cheque, the bank credits it as pending (a hold on the funds) until clearing, and rejected cheques are reversed by the bank, not the ATM.

## 18. Complexity

| Operation | Time |
|---|---|
| Note plan (DP) | O(denominations x amount/gcd x notes per cassette), a few thousand steps |
| Nearest payable amounts | O(k x plan) for k candidate amounts tried |
| PIN check | One PBKDF2 derivation (deliberately slow) |
| Bank message | O(1) map lookups plus monitor acquisition |
| Advice flush | O(queued advices) |
| Mini statement | O(lines) |
| Memory | O(accounts + cards + transactions) at the bank; O(journal) per ATM |

## 19. Interview Plan (60-90 min)

| Minutes | Focus |
|---|---|
| 0-8 | Clarify: who verifies PINs, when money moves, notes and limits, other banks, failures. |
| 8-20 | Entities and class diagram; ATM states and transitions. |
| 20-35 | Withdrawal: checks, note planning (greedy vs DP), hold, card before cash, completion. |
| 35-50 | Failures: lost request vs lost reply, reversals and tombstones, store-and-forward, jams, retraction, kept cards. |
| 50-62 | Bank side: transaction ids, daily limits, joint accounts, lock ordering, PIN tries. |
| 62-72 | Deposits (escrow, advice), transfers, PIN change, fees. |
| 72-82 | Security: PIN storage and transport, masking, journal. |
| 82-90 | Production: ISO 8583, HSMs, persistence for power cuts, settlement and reconciliation. |

## 20. Project Structure and How to Run

```
atm-system/
├── src/main/java/com/lld/atm/
│   ├── AtmDemo.java, AtmException.java
│   ├── machine/   Atm, AtmState (Idle, AwaitingPin, Menu, DepositEscrow, CardEjected, CashPresented, Maintenance),
│   │              Transition, Screen, Service, Session, PendingWithdrawal, AdviceQueue, Journal, JournalEntry, AtmSettings
│   ├── hardware/  CashDispenser, DispenseStrategy, GreedyStrategy, MinCostStrategy, DepositModule, ReceiptPrinter
│   ├── host/      HostGateway, BankNetwork, FaultyHostGateway, PinCheck, DeclinedException, RetainCardException,
│   │              HostUnavailableException
│   ├── bank/      Bank, Account, CardRecord, CardStatus, Transaction, TransactionState, PinHasher, PinHash, PinPolicy
│   └── model/     Money, CardData, Luhn, Note, AccountSummary, AccountType, Balance, LedgerEntry
└── src/test/java/com/lld/atm/
    ├── support/MutableClock.java
    ├── ComponentsTest.java  (note planning, dispenser, deposits, Luhn, PIN hashing and rules)
    ├── BankTest.java        (PIN tries, holds, reversals, idempotency, limits and races)
    └── AtmTest.java         (state machine end to end, failures, timeouts, maintenance, reconciliation)
```

```bash
mvn -pl atm-system test
mvn -q -pl atm-system compile exec:java
```
