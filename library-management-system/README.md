# <span style="color:hsl(201,80%,58%)">Library Management System</span>

Design the software of a public library: members find books, borrow and return them, and queue for the ones that are out.

**The design in one breath:** a *title* is what people look for, a *copy* is what they carry home. Each title has one lock, which guards its copies, its loans and the queue of members waiting for it. So a returned copy goes to the first member in the queue in the same step, and nobody can take it in between. How many books a member may have is counted separately, on the member.

This page is the explanation you can give aloud. The questions that usually come next are in [FOLLOW-UPS.md](FOLLOW-UPS.md).

---

<a id="table-of-contents"></a>
## <a name="h-00-table-of-contents"><img src="images/icons/heading/README/00-table-of-contents.svg" height="36" align="middle" alt="Table of contents"></a>

1. [Requirements](#1-requirements)
2. [The main objects](#2-the-main-objects)
3. [The decisions that matter](#3-the-decisions-that-matter)
4. [How a returned copy finds its next reader](#4-how-a-returned-copy-finds-its-next-reader)
5. [When two users act at once](#5-when-two-users-act-at-once)
6. [What changes at scale](#6-what-changes-at-scale)
7. [Run it](#7-run-it)

---

<a id="1-requirements"></a>
## 1. <a name="h-01-requirements"><img src="images/icons/heading/README/01-requirements.svg" height="36" align="middle" alt="Requirements"></a>

- **Search** the catalogue by title, author, subject or ISBN, while typing.
- **Borrow, return and renew** copies.
- **Reserve** a title when all its copies are out. The first in the queue gets the next copy.
- **Fines** for late and lost books.
- **Messages:** your book is ready, due soon, overdue.

The system must guarantee:

- a copy is never lent to two people;
- a member never has more books than allowed, even at two desks at once;
- no copy stands on the shelf while someone is waiting for the title.

Assumptions to agree on first:

- There are two kinds of membership. *Standard* means 3 books for 14 days with 1 renewal, *Premium* 10 books for 28 days with 3 renewals.
- A returned copy waits three days on the *hold shelf* for the member who reserved it. Then it goes to the next one.
- Fines start after two days of grace, cost 0.50 per day and stop at 20.00.
- Members can't borrow while they have an overdue book, more than 5.00 in unpaid fines, a suspended or an expired membership.
- There is one building. Reference books don't leave it.

The fine, the grace period and the days on the hold shelf are settings.

<a id="2-the-main-objects"></a>
## 2. <a name="h-02-the-main-objects"><img src="images/icons/heading/README/02-the-main-objects.svg" height="36" align="middle" alt="The main objects"></a>

```mermaid
classDiagram
    direction LR
    class LibraryService {
        +search(query) List~Book~
        +checkout(memberId, barcode) Loan
        +returnItem(barcode) ReturnReceipt
        +renew(memberId, loanId) Loan
        +reserve(memberId, isbn) Reservation
        +processExpiredHolds() int
    }
    class Catalog {
        +add(book)
        +search(query) List~Book~
    }
    class Book {
        <<record>>
        isbn
        title
        authors
        referenceOnly
    }
    class BookItem {
        barcode
        isbn
        status
    }
    class Member {
        tier
        status
        activeLoans
        fineBalance
        +tryAcquireLoanSlot() boolean
    }
    class Loan {
        dueOn
        renewals
        status
    }
    class Reservation {
        status
        heldBarcode
        holdExpiresOn
    }
    class FinePolicy {
        <<interface>>
        +fineFor(dueOn, returnedOn) BigDecimal
    }
    LibraryService --> Catalog
    LibraryService --> FinePolicy
    Catalog "1" o-- "*" Book
    LibraryService "1" o-- "*" BookItem
    LibraryService "1" o-- "*" Member
    LibraryService "1" o-- "*" Loan
    LibraryService "1" o-- "*" Reservation
    BookItem "*" --> "1" Book : isbn
    Loan "*" --> "1" BookItem : barcode
```

- `LibraryService` is the desk. It keeps the locks and the queues.
- `Book` is the title: ISBN, authors, subject. `BookItem` is one copy with its own barcode and status.
- `Member` knows how many books they have and what they owe. `MembershipTier` holds the limits.
- `Loan` connects one copy with one member until a date.
- `Reservation` is a place in the queue of a title. When it is a member's turn, it names the copy that is held for them.
- `Catalog` is the search. `FinePolicy` works out the fine.

<a id="3-the-decisions-that-matter"></a>
## 3. <a name="h-03-the-decisions-that-matter"><img src="images/icons/heading/README/03-the-decisions-that-matter.svg" height="36" align="middle" alt="The decisions that matter"></a>

### The title and the copy are different things

It is tempting to give a `Book` a counter: three copies, two out. But then nobody can say *which* copy is lost, and who has it. So the title and the copy are two classes. People search and reserve titles; the desk lends and takes back copies.

A copy is always in one of four states:

```mermaid
stateDiagram-v2
    [*] --> AVAILABLE : addCopy
    AVAILABLE --> ON_LOAN : checkout
    ON_LOAN --> AVAILABLE : returned, nobody waits
    ON_LOAN --> ON_HOLD : returned, someone waits
    ON_HOLD --> ON_LOAN : checkout by that member
    ON_HOLD --> AVAILABLE : not collected, nobody else waits
    AVAILABLE --> LOST : reportLost
    ON_LOAN --> LOST : reportLost
    ON_HOLD --> LOST : reportLost
    LOST --> AVAILABLE : markFound
```

A new copy, or one that was lost and found, also goes to `ON_HOLD` if someone is waiting.

### One rule for every copy that becomes free

A copy can become free in six ways: it is returned, a hold is cancelled, a hold runs out, a member takes another copy than the one held for them, a lost copy is found, or a new one is bought. Each time the next member in the queue must get it. All six call the same method, `handToNextReservationOrShelve`. It takes the first member who may still borrow, or puts the copy on the shelf if nobody waits.

So a simple statement is always true: **if a copy is on the shelf, nobody is waiting for the title.** `checkout` can rely on it. It doesn't have to look at the queue before it lends a copy from the shelf.

### One lock per title

Returning a copy and giving it to the next member is one step, and it needs the copy *and* the queue. A lock per copy is too small for that. One lock for the whole library is too big: every desk would wait for every other one. A lock per title fits exactly.

One rule doesn't fit into it. The limit of three books counts across titles, and each title has another lock. So the number of loans is an `AtomicInteger` on the member. `tryAcquireLoanSlot` raises it by compare-and-set, and only if it is below the limit.

<a id="4-how-a-returned-copy-finds-its-next-reader"></a>
## 4. <a name="h-04-how-a-returned-copy-finds-its-next-reader"><img src="images/icons/heading/README/04-how-a-returned-copy-finds-its-next-reader.svg" height="36" align="middle" alt="How a returned copy finds its next reader"></a>

Asha has the only copy of a book. Bilal and Chen are waiting for it:

```mermaid
sequenceDiagram
    actor A as Asha
    actor B as Bilal
    participant L as LibraryService
    participant Q as queue of the title
    participant N as LibraryEventListener
    B->>L: reserve(Bilal, isbn)
    L->>Q: Bilal joins, Chen joins later
    A->>L: returnItem("EJ-1")
    Note over L: lock the title
    L->>L: close the loan, add the fine
    L->>Q: who is first?
    Q-->>L: Bilal
    Note over L: EJ-1 is ON_HOLD for Bilal, 3 days
    Note over L: unlock the title
    L->>N: onHoldReady(Bilal's reservation)
    B->>L: checkout(Bilal, "EJ-1")
    Note over L: hold FULFILLED, EJ-1 is ON_LOAN
```

If Bilal doesn't come, `processExpiredHolds` runs once a day and gives the copy to Chen in the same way.

Messages are sent after the title is unlocked. Sending an email is slow, and nobody at another desk should wait for it.

<a id="5-when-two-users-act-at-once"></a>
## 5. <a name="h-05-when-two-users-act-at-once"><img src="images/icons/heading/README/05-when-two-users-act-at-once.svg" height="36" align="middle" alt="When two users act at once"></a>

- **Two members scan the last copy.** The lock of the title lets one of them in first. The other reads "Copy DD-1 is ON_LOAN".
- **One member borrows ten different books at ten desks.** Ten different locks, but one counter. Three succeed with a Standard membership.
- **Someone grabs a copy that was just returned.** Impossible. It changes from "on loan" to "on hold" within one lock.
- **The daily job takes away a hold just as the member collects it.** The job looks at the hold again once it has the lock. If it was collected a second earlier, the job skips it.

A thread holds only one title lock at a time, so two threads can't wait for each other forever.

`LibraryServiceTest` plays the first two with virtual threads that start together. Another test lets 20 members borrow, return, reserve and cancel at random, and then checks that copies, loans and queues agree.

<a id="6-what-changes-at-scale"></a>
## 6. <a name="h-06-what-changes-at-scale"><img src="images/icons/heading/README/06-what-changes-at-scale.svg" height="36" align="middle" alt="What changes at scale"></a>

- **The locks become conditional updates.** `UPDATE copy SET status = 'ON_LOAN' WHERE barcode = ? AND status = 'AVAILABLE'` lends a copy to one person only. The member's counter works the same way.
- **The queue is a table.** A return reads the first waiting row and locks it, in the same transaction that closes the loan.
- **The database keeps the promise too.** A unique index allows only one active loan per copy.
- **Several buildings:** each copy gets a location and each reservation a place for pickup. A copy on its way between buildings is in a new state, `IN_TRANSIT`.
- **Search** moves to a search engine, which also forgives typing mistakes.
- **Messages** are written to an outbox in the same transaction and sent by a worker, so none is lost.

<a id="7-run-it"></a>
## 7. <a name="h-07-run-it"><img src="images/icons/heading/README/07-run-it.svg" height="36" align="middle" alt="Run it"></a>

From the repository root:

```bash
mvn -pl library-management-system verify                      # build and test
mvn -q -pl library-management-system compile exec:java        # demo: one book, three readers, a fine and a lost copy
```

To read the code, start with `LibraryService.returnItem` and `handToNextReservationOrShelve`, then `checkout`.

In an interview, write these three methods and `Member.tryAcquireLoanSlot`.
