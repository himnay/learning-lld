# Movie Ticket Booking System

> Design a BookMyShow-style system: browse movies and shows by city, pick seats on a seat map, hold them for a few minutes while paying, and never sell the same seat twice, even when thousands of users click at once.

The interview is really about **seat inventory under contention**: temporary holds with a TTL, all-or-nothing multi-seat locking, payment idempotency, and what happens when a hold expires in the middle of a payment.

---

## Table of Contents

1. [Problem Statement](#1-problem-statement)
2. [Clarifying Questions](#2-clarifying-questions)
3. [Requirements](#3-requirements)
4. [Use Case Diagram](#4-use-case-diagram)
5. [Core Entities](#5-core-entities)
6. [Class Diagram](#6-class-diagram)
7. [Sequence Diagram: Hold and Confirm](#7-sequence-diagram-hold-and-confirm)
8. [State Machine Diagrams](#8-state-machine-diagrams)
9. [Activity Diagram: Confirm](#9-activity-diagram-confirm)
10. [Data Flow Diagram: Shows, Holds and Payments](#10-data-flow-diagram-shows-holds-and-payments)
11. [Design Patterns, Principles and Best Practices](#11-design-patterns-principles-and-best-practices)
12. [Concurrency and Thread Safety](#12-concurrency-and-thread-safety)
13. [Edge Cases and Cross-Questions](#13-edge-cases-and-cross-questions)
14. [Scaling to Production](#14-scaling-to-production)
15. [Design Decisions and Trade-offs](#15-design-decisions-and-trade-offs)
16. [Interview Q&A](#16-interview-qa)
    - [Q1. Why lock individual seats instead of the whole show?](#q1-why-lock-individual-seats-instead-of-the-whole-show)
    - [Q2. Why sort seat ids before locking?](#q2-why-sort-seat-ids-before-locking)
    - [Q3. What is the difference between a hold and a booking?](#q3-what-is-the-difference-between-a-hold-and-a-booking)
    - [Q4. The seats are already locked. Why is there a separate commit check?](#q4-the-seats-are-already-locked-why-is-there-a-separate-commit-check)
    - [Q5. Why lazy expiry instead of a timer per hold?](#q5-why-lazy-expiry-instead-of-a-timer-per-hold)
    - [Q6. Pessimistic hold or optimistic commit: when would you choose optimistic?](#q6-pessimistic-hold-or-optimistic-commit-when-would-you-choose-optimistic)
    - [Q7. Payment succeeded but the seats were lost. What happens?](#q7-payment-succeeded-but-the-seats-were-lost-what-happens)
    - [Q8. The gateway timed out. Did the charge happen?](#q8-the-gateway-timed-out-did-the-charge-happen)
    - [Q9. The server crashed after charging but before committing. Now what?](#q9-the-server-crashed-after-charging-but-before-committing-now-what)
    - [Q10. Why lock the price at hold time?](#q10-why-lock-the-price-at-hold-time)
    - [Q11. How would you implement seat locks with Redis?](#q11-how-would-you-implement-seat-locks-with-redis)
    - [Q12. And with only a relational database?](#q12-and-with-only-a-relational-database)
    - [Q13. A blockbuster opens and a million users arrive at 10:00. What breaks first and how do you protect it?](#q13-a-blockbuster-opens-and-a-million-users-arrive-at-1000-what-breaks-first-and-how-do-you-protect-it)
    - [Q14. Bots hold every seat and never pay. How do you stop it?](#q14-bots-hold-every-seat-and-never-pay-how-do-you-stop-it)
    - [Q15. How do users see near-real-time seat maps?](#q15-how-do-users-see-near-real-time-seat-maps)
    - [Q16. How would you support general admission (no seat numbers)?](#q16-how-would-you-support-general-admission-no-seat-numbers)
    - [Q17. How do you keep groups together and avoid single empty seats?](#q17-how-do-you-keep-groups-together-and-avoid-single-empty-seats)
    - [Q18. How did you prove there is no double booking?](#q18-how-did-you-prove-there-is-no-double-booking)
17. [Complexity](#17-complexity)
18. [Interview Plan (60-90 min)](#18-interview-plan-60-90-min)
19. [Project Structure and How to Run](#19-project-structure-and-how-to-run)

---

## 1. Problem Statement

Cinemas in many cities have screens with fixed seat maps. A show is one screening of a movie on one screen at a given time. Users search shows, see which seats are free, select up to N seats, hold them while paying, and receive a confirmed booking. Users can cancel and get a refund that depends on how close the show is.

## 2. Clarifying Questions

| Question | Assumption |
|---|---|
| How long is a seat held during payment? | Configurable TTL (8 minutes in the demo). |
| Partial booking if some seats are gone? | No, all-or-nothing. |
| Max seats per booking? | Configurable (6 in tests, 10 in the demo). |
| Pricing? | Per seat category per show, with optional demand-based surge. Price is locked at hold time. |
| Refunds? | 100% if 24h+ before the show, 50% if 2h+, 0% after that; no cancellation after start. |
| Can two shows overlap on a screen? | No; there is a cleaning gap between shows. |
| Payment? | External gateway with idempotency keys and refunds. |

## 3. Requirements

**Functional**
- Catalog: movies, cinemas, screens, shows; search shows by city, movie and date.
- Seat map with live availability (sold and held seats excluded).
- Hold seats (TTL, all-or-nothing), confirm with payment, cancel with refund.
- Expire abandoned holds; notify on confirm, cancel and expiry.

**Non-functional**
- **No double booking**, ever.
- **No double charge** on retries or double clicks.
- **High contention** on popular shows: no global lock, per-seat granularity.
- **Fairness:** first to lock wins; failed attempts must not leave seats stuck.

**Out of scope:** food add-ons, offers engine, seat recommendation, waiting room.

## 4. Use Case Diagram

```mermaid
flowchart LR
    user(["Customer"])
    admin(["Cinema Admin"])
    gateway(["Payment Gateway"])
    scheduler(["Scheduler"])
    subgraph system ["Movie Ticket Booking System"]
        uc1(["Search shows"])
        uc2(["View seat map"])
        uc3(["Hold seats"])
        uc4(["Pay and confirm"])
        uc5(["Cancel booking"])
        uc6(["Add movies, cinemas, shows"])
        uc7(["Expire stale holds"])
    end
    user --> uc1
    user --> uc2
    user --> uc3
    user --> uc4
    user --> uc5
    admin --> uc6
    scheduler --> uc7
    uc4 --> gateway
    uc5 --> gateway
```

## 5. Core Entities

| Entity | Responsibility |
|---|---|
| `Movie`, `Seat`, `Cinema` (records) | Immutable catalog data. |
| `Screen` | Fixed seat map, O(1) seat lookup. |
| `Show` | Screening; owns the authoritative sold-seat map (`tryCommitSeats` = unique constraint). |
| `Booking` | User's claim on seats; price locked at hold; status changed only by CAS. |
| `SeatLockProvider` | TTL holds; `InMemorySeatLockProvider` uses per-seat `compute` and rollback. |
| `PricingStrategy` | `CategoryPricingStrategy`, decorated by `DemandPricingDecorator`. |
| `RefundPolicy` | `TieredRefundPolicy` (24h / 2h tiers). |
| `PaymentGateway` | Idempotent `charge`, plus `refund`. |
| `CatalogService` | Movies, cinemas, show schedule with overlap check, search. |
| `BookingService` | Hold, confirm, cancel, expire. |
| `BookingEventListener` | Observer for e-tickets, emails, analytics. |

## 6. Class Diagram

```mermaid
classDiagram
    direction LR
    class BookingService {
        +availableSeats(showId) List
        +holdSeats(userId, showId, seatIds) Booking
        +confirm(bookingId) Booking
        +cancel(bookingId) Booking
        +expireStaleHolds() int
    }
    class CatalogService {
        +addShow(...) Show
        +searchShows(city, title, date, zone) List
    }
    class Show {
        -bookedSeats
        +tryCommitSeats(seats, bookingId) boolean
        +releaseSeats(seats, bookingId)
        +occupancy() double
    }
    class Booking {
        -AtomicReference status
        -BigDecimal amount
        -Instant holdExpiresAt
        +compareAndSetStatus(from, to) boolean
        +markConfirmed(reference)
    }
    class SeatLockProvider {
        <<interface>>
        +tryLock(showId, seatIds, owner, ttl) boolean
        +unlock(showId, seatIds, owner)
        +isHeldBy(showId, seatIds, owner) boolean
    }
    class PricingStrategy {
        <<interface>>
        +price(show, seats) BigDecimal
    }
    class RefundPolicy {
        <<interface>>
        +refundFor(paid, cancelledAt, showStart) BigDecimal
    }
    class PaymentGateway {
        <<interface>>
        +charge(idempotencyKey, userId, amount) PaymentResult
        +refund(reference, amount)
    }
    BookingService --> CatalogService
    BookingService --> SeatLockProvider
    BookingService --> PricingStrategy
    BookingService --> RefundPolicy
    BookingService --> PaymentGateway
    BookingService "1" o-- "*" Booking
    CatalogService "1" o-- "*" Show
    Show --> Movie
    Show --> Screen
    Show --> Cinema
    Screen "1" *-- "*" Seat
    Cinema "1" *-- "*" Screen
    Booking --> Show
    Booking --> "1..*" Seat
    SeatLockProvider <|.. InMemorySeatLockProvider
    PricingStrategy <|.. CategoryPricingStrategy
    PricingStrategy <|.. DemandPricingDecorator
    DemandPricingDecorator o-- PricingStrategy : wraps
    RefundPolicy <|.. TieredRefundPolicy
    PaymentGateway <|.. FakePaymentGateway
```

## 7. Sequence Diagram: Hold and Confirm

```mermaid
sequenceDiagram
    actor U as User
    participant B as BookingService
    participant L as SeatLockProvider
    participant S as Show
    participant P as PaymentGateway
    U->>B: holdSeats(user, show, [A1, A2])
    B->>S: isBooked(A1, A2)?
    B->>L: tryLock(show, [A1, A2], bookingId, 8 min)
    Note over L: lock seats in sorted order, roll back on first conflict
    L-->>B: true
    B->>S: re-check isBooked (a confirm may have just committed)
    B-->>U: Booking PENDING_PAYMENT, price locked, expires at T+8
    U->>B: confirm(bookingId)
    B->>B: CAS PENDING_PAYMENT to PAYMENT_IN_PROGRESS
    B->>L: isHeldBy(show, seats, bookingId) and not expired?
    B->>P: charge(idempotencyKey = bookingId, amount)
    P-->>B: success(reference)
    B->>L: tryLock again (extend, or fail if someone took over)
    B->>S: tryCommitSeats(seats, bookingId)
    alt seats lost during a slow payment
        B->>P: refund(reference)
        B-->>U: SeatUnavailableException, booking CANCELLED
    else committed
        B->>B: markConfirmed(reference)
        B->>L: unlock (sold map is authoritative now)
        B-->>U: Booking CONFIRMED
    end
```

## 8. State Machine Diagrams

### Booking

```mermaid
stateDiagram-v2
    [*] --> PENDING_PAYMENT : holdSeats
    PENDING_PAYMENT --> PAYMENT_IN_PROGRESS : confirm wins CAS
    PAYMENT_IN_PROGRESS --> PENDING_PAYMENT : payment declined, retry allowed
    PAYMENT_IN_PROGRESS --> CONFIRMED : charged and committed
    PAYMENT_IN_PROGRESS --> EXPIRED : hold already expired
    PAYMENT_IN_PROGRESS --> CANCELLED : seats lost, refunded
    PENDING_PAYMENT --> EXPIRED : TTL elapsed
    PENDING_PAYMENT --> CANCELLED : user cancels
    CONFIRMED --> CANCELLED : cancel before show, tiered refund
    EXPIRED --> [*]
    CANCELLED --> [*]
```

### One seat of one show

```mermaid
stateDiagram-v2
    [*] --> Available
    Available --> Held : tryLock wins
    Held --> Available : unlock, cancel, or TTL elapsed (lazy)
    Held --> Booked : tryCommitSeats
    Booked --> Available : confirmed booking cancelled
```

## 9. Activity Diagram: Confirm

```mermaid
flowchart TD
    start(["confirm(bookingId)"]) --> isConfirmed{"Already CONFIRMED?"}
    isConfirmed -- yes --> same(["Return same booking"])
    isConfirmed -- no --> cas{"CAS PENDING to PAYMENT_IN_PROGRESS"}
    cas -- lost --> busy(["Error: in progress or terminal"])
    cas -- won --> valid{"Hold unexpired and still ours?"}
    valid -- no --> expired["Mark EXPIRED, unlock"] --> expiredErr(["BookingExpiredException"])
    valid -- yes --> charge["Charge with key = bookingId"]
    charge --> ok{"Approved?"}
    ok -- no --> revert["Back to PENDING_PAYMENT, hold kept"] --> payErr(["PaymentFailedException"])
    ok -- yes --> relock{"Re-lock seats succeeded?"}
    relock -- no --> refund["Refund, CANCELLED, unlock"] --> lost(["SeatUnavailableException"])
    relock -- yes --> commit{"tryCommitSeats"}
    commit -- conflict --> refund
    commit -- ok --> confirmed["markConfirmed, unlock, notify"] --> done(["Booking CONFIRMED"])
```

## 10. Data Flow Diagram: Shows, Holds and Payments

How catalogue data, seat holds and money move through the system.

```mermaid
flowchart LR
    admin([Cinema admin]) -- "movies, cinemas, shows" --> catalog[("Catalogue: movies, cinemas, screens, shows")]
    customer([Customer]) -- "city, title, date" --> search["CatalogService.searchShows"]
    catalog --> search
    search -- "shows" --> customer
    sold[("Sold seats per show")] --> seatmap["availableSeats: neither sold nor held"]
    locks[("Seat locks with TTL, per show and seat")] --> seatmap
    seatmap -- "seat map" --> customer
    customer -- "show, seats" --> hold["BookingService.holdSeats: all seats or none"]
    hold -- "locks for the booking id" --> locks
    rules[("Category prices, demand surcharge")] --> price["PricingStrategy"]
    price -- "amount fixed at hold" --> hold
    hold -- "booking, hold expiry" --> bookings[("Bookings")]
    customer -- "booking id" --> confirm["BookingService.confirm"]
    bookings --> confirm
    confirm -- "charge, booking id as key" --> gateway([Payment gateway])
    confirm -- "seats sold" --> sold
    confirm -- "seats lost after the hold expired: refund" --> gateway
    customer -- "cancel" --> cancel["BookingService.cancel"]
    tiers[("Refund tiers by time before the show")] --> cancel
    cancel -- "refund" --> gateway
    cancel -- "seats back on sale" --> sold
    sweeper([Hold sweeper]) -- "expired holds released" --> locks
```

- The seat map combines two stores: seats already sold and seats under an unexpired hold.
- The price is computed once, at hold time, and stored on the booking; the customer pays what they saw.
- If payment succeeds after the hold has lapsed and someone else took a seat, the payment is refunded at once (compensation) instead of overbooking the seat.

## 11. Design Patterns, Principles and Best Practices

### Design patterns

| Pattern | Where | Why it fits here |
|---|---|---|
| **Strategy** | `SeatLockProvider`, `PricingStrategy`, `RefundPolicy`, `PaymentGateway` | Locking backend (memory, Redis, SQL), pricing, refund rules and payment rails vary independently of the booking workflow. |
| **Decorator** | `DemandPricingDecorator` over `CategoryPricingStrategy` | Surge, weekday discounts and offers stack on top of base category prices. |
| **Observer** | `BookingEventListener` | E-tickets, emails and analytics react to bookings without coupling. |
| **State (enum + CAS)** | `BookingStatus` | Only legal transitions succeed; the CAS doubles as a per-booking lock. |
| **Two-phase reservation** | `holdSeats`, then `confirm` | Reserve cheaply, pay, then commit: the standard inventory pattern for tickets, flights and hotels. |
| **Compensation (saga step)** | Lock rollback; automatic refund when seats were lost during payment | Undoes partial work where a distributed transaction is impossible (gateways cannot join one). |
| **Facade** | `BookingService`, `CatalogService` | Apps call one API; locks, pricing and payments stay hidden. |
| **Value object** | `Movie`, `Seat`, `SeatKey`, `SeatLock`, `PaymentResult` records | Immutable keys and snapshots, safe to share between threads. |

### Principles

| Principle | How it shows up | Why |
|---|---|---|
| **Single responsibility** | `BookingService` runs the workflow, `SeatLockProvider` only locks, `Show` owns sold seats, pricing and refunds are separate policies. | A refund-rule change cannot break seat locking. |
| **Open/closed** | New pricing or refund rule = new class; Redis locking = new `SeatLockProvider`. | Tested code stays untouched when the business adds rules. |
| **Liskov substitution** | Every `SeatLockProvider` keeps the same contract: all-or-nothing `tryLock` with a TTL, owner-checked `unlock`. | The in-memory and Redis versions are interchangeable. |
| **Interface segregation** | `SeatLockProvider` has three methods, `PaymentGateway` two (`charge`, `refund`); listener methods are `default`. | Small interfaces are easy to fake in tests and to implement for real. |
| **Dependency inversion** | `BookingService` depends on the four interfaces and a `Clock`. | Tests inject `FakePaymentGateway` and a fixed clock. |
| **Defence in depth** | TTL locks, the booking status CAS and the commit check each stop a different failure. | One layer failing (expired lock, Redis failover) never sells a seat twice. |
| **Fail fast** | Hold validates show start, duplicate and unknown seats, and the per-booking seat limit. | Bad requests never take locks. |
| **KISS** | In-memory locks for the interview; Redis or SQL behind the same interface later. | The concurrency idea is shown without infrastructure noise. |

### Best practices

| Practice | Where | Why |
|---|---|---|
| Ordered lock acquisition with rollback | Seat ids sorted before locking | No deadlock or livelock between overlapping multi-seat requests; a failure leaves nothing locked. |
| Lazy expiry | An expired lock counts as free when read | Correctness never depends on a scheduler running on time. |
| Commit before unlock; re-check after lock | `confirm`, `holdSeats` | Closes the window between "lock released" and "seat sold". |
| Idempotency key = booking id | `PaymentGateway.charge` | A retry after a timeout returns the first charge. |
| Price locked at hold | `Booking.amount` | The user pays what they saw. |
| Domain exceptions | `SeatUnavailableException`, `BookingExpiredException`, `PaymentFailedException` | Callers react to each business failure specifically. |
| Injected `Clock` | TTLs, refund tiers, show-start checks | Deterministic tests for time-dependent rules. |
| Race tests | 100 virtual threads for one seat | Proves exactly one winner and exactly one charge. |

## 12. Concurrency and Thread Safety

Three independent layers, each enough to stop a different failure:

| Layer | Mechanism | Stops |
|---|---|---|
| 1. TTL seat locks | `ConcurrentHashMap.compute` per seat; sorted acquisition; rollback on conflict | Two users holding the same seat. Failed multi-seat attempts leave nothing behind. |
| 2. Booking status CAS | `PENDING_PAYMENT -> PAYMENT_IN_PROGRESS` | Double click on pay, two tabs confirming the same booking. |
| 3. Commit check | `Show.tryCommitSeats` (`putIfAbsent`, all-or-nothing) | Selling a seat twice even if a lock expired mid-payment (the database UNIQUE constraint in production). |

Other details:
- **Lazy expiry:** an expired lock counts as free the moment it expires. The scheduler (`expireStaleHolds`) only tidies statuses and memory; correctness never waits for it.
- **Commit before unlock** on confirm, and **re-check after lock** on hold: a new holder that grabs a lock right after unlock always sees the seat as sold.
- **Sorted lock order:** two users asking for `[A2, A3]` and `[A3, A2]` both start at `A2`, so one wins outright instead of both failing each other (livelock).
- **Payment idempotency:** booking id is the idempotency key, so a retry after a timeout returns the first charge.
- Tested with 100 virtual threads racing for one seat: exactly one winner, exactly one charge.

## 13. Edge Cases and Cross-Questions

| # | Interviewer asks | Answer | Code / test |
|---|---|---|---|
| 1 | Two users click the same seat at the same millisecond. | Per-seat atomic `compute`; one owns the lock, the other gets `SeatUnavailableException`. | `onlyOneOfManyConcurrentUsersGetsTheSameSeat` |
| 2 | User A wants A1+A2, user B wants A2+A3. | All-or-nothing: B fails and rolls back, so A3 stays free for others. | `overlappingMultiSeatRequestsAreAllOrNothing` |
| 3 | User closes the tab after holding seats. | TTL; expired locks are free immediately (lazy), and the scheduler marks the booking EXPIRED. | `expiredHoldReleasesSeatAndCannotBeConfirmed`, `schedulerMarksStaleHoldsExpired` |
| 4 | Hold expires while the user is on the bank page and someone else buys the seat. | After payment we re-lock and commit; the commit fails, so we refund automatically and cancel. | `seatsLostDuringSlowPaymentAreRefunded` |
| 5 | User double-clicks Pay or retries after a timeout. | Status CAS plus idempotency key = booking id; second call returns the same booking, one charge. | `confirmIsIdempotent` |
| 6 | Card declined. | Booking goes back to `PENDING_PAYMENT`; the hold remains until TTL so the user can retry. | `declinedPaymentKeepsHoldSoUserCanRetry` |
| 7 | Gateway timed out: did the charge happen? | Retry with the same key (safe). A reconciliation job queries the gateway for bookings stuck in `PAYMENT_IN_PROGRESS` and either confirms or refunds. | Section 14 |
| 8 | Price changes between hold and payment (surge kicked in). | Price is locked on the booking at hold time. | `Booking.amount` |
| 9 | Cancel 3 hours before the show. | Tiered refund: 50%. After the show starts: rejected. Seats return to inventory. | `cancellationRefundDependsOnLeadTime` |
| 10 | Booking for a show that already started. | Rejected at hold. | `rejectsInvalidRequests` |
| 11 | Duplicate seat ids, unknown seat, 50 seats in one request. | Validation errors; max seats per booking is configurable. | `rejectsInvalidRequests` |
| 12 | Admin schedules two shows that overlap on one screen. | TreeMap floor/ceiling check including a cleaning gap, O(log n). | `catalogRejectsOverlappingShowsOnSameScreen` |
| 13 | Bots hold all seats of a premiere and never pay. | Max seats per booking, max active holds per user/device, rate limiting, CAPTCHA; short TTL limits damage. | Extension |
| 14 | Server crashes after charging but before committing. | Payment row keyed by booking id is written first (outbox). On restart, a recovery job finishes the commit or refunds. | Section 14 |
| 15 | Cinema cancels a show. | Bulk job: mark show cancelled, refund every confirmed booking 100%, notify through listeners. | Extension |
| 16 | A seat breaks before the show. | Block the seat (same idea as a permanent lock); affected booking gets moved or refunded. | Extension |
| 17 | Users leave single empty seats between groups. | Seat-gap validation rule in `holdSeats` (reject selections that strand a single seat). | Extension |
| 18 | A blockbuster opens and 1M users arrive at 10:00. | Virtual waiting room (queue tokens), cached seat maps with short TTL, Redis locks sharded by show id, database as final arbiter. | Section 14 |
| 19 | Redis node with the locks fails over and loses keys. | Locks are only an optimisation; the database unique constraint on `(show_id, seat_id)` still prevents double selling. Use fencing tokens if a lock must be strict. | Section 14 |
| 20 | Clocks differ across servers. | Lock expiry is decided by one authority (Redis server time / DB `now()`), not by app server clocks. | Section 14 |

## 14. Scaling to Production

**API**

```
GET  /cities/{city}/shows?movie=...&date=...             -> shows
GET  /shows/{showId}/seats                               -> seat map with status
POST /shows/{showId}/holds        {seatIds}              -> 201 Booking (PENDING_PAYMENT, expiresAt)
POST /bookings/{bookingId}/confirm   Idempotency-Key     -> Booking (CONFIRMED)
POST /bookings/{bookingId}/cancel                        -> Booking (CANCELLED, refund)
```

**Schema**

```sql
CREATE TABLE show_seat (
    show_id         BIGINT,
    seat_id         VARCHAR,
    status          VARCHAR NOT NULL,        -- AVAILABLE | HELD | BOOKED
    hold_owner      VARCHAR,
    hold_expires_at TIMESTAMPTZ,
    booking_id      VARCHAR,
    PRIMARY KEY (show_id, seat_id)
);

-- Hold N seats atomically in one statement; succeed only if exactly N rows changed.
UPDATE show_seat
   SET status = 'HELD', hold_owner = :bookingId, hold_expires_at = now() + interval '8 minutes'
 WHERE show_id = :showId
   AND seat_id = ANY(:seatIds)
   AND (status = 'AVAILABLE' OR (status = 'HELD' AND hold_expires_at < now()));
-- if row_count <> :n then ROLLBACK
```

**Distributed shape**
- Seat holds in Redis: `SET seat:{show}:{seat} {bookingId} NX PX 480000`; multi-seat hold as one Lua script (atomic all-or-nothing). Key prefix by show id keeps one show on one shard.
- PostgreSQL is the source of truth for sold seats (`show_seat` primary key).
- Payment saga: hold, charge, commit; compensation is refund plus release. An outbox table publishes `BookingConfirmed` to Kafka for e-tickets and notifications.
- Read path: seat maps cached per show for 1-2 seconds; availability may be slightly stale, the hold call is authoritative.
- Expiry: Redis TTL plus a delay queue to flip booking rows to EXPIRED.

## 15. Design Decisions and Trade-offs

No design is best in every setting. Each row records what this solution chose, what else was considered, why the choice fits these requirements, and what it costs or when the alternative wins.

### Inventory and locking

| Decision | Chosen | Alternatives | Why | Cost / when the alternative wins |
|---|---|---|---|---|
| Lock granularity | Per seat (`ConcurrentHashMap.compute`) | `synchronized` per show; per row | Users picking different seats of a premiere never block each other | Multi-seat needs ordering and rollback; a per-show lock is simpler and fine for small venues |
| Multi-seat atomicity | Sorted acquisition with rollback | One Lua script in Redis; one SQL `UPDATE` with a row-count check | Works with any lock store; no livelock | Partial locks exist for microseconds before rollback; in Redis the script is cleaner |
| Hold model | Pessimistic TTL hold during payment | Optimistic: check availability only at commit | Users never lose seats after typing card details | Abandoned holds block seats until the TTL; bots can hoard (mitigated by limits) |
| Expiry | Lazy at read time; the scheduler only tidies | Scheduler-driven expiry only | Correct even when the scheduler lags | Booking statuses look PENDING until the tidy-up runs |
| Final arbiter | Commit check on the show (`putIfAbsent`, all-or-nothing) | Trust the locks | Locks can expire mid-payment or vanish in a Redis failover | Rare refunds when the commit fails |
| Booking concurrency | Status CAS `PENDING_PAYMENT -> PAYMENT_IN_PROGRESS` | `synchronized` per booking | Duplicate clicks get an immediate answer | The caller must handle "already in progress" |

### Payments

| Decision | Chosen | Alternatives | Why | Cost / when the alternative wins |
|---|---|---|---|---|
| Declined card | Keep the hold until the TTL | Release immediately | Most users retry with another card | Seats stay blocked a little longer |
| Gateway timeout | Retry with the same idempotency key; reconciliation job for stuck bookings | Treat as failure; retry with a new key | Never double charges; unknown outcomes are resolved | Needs a reconciliation process |
| Seats lost during a slow payment | Automatic refund (compensation) | Two-phase commit across gateway and database | Gateways do not take part in 2PC; sagas are the industry pattern | User sees "payment refunded"; rare with a sensible TTL |
| Price | Locked at hold | Re-price at confirm | Predictable for the user | Small revenue loss if surge starts during the hold |

### Catalog and policies

| Decision | Chosen | Alternatives | Why | Cost / when the alternative wins |
|---|---|---|---|---|
| Overlapping shows | `TreeMap` floor/ceiling per screen with a cleaning gap | Scan all shows; database exclusion constraint | O(log n) and exact | In production use `EXCLUDE USING gist` on a time range |
| Pricing | Category price + demand decorator | Fixed price per seat | Supports surge, weekday deals and offers | More moving parts |
| Refunds | Tiered by lead time | No refunds; flat fee | Common product rule; a strategy makes it swappable | Disputes are a product question, not a code one |

## 16. Interview Q&A

Follow-up questions an interviewer typically asks once the design is on the board. Try answering before reading the answer.

### Locking and inventory

#### Q1. Why lock individual seats instead of the whole show?

A show lock serialises every user of a premiere, even those choosing seats on opposite sides of the hall. Per-seat locks let unrelated bookings proceed in parallel. The price is complexity for multi-seat requests: ordered acquisition and rollback.

#### Q2. Why sort seat ids before locking?

User A asks for [A2, A3] and B for [A3, A2]. Without an order, A locks A2, B locks A3, and both fail (or wait forever with blocking locks). With a global order both start at A2: one wins outright, the other fails fast and rolls back.

#### Q3. What is the difference between a hold and a booking?

A hold is a temporary, expiring claim on seats (the lock). A booking is the business record that moves through `PENDING_PAYMENT`, `CONFIRMED`, `CANCELLED` or `EXPIRED`. Seats are sold only when `confirm` commits them to the show.

#### Q4. The seats are already locked. Why is there a separate commit check?

Locks are an optimisation, not the source of truth. A hold can expire while the user is on the bank page, or a Redis failover can drop lock keys. The commit check (in production, the `(show_id, seat_id)` primary key) guarantees a seat is sold once whatever happened to the locks.

#### Q5. Why lazy expiry instead of a timer per hold?

The lock carries `expiresAt`; any read after that instant treats it as free. Correctness does not depend on a background job running on time; the scheduler only updates booking statuses and frees memory.

#### Q6. Pessimistic hold or optimistic commit: when would you choose optimistic?

When contention is low or seats are interchangeable: general admission, small venues, or "best available" assignment at payment time. Optimistic avoids blocked inventory, but some users fail at the very end, which is poor UX for hand-picked seats.

### Payments and failures

#### Q7. Payment succeeded but the seats were lost. What happens?

`confirm` re-locks and tries to commit; the commit fails because someone bought a seat after the hold expired. The service refunds automatically and cancels the booking: a compensating action instead of a distributed transaction.

#### Q8. The gateway timed out. Did the charge happen?

Unknown. Retrying with the same idempotency key (the booking id) is safe: the gateway returns the first result if it already charged. Bookings stuck in `PAYMENT_IN_PROGRESS` are reconciled by a job that asks the gateway and either confirms or refunds.

#### Q9. The server crashed after charging but before committing. Now what?

Write a payment record keyed by booking id before calling the gateway (outbox). A recovery job finds payments without a confirmed booking and finishes the commit, or refunds if the seats are gone.

#### Q10. Why lock the price at hold time?

The user agreed to a price on the seat map. Re-pricing at confirm would surprise them if demand pricing changed during checkout. The cost is a small revenue loss during sudden surges.

### Scale and abuse

#### Q11. How would you implement seat locks with Redis?

`SET seat:{show}:{seat} {bookingId} NX PX 480000` per seat; a multi-seat hold runs as one Lua script so it is atomic. A hash tag on the show id keeps all seats of a show on one shard. Release only if the value still equals your booking id (another small script).

#### Q12. And with only a relational database?

One statement: `UPDATE show_seat SET status='HELD', ... WHERE show_id=? AND seat_id = ANY(?) AND (status='AVAILABLE' OR hold_expires_at < now())`, committed only if the updated row count equals the number of seats requested.

#### Q13. A blockbuster opens and a million users arrive at 10:00. What breaks first and how do you protect it?

Seat-map reads and the lock store for that one show. Put a virtual waiting room in front (admit users in batches), cache seat maps for 1-2 seconds, keep holds in Redis sharded by show, and let the database be the final arbiter. Rate-limit holds per user and device.

#### Q14. Bots hold every seat and never pay. How do you stop it?

Max seats per booking, max active holds per user or device, short TTLs, CAPTCHA on suspicious traffic and rate limits. Each hold costs an attacker only one TTL's worth of inventory.

#### Q15. How do users see near-real-time seat maps?

Serve a cached map with a short TTL and push changes (WebSocket or server-sent events) when seats are held or sold. The hold call is authoritative; a stale map only costs a "seat just taken" message.

### Extensions and testing

#### Q16. How would you support general admission (no seat numbers)?

Inventory becomes a counter per show. A hold decrements it atomically (CAS, or `UPDATE ... SET available = available - n WHERE available >= n`) with a TTL record that gives it back; confirm and refunds work the same way.

#### Q17. How do you keep groups together and avoid single empty seats?

A validation rule in `holdSeats` rejects selections that leave an isolated seat in a row, and a "best available" search scans rows for contiguous blocks.

#### Q18. How did you prove there is no double booking?

100 virtual threads wait on a latch and then try to hold the same seat: exactly one succeeds and exactly one charge is made. Other tests cover overlapping multi-seat requests, expiry during payment and idempotent confirm.

## 17. Complexity

| Operation | Time |
|---|---|
| `holdSeats` (k seats) | O(k log k) sort + O(k) map operations |
| `confirm` | O(k) |
| `availableSeats` | O(S) seats of the screen |
| `addShow` | O(log n) shows on the screen |
| `searchShows` | O(total shows) here; indexed by (city, movie, date) in production |
| `expireStaleHolds` | O(pending bookings); a delay queue makes it O(expired · log n) |

## 18. Interview Plan (60-90 min)

| Minutes | Focus |
|---|---|
| 0-5 | Clarify: hold TTL, partial bookings, refunds, payment, scale. |
| 5-12 | Requirements and use cases. |
| 12-25 | Entities: Movie, Cinema, Screen, Seat, Show, Booking; class diagram. |
| 25-50 | Code: `holdSeats`, lock provider, `confirm`, `cancel`. |
| 50-65 | Concurrency: same seat race, overlapping requests, expiry mid-payment, idempotency. |
| 65-80 | Edge cases from section 13. |
| 80-90 | Production: SQL hold statement, Redis + Lua, saga and outbox, waiting room. |

## 19. Project Structure and How to Run

```
movie-ticket-booking-system/
├── src/main/java/com/lld/movieticket/
│   ├── MovieTicketBookingDemo.java
│   ├── model/      Movie, Seat, SeatCategory, Screen, Cinema, Show, Booking, BookingStatus
│   ├── lock/       SeatLockProvider, InMemorySeatLockProvider
│   ├── pricing/    PricingStrategy, CategoryPricingStrategy, DemandPricingDecorator, RefundPolicy, TieredRefundPolicy
│   ├── payment/    PaymentGateway, FakePaymentGateway, PaymentResult
│   ├── service/    CatalogService, BookingService, BookingEventListener
│   └── exception/  BookingException, SeatUnavailableException, BookingExpiredException, PaymentFailedException
└── src/test/java/com/lld/movieticket/
    ├── BookingServiceTest.java
    └── support/MutableClock.java
```

```bash
mvn -pl movie-ticket-booking-system test
mvn -q -pl movie-ticket-booking-system compile exec:java
```
