# Library Management System

> Design a library system: a catalog of books with physical copies, members who borrow, return, renew and reserve books, fines for late returns, a FIFO reservation queue with a hold shelf, and search.

Interviewers use this problem to test **modelling** (title vs physical copy, loan, reservation), **state machines** (copy and reservation lifecycles), **business rules that interact** (limits, fines, holds, renewals, lost books) and **concurrency** (two members grabbing the last copy, one member borrowing several titles at once).

---

## Table of Contents

1. [Problem Statement](#1-problem-statement)
2. [Clarifying Questions](#2-clarifying-questions)
3. [Requirements](#3-requirements)
4. [Use Case Diagram](#4-use-case-diagram)
5. [Core Entities](#5-core-entities)
6. [Class Diagram](#6-class-diagram)
7. [Sequence Diagram: Return With a Waiting Reservation](#7-sequence-diagram-return-with-a-waiting-reservation)
8. [State Machine Diagrams](#8-state-machine-diagrams)
9. [Activity Diagram: Checkout](#9-activity-diagram-checkout)
10. [Data Flow Diagram: Loans, Fines and Reservations](#10-data-flow-diagram-loans-fines-and-reservations)
11. [Search Design](#11-search-design)
12. [Design Patterns, Principles and Best Practices](#12-design-patterns-principles-and-best-practices)
13. [Concurrency and Thread Safety](#13-concurrency-and-thread-safety)
14. [Edge Cases and Cross-Questions](#14-edge-cases-and-cross-questions)
15. [Scaling to Production](#15-scaling-to-production)
16. [Design Decisions and Trade-offs](#16-design-decisions-and-trade-offs)
17. [Interview Q&A](#17-interview-qa)
    - [Q1. Why separate `Book` and `BookItem`?](#q1-why-separate-book-and-bookitem)
    - [Q2. Why is a reservation per title and not per copy?](#q2-why-is-a-reservation-per-title-and-not-per-copy)
    - [Q3. Why are membership limits an enum instead of member subclasses?](#q3-why-are-membership-limits-an-enum-instead-of-member-subclasses)
    - [Q4. Why a lock per ISBN and not per copy?](#q4-why-a-lock-per-isbn-and-not-per-copy)
    - [Q5. The loan limit spans many titles, each with its own lock. How do you enforce it?](#q5-the-loan-limit-spans-many-titles-each-with-its-own-lock-how-do-you-enforce-it)
    - [Q6. What does the invariant "an AVAILABLE copy means nobody eligible is waiting" give you?](#q6-what-does-the-invariant-an-available-copy-means-nobody-eligible-is-waiting-give-you)
    - [Q7. Why are notifications sent after releasing the lock?](#q7-why-are-notifications-sent-after-releasing-the-lock)
    - [Q8. Why can't a member renew if someone is waiting?](#q8-why-cant-a-member-renew-if-someone-is-waiting)
    - [Q9. Why renew from the current due date and not from today?](#q9-why-renew-from-the-current-due-date-and-not-from-today)
    - [Q10. How do fines work, and why cap them?](#q10-how-do-fines-work-and-why-cap-them)
    - [Q11. A copy on hold for someone is reported lost. What happens?](#q11-a-copy-on-hold-for-someone-is-reported-lost-what-happens)
    - [Q12. How does search-as-you-type work?](#q12-how-does-search-as-you-type-work)
    - [Q13. How do you handle accents and ISBN formatting?](#q13-how-do-you-handle-accents-and-isbn-formatting)
    - [Q14. How would you scale this to a city library network with branches?](#q14-how-would-you-scale-this-to-a-city-library-network-with-branches)
    - [Q15. How would e-books with limited licences fit in?](#q15-how-would-e-books-with-limited-licences-fit-in)
    - [Q16. What if the daily hold-expiry job runs twice, or while a member is collecting the book?](#q16-what-if-the-daily-hold-expiry-job-runs-twice-or-while-a-member-is-collecting-the-book)
    - [Q17. How did you test the race for the last copy?](#q17-how-did-you-test-the-race-for-the-last-copy)
18. [Complexity](#18-complexity)
19. [Interview Plan (60-90 min)](#19-interview-plan-60-90-min)
20. [Project Structure and How to Run](#20-project-structure-and-how-to-run)

---

## 1. Problem Statement

A library has many titles. Each title (ISBN) can have several physical copies identified by barcode. Members borrow copies for a period that depends on their membership tier, return them (late returns are fined), renew loans and reserve titles that have no copy on the shelf. When a copy comes back, it is held for the first member in the reservation queue for a few days; uncollected holds expire and pass to the next member.

## 2. Clarifying Questions

| Question | Assumption |
|---|---|
| Is a reservation for a title or a specific copy? | Title: any copy that frees up goes to the head of the queue. |
| Loan limits and periods? | Per tier: STANDARD 3 books / 14 days / 1 renewal, PREMIUM 10 / 28 / 3. |
| Fines? | Per day after a grace period, capped per loan; strategy so it can change. |
| What blocks borrowing? | Suspension, expired membership, unpaid fines above a threshold, any overdue book. |
| Can a member borrow two copies of the same title? | No. |
| Reference books? | Exist in the catalog, can be read in the library, cannot be borrowed or reserved. |
| Lost books? | Borrower pays replacement cost plus the overdue fine so far; refunded if the book turns up. |
| Multiple branches? | Single branch here; branches are an extension. |

## 3. Requirements

**Functional**
- Catalog: add books and copies; search by title, author, subject or ISBN (prefix, case and accent insensitive, field-scoped).
- Members: register with tier and membership end date; suspend and reinstate.
- Circulation: checkout, return (anyone can return), renew, report lost, mark found.
- Reservations: FIFO queue per title, hold shelf with expiry, cancel, queue position.
- Fines: computed on return; pay fines; threshold blocks borrowing.
- Notifications: hold ready, hold expired, due soon, overdue.

**Non-functional**
- Correct under concurrency: one copy can never be lent twice; tier limits hold under parallel checkouts.
- Different titles never block each other.
- Testable: time comes from an injected `Clock`.

## 4. Use Case Diagram

```mermaid
flowchart LR
    member(["Member"])
    librarian(["Librarian"])
    scheduler(["Daily scheduler"])
    notifier(["Email / SMS service"])
    subgraph system ["Library Management System"]
        search(["Search catalog"])
        checkout(["Check out copy"])
        ret(["Return copy"])
        renew(["Renew loan"])
        reserve(["Reserve title / cancel"])
        pay(["Pay fine"])
        manage(["Add books and copies"])
        lost(["Report lost / mark found"])
        members(["Register, suspend members"])
        expire(["Expire uncollected holds"])
        remind(["Send due-soon and overdue reminders"])
    end
    member --> search
    member --> checkout
    member --> ret
    member --> renew
    member --> reserve
    member --> pay
    librarian --> manage
    librarian --> lost
    librarian --> members
    librarian --> checkout
    scheduler --> expire
    scheduler --> remind
    expire --> notifier
    remind --> notifier
    ret --> notifier
```

## 5. Core Entities

| Entity | Responsibility |
|---|---|
| `Book` (record) | Bibliographic title: ISBN (normalised), authors, subject, replacement cost, reference-only flag. |
| `BookItem` | One physical copy: barcode, rack, `ItemStatus`. |
| `Member` | Tier, membership end, status, CAS loan-slot counter, fine balance. |
| `MembershipTier` | Limits as data: max loans, loan days, max renewals. |
| `Loan` | Copy lent to a member: issue and due dates, renewals, outcome, charge. |
| `Reservation` | Place in a title's queue; READY holds a specific copy until a date. |
| `Catalog` | Inverted index on a sorted map: prefix, field and ISBN search. |
| `FinePolicy` / `PerDayFinePolicy` | Strategy: fine from due date and return date. |
| `LibraryEventListener` | Observer for notifications. |
| `LibraryService` | Facade: all circulation rules, per-ISBN locking. |

The key modelling point: **`Book` is the title, `BookItem` is the copy.** Search and reservations work on titles; loans and holds work on copies.

## 6. Class Diagram

```mermaid
classDiagram
    direction LR
    class LibraryService {
        +addBook(Book)
        +addCopy(isbn, barcode, rack) BookItem
        +checkout(memberId, barcode) Loan
        +returnItem(barcode) ReturnReceipt
        +renew(memberId, loanId) Loan
        +reserve(memberId, isbn) Reservation
        +cancelReservation(memberId, reservationId) Reservation
        +processExpiredHolds() int
        +reportLost(barcode) BigDecimal
        +markFound(barcode) BigDecimal
        +search(query) List
    }
    class Catalog {
        -ConcurrentSkipListMap index
        +add(Book)
        +find(isbn) Optional
        +search(query) List
    }
    class Book {
        <<record>>
        +String isbn
        +String title
        +List~String~ authors
        +boolean referenceOnly
    }
    class BookItem {
        +String barcode
        +String rack
        +ItemStatus status
    }
    class Member {
        -AtomicInteger activeLoans
        -BigDecimal fineBalance
        +tryAcquireLoanSlot() boolean
        +releaseLoanSlot()
    }
    class MembershipTier {
        <<enumeration>>
        STANDARD
        PREMIUM
    }
    class Loan {
        +LocalDate dueOn
        +int renewals
        +Status status
    }
    class Reservation {
        +Status status
        +String heldBarcode
        +LocalDate holdExpiresOn
    }
    class FinePolicy {
        <<interface>>
        +fineFor(dueOn, returnedOn) BigDecimal
    }
    class LibraryEventListener {
        <<interface>>
        +onHoldReady(Reservation)
        +onHoldExpired(Reservation)
        +onDueSoon(Loan)
        +onOverdue(Loan, daysLate)
    }
    LibraryService *-- Catalog
    LibraryService --> FinePolicy
    LibraryService --> LibraryEventListener
    LibraryService "1" o-- "*" BookItem
    LibraryService "1" o-- "*" Member
    LibraryService "1" o-- "*" Loan
    LibraryService "1" o-- "*" Reservation
    Catalog "1" o-- "*" Book
    Book "1" -- "*" BookItem : copies
    Member --> MembershipTier
    Loan --> BookItem
    Loan --> Member
    Reservation --> Book
    FinePolicy <|.. PerDayFinePolicy
```

## 7. Sequence Diagram: Return With a Waiting Reservation

```mermaid
sequenceDiagram
    actor D as Desk / book drop
    participant S as LibraryService
    participant L as ISBN lock
    participant F as FinePolicy
    participant M as Member (borrower)
    participant Q as Reservation queue
    participant N as Listeners
    D->>S: returnItem("EJ-1")
    S->>L: lock(isbn)
    S->>S: activeLoanByBarcode.remove("EJ-1")
    S->>F: fineFor(dueOn, today)
    F-->>S: 1.50
    S->>M: addFine(1.50), releaseLoanSlot()
    S->>Q: pollFirst() until an eligible member
    alt someone eligible is waiting
        Q-->>S: Bilal's reservation
        S->>S: mark READY (hold until today + 3), copy ON_HOLD
        S->>S: queue event onHoldReady
    else nobody waiting
        S->>S: copy AVAILABLE
    end
    S->>L: unlock
    S-)N: onHoldReady(Bilal) (after unlock)
    S-->>D: ReturnReceipt(loan, fine, heldFor)
```

## 8. State Machine Diagrams

**Copy (`BookItem`)**

```mermaid
stateDiagram-v2
    [*] --> AVAILABLE : addCopy, nobody waiting
    [*] --> ON_HOLD : addCopy, someone waiting
    AVAILABLE --> ON_LOAN : checkout
    ON_LOAN --> AVAILABLE : return, nobody waiting
    ON_LOAN --> ON_HOLD : return, next member in line
    ON_HOLD --> ON_LOAN : holder checks it out
    ON_HOLD --> ON_HOLD : hold expired or cancelled, next member
    ON_HOLD --> AVAILABLE : hold expired or cancelled, queue empty
    ON_LOAN --> LOST : reportLost (borrower charged)
    ON_HOLD --> LOST : reportLost (holder back to head of queue)
    AVAILABLE --> LOST : reportLost (missing from shelf)
    LOST --> AVAILABLE : markFound, nobody waiting
    LOST --> ON_HOLD : markFound, someone waiting
```

**Reservation**

```mermaid
stateDiagram-v2
    [*] --> WAITING : reserve (no copy on shelf)
    WAITING --> READY : copy freed, member first in line
    WAITING --> CANCELLED : member cancels, or skipped (suspended / expired)
    READY --> FULFILLED : member checks out (held copy or any shelf copy)
    READY --> EXPIRED : not collected within hold days
    READY --> CANCELLED : member cancels
    READY --> WAITING : held copy lost (back to head of queue)
    FULFILLED --> [*]
    EXPIRED --> [*]
    CANCELLED --> [*]
```

## 9. Activity Diagram: Checkout

```mermaid
flowchart TD
    start(["checkout(member, barcode)"]) --> ref{"Reference-only?"}
    ref -- yes --> rej1(["Reject"])
    ref -- no --> standing{"Active, membership valid, fines within limit, nothing overdue?"}
    standing -- no --> rej2(["Reject with reason"])
    standing -- yes --> lock["Lock the title (ISBN)"]
    lock --> status{"Copy status"}
    status -- "ON_LOAN or LOST" --> rej3(["Reject"])
    status -- "ON_HOLD for someone else" --> rej4(["Reject"])
    status -- "AVAILABLE or ON_HOLD for this member" --> dup{"Already has this title?"}
    dup -- yes --> rej5(["Reject"])
    dup -- no --> slot{"CAS: loan slot below tier limit?"}
    slot -- no --> rej6(["Reject: limit reached"])
    slot -- yes --> loan["Create loan, due = min(today + tier days, membership end), copy ON_LOAN"]
    loan --> hold{"Member had a READY hold?"}
    hold -- "yes, on another copy" --> pass["Fulfil hold, pass held copy to next in line"]
    hold -- "yes, this copy" --> fulfil["Fulfil hold"]
    hold -- no --> done
    pass --> done(["Unlock, send events, return Loan"])
    fulfil --> done
```

## 10. Data Flow Diagram: Loans, Fines and Reservations

How catalogue, loan, fine and reservation data move between the desk, the stores and the notifications.

```mermaid
flowchart LR
    librarian([Librarian]) -- "books, copies" --> catalog[("Catalogue: books, inverted index of title and author words")]
    member([Member]) -- "query" --> search["Catalog.search: prefix match on words"]
    catalog --> search
    search -- "books, copies on the shelf" --> member
    member -- "member id, barcode" --> checkout["LibraryService.checkout"]
    members[("Members: tier limits, expiry, suspension, unpaid fines")] -- "allowed?" --> checkout
    checkout -- "loan with due date" --> loans[("Active loans by barcode")]
    checkout -- "copy ON_LOAN" --> copies[("Copies and their status")]
    member -- "barcode" --> giveback["LibraryService.returnItem"]
    loans --> giveback
    giveback -- "due date, return date" --> fines["FinePolicy: per day late after grace, capped"]
    fines -- "fine" --> members
    giveback -- "anyone waiting?" --> queues[("Reservation queue per ISBN, FIFO")]
    member -- "reserve a title" --> queues
    queues -- "head of the queue" --> shelf["Hold shelf: copy kept for a few days"]
    shelf -- "onHoldReady" --> notify["Listeners: email, SMS"]
    jobs([Daily jobs]) -- "expired holds, due soon, overdue" --> notify
```

- Fines are worked out once, at return, from the due date and the return date, and added to the member's unpaid total, which checkout reads to block borrowers who owe too much.
- A returned copy goes to the hold shelf for the first member in the queue rather than back on the open shelf.

## 11. Search Design

- Every word of title, authors and subject is indexed twice: `any:martin` and `author:martin`.
- The index is a `ConcurrentSkipListMap`, so a prefix query is a range scan: `subMap("any:mar", "any:mar￿")`. That gives search-as-you-type ("rob mart" finds Robert C. Martin).
- Terms are ANDed; the intersection stops early when it becomes empty.
- Normalisation: lower case, Unicode NFD with accent marks removed ("García" is found by "garcia"), split on non-alphanumerics.
- An ISBN with or without hyphens is a direct lookup.
- In production this becomes Elasticsearch/OpenSearch with an edge n-gram analyser, fed from catalog change events.

## 12. Design Patterns, Principles and Best Practices

### Design patterns

| Pattern | Where | Why it fits here |
|---|---|---|
| **Facade** | `LibraryService` | One entry point for desks, kiosks and the web app. |
| **Strategy** | `FinePolicy` (`PerDayFinePolicy`) | Fine rules (per day, flat, tiered, amnesty) change without touching circulation. |
| **Observer** | `LibraryEventListener` | Hold-ready, due-soon and overdue notices go to email or SMS without coupling. |
| **State (explicit enums)** | `ItemStatus`, `Loan.Status`, `Reservation.Status` | Every transition is guarded by the ISBN lock and visible in one place. |
| **Data-driven policy** | `MembershipTier` enum (loan limit, loan days, renewals) | A new tier is one line of data, not a subclass. |
| **Inverted index** | `Catalog` on a `ConcurrentSkipListMap` | Fast multi-term, prefix and field search. |
| **Value object** | `Book`, `ReturnReceipt` records | Immutable title data and results. |
| **Static factory** | `Book.lendable(...)` | Readable construction of the common case. |

### Principles

| Principle | How it shows up | Why |
|---|---|---|
| **Single responsibility** | Search (`Catalog`), fines (`FinePolicy`), notifications (listener) and circulation (`LibraryService`) are separate. | A fine-rule change never touches the reservation queue. |
| **Open/closed** | New fine policy or listener without editing the service; new tier as data. | Business rules evolve safely. |
| **Liskov substitution** | Any `FinePolicy` returns a non-negative, capped fine for a loan and a return date. | The service charges any policy's result without checks. |
| **Interface segregation** | Listener callbacks are `default` methods. | A listener that only sends overdue notices implements one method. |
| **Dependency inversion** | The service receives a `FinePolicy` and a `Clock`. | Tests move days forward with a mutable clock. |
| **Invariant-driven design** | "An AVAILABLE copy means nobody eligible is waiting"; every hand-off goes through `handToNextReservationOrShelve`. | One method enforces the queue rule, so no code path can shelve a copy someone is waiting for. |
| **Tell, don't ask** | `member.tryAcquireLoanSlot()` instead of `if (member.loans() < limit) member.increment()`. | Check and change happen atomically inside the object that owns the data. |
| **Fail fast** | Checkout validates standing, holds, duplicates and limits before changing anything. | Invalid requests leave no partial state. |
| **Separate title from copy** | `Book` (ISBN) vs `BookItem` (barcode). | Copies have their own status, location and history. |

### Best practices

| Practice | Where | Why |
|---|---|---|
| Normalise at the boundary | ISBN hyphens and spaces stripped; accents folded for search | Lookups never miss because of formatting. |
| `BigDecimal` for fines | `Member`, `PerDayFinePolicy` | Exact money; a negative balance is a credit. |
| Fixed lock order | ISBN lock, then member monitor | No deadlock between circulation and fine payment. |
| CAS loop for limits | `Member.tryAcquireLoanSlot` | Concurrent checkouts of different titles cannot exceed the limit. |
| Events after unlock | Collected under the lock, fired afterwards | A slow email server cannot block the desk. |
| Idempotent daily jobs | Hold expiry and reminders re-check state per item | Safe to re-run after a crash or to overlap with the desk. |
| Race tests | 50 threads for the last copy; 10 concurrent titles for a 3-loan member | Proves both locking layers. |

## 13. Concurrency and Thread Safety

| Concern | Mechanism |
|---|---|
| Two members check out the last copy | Per-ISBN `ReentrantLock`; status is checked and changed under it. Test: 50 virtual threads, exactly 1 winner. |
| One member checks out 10 titles at once (different locks) | `Member.tryAcquireLoanSlot` is a CAS loop on an `AtomicInteger`. Test: exactly 3 of 10 succeed for STANDARD. |
| Return and hand-off to the next reservation | Same ISBN lock, so nobody can grab the copy between "returned" and "held". |
| Fine balance | `synchronized` on the member; lock order is always ISBN lock, then member monitor, never the reverse, so no deadlock. |
| Notifications | Collected under the lock, sent after unlock. |
| Daily jobs racing with desks | Hold expiry re-checks the state under the lock (a hold collected a second earlier is skipped). |

Only one ISBN lock is ever held at a time, so lock ordering between titles is never an issue.

## 14. Edge Cases and Cross-Questions

| # | Interviewer asks | Answer | Test |
|---|---|---|---|
| 1 | Two members scan the last copy at the same time. | Per-title lock; exactly one gets it. | `onlyOneMemberGetsTheLastCopy` |
| 2 | Member at two kiosks borrowing different books concurrently. | CAS slot counter; limit holds. | `borrowingLimitHoldsWhenOneMemberBorrowsManyTitlesAtOnce` |
| 3 | 4th book for a STANDARD member. | Rejected; copy stays available. | `standardMemberCanBorrowAtMostThreeBooks` |
| 4 | Two copies of the same title. | Rejected. | `aMemberCannotBorrowTwoCopiesOfTheSameTitle` |
| 5 | Reference books. | Cannot be borrowed or reserved. | `referenceBooksStayInTheLibrary` |
| 6 | Late return. | Per-day fine after grace, capped. | `lateReturnIsFinedAfterTheGracePeriod`, `finesStartAfterTheGracePeriodAndAreCapped` |
| 7 | Overdue books or unpaid fines. | Block new loans, renewals and reservations until resolved. | `overdueBooksAndUnpaidFinesBlockBorrowing` |
| 8 | Membership expires next week but loan period is 14 days. | Due date capped at membership end; expired members are blocked. | `dueDateNeverPassesTheEndOfMembership...` |
| 9 | Renew forever? | Tier limit; renewal extends from due date. | `renewalExtendsFromTheDueDateUpToTheTierLimit` |
| 10 | Renew while others wait, or when overdue. | Refused. | `renewalIsRefusedWhileSomeoneIsWaitingOrTheLoanIsOverdue` |
| 11 | Someone renews or cancels my loan/reservation. | Ownership check. | `renewalExtends...`, `cancellingAReadyHold...` |
| 12 | Book returned while people are waiting. | Held for first in line, others cannot take it. | `returnedCopyIsHeldForTheFirstMemberInLine` |
| 13 | Holder never comes. | Hold expires after N days, passes to next. | `uncollectedHoldExpiresAndPassesToTheNextMember` |
| 14 | Holder cancels. | Copy passes to next. | `cancellingAReadyHoldPassesTheCopyOn` |
| 15 | Reserve when a copy is on the shelf; reserve twice; reserve what you hold. | All rejected. | `reservingIsOnlyForBooksThatAreNotOnTheShelf` |
| 16 | New copy arrives while people wait. | Goes straight to the hold shelf. | `newCopyGoesStraightToTheWaitingMember` |
| 17 | Next in line got suspended. | Skipped and cancelled. | `suspendedMembersAreSkippedInTheQueue` |
| 18 | Holder picks a different copy off the shelf. | Hold fulfilled, held copy released. | `holderMayTakeAnotherCopyAndTheHeldOneIsReleased` |
| 19 | Book lost. | Replacement cost + fine so far; slot freed. | `lostBookCostsReplacementPlusFineAndIsRefundedIfFound` |
| 20 | Lost book turns up. | Back in circulation, replacement cost refunded (fine kept). | same |
| 21 | Copy lost from the hold shelf. | Holder goes back to the head of the queue. | `copyLostFromTheHoldShelfKeepsTheMemberFirstInLine` |
| 22 | Reminders. | Due-soon and overdue jobs. | `remindersBeforeAndAfterTheDueDate` |
| 23 | Search with typos in case, accents, partial words, ISBN with hyphens. | Normalised prefix index. | `CatalogAndFineTest` |
| 24 | Due date falls on a holiday. | Extension: `LibraryCalendar.nextOpenDay(due)` inside `dueDate`. | Extension |
| 25 | Multiple branches. | Extension: `branchId` on copy, pickup branch on reservation, transfer state `IN_TRANSIT`. | Extension |
| 26 | Member closes account with books out. | Extension: allowed only with no active loans and zero balance (like `removeMember` in Splitwise). | Extension |

## 15. Scaling to Production

```sql
CREATE TABLE book_item (barcode VARCHAR PRIMARY KEY, isbn VARCHAR NOT NULL, status VARCHAR NOT NULL, version INT NOT NULL);
CREATE TABLE loan (id BIGINT PRIMARY KEY, barcode VARCHAR NOT NULL, member_id BIGINT NOT NULL,
                   issued_on DATE, due_on DATE, status VARCHAR NOT NULL, charge NUMERIC(10,2));
-- at most one active loan per copy, enforced by the database
CREATE UNIQUE INDEX one_active_loan ON loan (barcode) WHERE status = 'ACTIVE';
CREATE TABLE reservation (id BIGINT PRIMARY KEY, isbn VARCHAR, member_id BIGINT, status VARCHAR,
                          held_barcode VARCHAR, hold_expires_on DATE, created_at TIMESTAMPTZ);
CREATE UNIQUE INDEX one_open_reservation ON reservation (isbn, member_id) WHERE status IN ('WAITING', 'READY');
```

- **Checkout** as a conditional update: `UPDATE book_item SET status='ON_LOAN', version=version+1 WHERE barcode=? AND status='AVAILABLE'`; 0 rows means someone else got it.
- **Loan limit**: `UPDATE member SET active_loans = active_loans + 1 WHERE id = ? AND active_loans < ?`.
- **Return + hand-off** in one transaction: `SELECT ... FROM reservation WHERE isbn = ? AND status = 'WAITING' ORDER BY created_at, id LIMIT 1 FOR UPDATE`.
- **Daily jobs** (expire holds, reminders) are idempotent and re-check state per row, so a re-run is harmless.
- **Notifications** via a transactional outbox.
- **Search** in Elasticsearch, updated from catalog events.

## 16. Design Decisions and Trade-offs

No design is best in every setting. Each row records what this solution chose, what else was considered, why the choice fits these requirements, and what it costs or when the alternative wins.

### Modelling and rules

| Decision | Chosen | Alternatives | Why | Cost / when the alternative wins |
|---|---|---|---|---|
| Title vs copy | Separate `Book` (ISBN) and `BookItem` (barcode) | One `Book` with a copy count | Copies have their own status, rack, condition and loan history | Two entities; a count is enough for a pure e-book catalog |
| Membership limits | Data-driven enum tier | Subclass per member type; configuration table | A new tier is one line | Compile-time; move to the database if librarians edit tiers |
| Reservation scope | Per title, FIFO | Per copy; per edition | Any copy satisfies the member; fastest fulfilment | Cannot ask for a specific copy; per-edition queues are an extension |
| Returned copy with a queue | Goes ON_HOLD for the next eligible member with a pickup window | Notify everyone, first come first served | Fair and predictable | The copy sits idle during the pickup window |
| Due date | `min(today + tier days, membership end)` | Ignore the membership end | No loan outlives a membership | Shorter loans just before expiry |
| Renewal | From the current due date; refused if someone is waiting; limited per tier | From today; always allowed | Early renewal loses no days; the queue is respected | Members cannot keep popular books |
| Fines | Per day after a grace period, capped | Flat fee; uncapped | Proportional and predictable | Very late returns all cost the cap |
| Lost then found | Replacement cost refunded as credit | No refund | Fair to members | Possible abuse; check the copy's condition |
| Eligibility | Active, not expired, fines within the limit, no overdue loans (checkout and renew) | Fines only | Members with overdue books cannot borrow more | More reasons to say no at the desk |

### Concurrency

| Decision | Chosen | Alternatives | Why | Cost / when the alternative wins |
|---|---|---|---|---|
| Lock granularity | `ReentrantLock` per ISBN | Global lock; lock per copy; optimistic versions | Return plus hand-off to the queue is atomic per title; titles are independent | A very popular title is serialised (operations are cheap, so fine) |
| Member loan limit | CAS on an `AtomicInteger` | Lock per member | No second lock nested in the ISBN lock | The slot must be released if checkout fails later (compensation) |
| Fine balance | `synchronized` member, always after the ISBN lock | Atomic reference to `BigDecimal` | Simple; a fixed order avoids deadlock | The order must be kept everywhere |
| Notifications | Collected under the lock, fired after | Fired inside the lock | A slow listener cannot hold the title lock | Events arrive just after the state change |
| Hold expiry | Daily batch that re-checks under the lock | Timer per hold | Simple, idempotent, mirrors how libraries work | Holds can expire up to a day late |

### Search

| Decision | Chosen | Alternatives | Why | Cost / when the alternative wins |
|---|---|---|---|---|
| Index | In-memory inverted index on a skip list with field-qualified terms | Linear scan; trie; Elasticsearch | Prefix search as a range scan, O(log n + matches); search-as-you-type | No ranking or fuzzy matching; use Elasticsearch in production |
| Normalisation | Lower case + NFD accent folding | Exact match | "garcia" finds "García" | Language-specific folding (German ß, Turkish dotless i) needs a real analyser |
| Multi-term queries | AND | OR with relevance ranking | Precise results; early exit on an empty intersection | No partial matches |

## 17. Interview Q&A

Follow-up questions an interviewer typically asks once the design is on the board. Try answering before reading the answer.

### Modelling

#### Q1. Why separate `Book` and `BookItem`?

A title (ISBN, title, authors) is shared by all copies; each copy has its own barcode, rack, status and loan history. Merging them forces a count that cannot say which copy is lost, damaged or on hold.

#### Q2. Why is a reservation per title and not per copy?

Members want the book, not copy #3. A per-title FIFO queue is satisfied by whichever copy comes back first, so waits are as short as possible. Per-edition queues (hardcover vs large print) are an extension: queue by edition ISBN.

#### Q3. Why are membership limits an enum instead of member subclasses?

Tiers differ only in numbers (loan limit, loan days, renewals). Data does not need polymorphism. A new tier is one line, and moving the table to a database later is trivial.

### Concurrency

#### Q4. Why a lock per ISBN and not per copy?

The hard operation is "return a copy and hand it to the next person in the title's queue". It spans the copy and the title's reservation queue, so a per-copy lock cannot make it atomic. A global lock would serialise every desk in the library.

#### Q5. The loan limit spans many titles, each with its own lock. How do you enforce it?

With a CAS loop on the member's loan counter: `tryAcquireLoanSlot` succeeds only below the limit and increments atomically. No member lock is held inside the ISBN lock, and the slot is released if checkout fails later. The test fires 10 concurrent checkouts of different titles at a 3-loan member: exactly 3 succeed.

#### Q6. What does the invariant "an AVAILABLE copy means nobody eligible is waiting" give you?

Any code that would shelve a copy must first offer it to the queue. Because every path (return, cancelled hold, expired hold, found copy) goes through one method, `handToNextReservationOrShelve`, the rule cannot be bypassed, and checkout can trust that a shelf copy is free to lend.

#### Q7. Why are notifications sent after releasing the lock?

Email is slow and can fail. Holding the title lock during I/O would block every desk working on that title, and a listener calling back into the service could deadlock. Events are collected under the lock and fired afterwards.

### Rules

#### Q8. Why can't a member renew if someone is waiting?

Renewal would extend one person's use while others wait indefinitely. Refusing keeps the queue moving; the per-tier renewal limit does the same for unpopular books.

#### Q9. Why renew from the current due date and not from today?

Renewing early should not cost the member days they already had. Renewing from the due date gives the full extra period, capped at the membership end date.

#### Q10. How do fines work, and why cap them?

`PerDayFinePolicy` charges per day after a grace period, up to a cap. The cap keeps fines proportional; beyond it the book is effectively lost. Payments reduce the balance; a negative balance is a credit.

#### Q11. A copy on hold for someone is reported lost. What happens?

That hold is released, the member goes back to the head of the queue (they were next), and if another copy is on the shelf it is offered to them immediately.

### Search

#### Q12. How does search-as-you-type work?

Every word is stored as `any:word` and `field:word` in a sorted skip-list map. A prefix query is a range scan from `any:mar` to `any:mar` followed by the highest character. Terms are ANDed, and the intersection stops early when empty, so "rob mart" finds Robert C. Martin.

#### Q13. How do you handle accents and ISBN formatting?

Text is lower-cased and NFD-normalised with combining marks removed, so "garcia" finds "García". ISBNs are stored and looked up without hyphens or spaces.

### Scale and operations

#### Q14. How would you scale this to a city library network with branches?

Copies get a home branch and a current location, holds a pickup branch, and a transfer state moves copies between branches. Checkout becomes a conditional SQL update, queues are rows locked with `FOR UPDATE`, search moves to Elasticsearch, and notifications go through an outbox.

#### Q15. How would e-books with limited licences fit in?

A licence behaves like a copy: lending it uses one licence, loans end automatically at the due date (no returns, no fines), and the same reservation queue applies.

#### Q16. What if the daily hold-expiry job runs twice, or while a member is collecting the book?

Each expiry re-checks the reservation and copy under the ISBN lock. A hold collected a second earlier is no longer READY, so the job skips it; a second run finds nothing to do.

#### Q17. How did you test the race for the last copy?

50 virtual threads wait on a latch, then try to check out the same title with one copy. Exactly one succeeds, and the copy is on loan once.

## 18. Complexity

| Operation | Time |
|---|---|
| Checkout / return / renew | O(1) map work + O(loans of member) for rule checks |
| Hand-off to next reservation | O(skipped reservations) |
| Search (t terms) | O(Σ matching postings) per term, intersected |
| Expire holds job | O(ready holds) |

## 19. Interview Plan (60-90 min)

| Minutes | Focus |
|---|---|
| 0-8 | Clarify: reservation per title, limits, fines, blocks. |
| 8-20 | Entities (Book vs BookItem, Loan, Reservation, Member/Tier), class diagram. |
| 20-40 | Code checkout and return with the reservation hand-off. |
| 40-55 | State machines; holds expiry, cancellation, lost and found. |
| 55-70 | Concurrency: last copy race, member limit with CAS, lock ordering. |
| 70-90 | Search index, production schema, branches and holidays. |

## 20. Project Structure and How to Run

```
library-management-system/
├── src/main/java/com/lld/library/
│   ├── LibraryManagementDemo.java
│   ├── model/         Book, BookItem, ItemStatus, Member, MembershipTier, Loan, Reservation, ReturnReceipt
│   ├── catalog/       Catalog
│   ├── policy/        FinePolicy, PerDayFinePolicy
│   ├── notification/  LibraryEventListener
│   └── service/       LibraryService, LibraryException
└── src/test/java/com/lld/library/
    ├── support/MutableClock.java
    ├── CatalogAndFineTest.java
    └── LibraryServiceTest.java
```

```bash
mvn -pl library-management-system test
mvn -q -pl library-management-system compile exec:java
```
