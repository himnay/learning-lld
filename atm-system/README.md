# <span style="color:hsl(201,80%,58%)">ATM System</span>

Design the software of a cash machine and its conversation with the banks: card and PIN, withdrawals, deposits, transfers, and everything that can go wrong in between.

**The design in one breath:** the machine is a set of states, and each state accepts only the buttons that make sense in it. For a withdrawal the bank first *holds* the money and charges it only when the customer has taken the cash. If anything goes wrong in between, the machine reverses the hold. Every message carries a transaction id, so sending it twice does no harm.

This page is the explanation you can give aloud. The questions that usually come next are in [FOLLOW-UPS.md](FOLLOW-UPS.md).

---

<a id="table-of-contents"></a>
## <a name="h-00-table-of-contents"><img src="images/icons/heading/README/00-table-of-contents.svg" height="36" align="middle" alt="Table of contents"></a>

1. [Requirements](#1-requirements)
2. [The main objects](#2-the-main-objects)
3. [The decisions that matter](#3-the-decisions-that-matter)
4. [How a withdrawal flows](#4-how-a-withdrawal-flows)
5. [When two users act at once](#5-when-two-users-act-at-once)
6. [What changes at scale](#6-what-changes-at-scale)
7. [Run it](#7-run-it)

---

<a id="1-requirements"></a>
## 1. <a name="h-01-requirements"><img src="images/icons/heading/README/01-requirements.svg" height="36" align="middle" alt="Requirements"></a>

A cash machine looks like a simple menu. It is hard because cash can't be rolled back, and because the machine and the bank talk over a network that loses messages. The system must guarantee:

- nobody pays for cash they didn't get, and no cash leaves without being charged;
- each message changes the account at most once, however often it is sent;
- an account is never overdrawn and a daily limit never exceeded, even when one card is used at ten machines at the same moment;
- the PIN is never stored or logged in readable form.

A customer can withdraw and deposit cash, see the balance and the last transactions, transfer between their own accounts and change the PIN. An operator refills and empties the machine between customers.

Assumptions to agree on first:

- One customer at a time per machine. The machine also serves cards of other banks, for a fee it shows beforehand.
- The card's bank, not the machine, checks the PIN and counts wrong tries. The third wrong PIN blocks the card, and the machine keeps it.
- At most 500.00 per withdrawal, and at most 500.00 per card and day.
- A card left in the slot or cash left in the tray is pulled back after 30 seconds. A session ends after 60 seconds without a key press.

<a id="2-the-main-objects"></a>
## 2. <a name="h-02-the-main-objects"><img src="images/icons/heading/README/02-the-main-objects.svg" height="36" align="middle" alt="The main objects"></a>

```mermaid
classDiagram
    class Atm {
        -AtmState state
        -ReentrantLock lock
        +insertCard(card) Screen
        +enterPin(pin) Screen
        +withdraw(accountId, amount) Screen
        +takeCard() Screen
        +takeCash() Screen
        +tick() Optional~Screen~
    }
    class AtmState {
        <<sealed interface>>
        +withdraw(atm, accountId, amount, acceptedFee) Transition
        +takeCard(atm) Transition
        +timeout(atm, now) Optional~Transition~
    }
    class CashDispenser {
        +plan(amount) Optional~Map~
        +dispense(plan) Map
        +retract(notes)
    }
    class AdviceQueue {
        ~submit(advice, host, journal) boolean
        ~flush(host, journal)
    }
    class HostGateway {
        <<interface>>
        +verifyPin(card, pin) PinCheck
        +authorizeWithdrawal(txnId, card, accountId, amount, fee)
        +completeWithdrawal(txnId, card, dispensed)
        +reverse(txnId, card)
    }
    Atm --> AtmState : hands every event to
    Atm --> CashDispenser
    Atm --> AdviceQueue
    Atm --> HostGateway
    HostGateway <|.. BankNetwork
    HostGateway <|.. Bank
    BankNetwork --> HostGateway : routes by card number
```

- `Atm` is the machine. Its public methods are the buttons, the slots and the timer.
- `AtmState` has seven small records: `Idle`, `AwaitingPin`, `Menu`, `DepositEscrow`, `CardEjected`, `CashPresented` and `Maintenance`.
- `CashDispenser` holds the notes and works out which ones make up an amount.
- `HostGateway` is the list of messages to a bank. `BankNetwork` forwards each message to the bank that issued the card, using the first six digits of the card number.
- `Bank` owns accounts, cards, PIN checks and limits. It keeps every transaction it has seen, by id.
- `AdviceQueue` holds reports for the bank until the bank has answered.

<a id="3-the-decisions-that-matter"></a>
## 3. <a name="h-03-the-decisions-that-matter"><img src="images/icons/heading/README/03-the-decisions-that-matter.svg" height="36" align="middle" alt="The decisions that matter"></a>

### Each state accepts only its own buttons

You can't withdraw before the PIN, or take cash twice. With flags and `if`s, someone forgets a check. Here `AtmState` refuses every action by default, and each state overrides only the few it allows. A forbidden order of steps is impossible, not merely checked.

```mermaid
stateDiagram-v2
    [*] --> Idle
    Idle --> AwaitingPin : insertCard
    AwaitingPin --> Menu : right PIN
    AwaitingPin --> Idle : third wrong PIN, card kept
    AwaitingPin --> CardEjected : cancel or timeout
    Menu --> DepositEscrow : depositNotes
    DepositEscrow --> Menu : confirm or cancel
    Menu --> CardEjected : withdrawal approved, cancel or timeout
    CardEjected --> CashPresented : takeCard, cash was approved
    CardEjected --> Idle : takeCard, or card kept after 30 s
    CashPresented --> Idle : takeCash, or cash pulled back after 30 s
```

The diagram leaves out a few side paths: an unreadable card goes straight to `CardEjected`, a bank can tell the machine to keep the card at any request, a deposit that times out returns the notes and the card, and an operator moves the machine between `Idle` and `Maintenance`.

The card comes out before the cash. People leave when they have what they came for, so with the cash first, cards get forgotten.

### Hold first, charge later

When the bank approves a withdrawal, the final amount isn't known yet. The notes may jam, or the customer may walk away. So the bank only holds the money: the *available* balance drops, the account itself doesn't. What happens next decides the rest:

| What happened | Message to the bank | Effect |
|---|---|---|
| The customer took the cash | `completeWithdrawal` with the amount paid out | Charge that amount, release the rest |
| The notes jammed halfway | the same, with the smaller amount | Charge only what came out |
| No cash came out, or it was left in the tray | `reverse` | Release the hold |
| The bank's answer never arrived | `reverse` | Release the hold, if there is one |

In the last case the machine can't know whether the bank placed the hold. Reversing is right either way, and the customer keeps the money.

### A transaction id makes repeats harmless

The machine gives every money message an id, such as `ATM-7-000001`, and the bank records it before acting:

- The same message again changes nothing and gets the same answer.
- A reversal for an id the bank has never seen is remembered. If the original request turns up later, it is refused.

This is why the machine may resend freely. Reports of things that have already happened, such as "cash taken" or "notes deposited", go into the `AdviceQueue` and are sent again on each `tick()` until the bank answers. The customer doesn't wait for them.

<a id="4-how-a-withdrawal-flows"></a>
## 4. <a name="h-04-how-a-withdrawal-flows"><img src="images/icons/heading/README/04-how-a-withdrawal-flows.svg" height="36" align="middle" alt="How a withdrawal flows"></a>

```mermaid
sequenceDiagram
    actor C as Customer
    participant A as Atm
    participant D as CashDispenser
    participant B as Bank
    Note over C,B: card inserted, PIN accepted
    C->>A: withdraw(checking, 100)
    A->>D: plan(100)
    D-->>A: 2 x 50
    A->>B: authorizeWithdrawal(ATM-7-000001, 100)
    Note over B: check daily limit and balance, hold 100
    B-->>A: approved
    A-->>C: please take your card
    C->>A: takeCard()
    A->>D: dispense(2 x 50)
    A-->>C: please take your cash
    C->>A: takeCash()
    A->>B: completeWithdrawal(ATM-7-000001, 100)
    Note over B: release the hold, charge 100
    A-->>C: thank you, receipt
```

The machine plans the notes before it asks the bank, because an amount it can't pay shouldn't reach the bank at all.

Finding the notes is a small puzzle. Taking the largest note first fails when a cassette runs low: with one 50 and three 20s left, it takes the 50 for an amount of 60 and is stuck. `MinCostStrategy` tries the combinations with dynamic programming and finds 3 × 20. If an amount can't be paid at all, the machine suggests the nearest ones that can.

<a id="5-when-two-users-act-at-once"></a>
## 5. <a name="h-05-when-two-users-act-at-once"><img src="images/icons/heading/README/05-when-two-users-act-at-once.svg" height="36" align="middle" alt="When two users act at once"></a>

One machine has one customer, so one lock per `Atm` is enough. It keeps the customer, the timer and the operator apart: if someone grabs the cash in the very second it is pulled back, exactly one of the two happens.

The bank serves thousands of machines, so it locks as little as possible: first the card, then the accounts, always in the order of their ids.

- **A copied card at ten machines at once.** The daily limit is checked and used up under the card's lock. Of ten withdrawals of 150.00, exactly three are approved.
- **Two cards on one joint account.** The balance is checked and held under the account's lock. An account with 200.00 approves exactly ten of twenty withdrawals of 20.00.
- **Two transfers in opposite directions.** Both lock the two accounts in the same order, so neither can wait for the other forever.
- **A reversal overtakes its request.** Whichever message registers the id first wins, and the other one sees it.

`BankTest` runs the first three with virtual threads that start together. It plays the last one step by step.

<a id="6-what-changes-at-scale"></a>
## 6. <a name="h-06-what-changes-at-scale"><img src="images/icons/heading/README/06-what-changes-at-scale.svg" height="36" align="middle" alt="What changes at scale"></a>

- **Power cuts.** Here everything is in memory. A real machine writes its state, its queue and its last transaction number to disk before each physical step. After a restart, a sensor in the tray tells whether the cash was taken.
- **The network.** Real machines speak ISO 8583, which has the same pieces: authorisation, completion, reversal and a trace number.
- **PINs.** The key pad encrypts the PIN itself, and special hardware (an HSM) checks it at the bank. No program ever sees it.
- **Limits and fraud.** The bank also looks at patterns, such as one card in two cities within ten minutes.
- **Reconciliation.** Every day the machine's journal, the note counters and the bank's bookings are compared. This catches what software can't.

<a id="7-run-it"></a>
## 7. <a name="h-07-run-it"><img src="images/icons/heading/README/07-run-it.svg" height="36" align="middle" alt="Run it"></a>

From the repository root:

```bash
mvn -pl atm-system verify                      # build and test
mvn -q -pl atm-system compile exec:java        # demo: a morning at one machine, with lost messages and forgotten cash
```

Start reading at `AtmState`, first `Menu.withdraw()`, then `CardEjected` and `CashPresented`. Then read `Bank.authorizeWithdrawal()`. In an interview, write the states first and the hold and reversal second.
