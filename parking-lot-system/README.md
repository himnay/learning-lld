# Parking Lot System

> Design a multi-floor parking lot that issues tickets at entry gates, assigns the best spot for each vehicle, charges at exit gates and stays correct when many gates run at the same time.

Classic LLD round question. It looks simple, so the interviewer spends most of the time on **extensibility** (new vehicle types, pricing rules) and **concurrency** (two gates, one spot).

---

## Table of Contents

1. [Problem Statement](#1-problem-statement)
2. [Clarifying Questions](#2-clarifying-questions)
3. [Requirements](#3-requirements)
4. [Use Case Diagram](#4-use-case-diagram)
5. [Core Entities](#5-core-entities)
6. [Class Diagram](#6-class-diagram)
7. [Sequence Diagrams](#7-sequence-diagrams)
8. [State Machine Diagrams](#8-state-machine-diagrams)
9. [Activity Diagram: Spot Allocation](#9-activity-diagram-spot-allocation)
10. [Data Flow Diagram: Tickets, Tariffs and Payments](#10-data-flow-diagram-tickets-tariffs-and-payments)
11. [Design Patterns, Principles and Best Practices](#11-design-patterns-principles-and-best-practices)
12. [Concurrency and Thread Safety](#12-concurrency-and-thread-safety)
13. [Edge Cases and Cross-Questions](#13-edge-cases-and-cross-questions)
14. [Scaling to Production](#14-scaling-to-production)
15. [Design Decisions and Trade-offs](#15-design-decisions-and-trade-offs)
16. [Interview Q&A](#16-interview-qa)
    - [Q1. Why is `VehicleType` an enum with a compatibility list instead of a `Vehicle` class hierarchy?](#q1-why-is-vehicletype-an-enum-with-a-compatibility-list-instead-of-a-vehicle-class-hierarchy)
    - [Q2. Why not make `ParkingLot` a singleton?](#q2-why-not-make-parkinglot-a-singleton)
    - [Q3. What is the source of truth for free spots: the counters or the pools?](#q3-what-is-the-source-of-truth-for-free-spots-the-counters-or-the-pools)
    - [Q4. Why a `ConcurrentSkipListSet` and not a `PriorityQueue` or `ConcurrentLinkedQueue`?](#q4-why-a-concurrentskiplistset-and-not-a-priorityqueue-or-concurrentlinkedqueue)
    - [Q5. Two cars race for the last spot. Walk me through it.](#q5-two-cars-race-for-the-last-spot-walk-me-through-it)
    - [Q6. If `pollFirst()` is atomic, why is there also a CAS on the spot?](#q6-if-pollfirst-is-atomic-why-is-there-also-a-cas-on-the-spot)
    - [Q7. How do you stop two exit gates from charging the same ticket?](#q7-how-do-you-stop-two-exit-gates-from-charging-the-same-ticket)
    - [Q8. Why are declined payments not cached by the idempotency layer?](#q8-why-are-declined-payments-not-cached-by-the-idempotency-layer)
    - [Q9. The interviewer prefers locks. How do you defend lock-free?](#q9-the-interviewer-prefers-locks-how-do-you-defend-lock-free)
    - [Q10. Why store the tariff version on the ticket?](#q10-why-store-the-tariff-version-on-the-ticket)
    - [Q11. Surge is applied at exit. Isn't that unfair?](#q11-surge-is-applied-at-exit-isnt-that-unfair)
    - [Q12. How would you add monthly passes or validated (stamped) parking?](#q12-how-would-you-add-monthly-passes-or-validated-stamped-parking)
    - [Q13. How would you charge for EV charging?](#q13-how-would-you-charge-for-ev-charging)
    - [Q14. How would you add reservations?](#q14-how-would-you-add-reservations)
    - [Q15. How does this change for a city-wide system with 1,000 lots?](#q15-how-does-this-change-for-a-city-wide-system-with-1000-lots)
    - [Q16. What happens when a gate loses connectivity?](#q16-what-happens-when-a-gate-loses-connectivity)
    - [Q17. How did you test the concurrency claims?](#q17-how-did-you-test-the-concurrency-claims)
    - [Q18. What would you cut if the interviewer said "one gate, 50 spots"?](#q18-what-would-you-cut-if-the-interviewer-said-one-gate-50-spots)
17. [Complexity](#17-complexity)
18. [Interview Plan (60-90 min)](#18-interview-plan-60-90-min)
19. [Project Structure and How to Run](#19-project-structure-and-how-to-run)

---

## 1. Problem Statement

A parking lot has several floors. Each floor has spots of different sizes (motorcycle, compact, large, EV with charger). Vehicles (motorcycle, car, electric car, truck) enter through one of several entry gates, receive a ticket bound to a spot, and leave through an exit gate after paying a fee that depends on the vehicle type and the time spent. Display boards show free spots per floor.

## 2. Clarifying Questions

| Question | Assumption used here |
|---|---|
| Does the system assign a spot, or do drivers park anywhere? | System assigns a spot (stronger design question). |
| Which vehicle fits where? | Bike: bike, compact, large. Car: compact, large. EV: EV, compact, large. Truck: large only. |
| How is the fee computed? | Per started hour per vehicle type, free grace period, daily cap, optional surge. |
| Payment methods? | Cash, card, UPI. Card/UPI go through an external gateway. |
| How many gates? | Many entry and exit gates running in parallel. |
| Lost tickets? | Look up by plate, charge at least a flat penalty. |
| Can rates change during the day? | Yes; a car pays the tariff in force when it entered. |
| Reservations, monthly passes? | Out of scope for the code, covered as extensions. |

## 3. Requirements

**Functional**
- Issue a ticket at entry and assign the best-fitting free spot.
- Reject entry when no compatible spot is free, or when the same plate is already inside.
- Quote the fee at the exit gate, take payment, free the spot.
- Pluggable spot allocation and pricing; tariff changes apply to new entries only.
- Lost-ticket checkout, spot maintenance (block / unblock), live availability boards.

**Non-functional**
- **Correctness under concurrency:** one spot never goes to two vehicles; one ticket is never charged twice.
- **Low latency at gates:** no global lock; claiming a spot is O(log n).
- **Testability:** time is injected (`java.time.Clock`), money is `BigDecimal`.
- **Extensibility:** new vehicle types, pricing rules or payment methods without editing core classes.

**Out of scope:** physical sensors, ANPR cameras, reservations, multi-lot federation.

## 4. Use Case Diagram

```mermaid
flowchart LR
    driver(["Driver"])
    admin(["Admin or Attendant"])
    gateway(["Payment Gateway"])
    subgraph system ["Parking Lot System"]
        uc1(["Get ticket at entry"])
        uc2(["See free spots on board"])
        uc3(["Pay and exit"])
        uc4(["Exit with lost ticket"])
        uc5(["Add floors and spots"])
        uc6(["Change tariff"])
        uc7(["Block or unblock a spot"])
    end
    driver --> uc1
    driver --> uc2
    driver --> uc3
    driver --> uc4
    admin --> uc5
    admin --> uc6
    admin --> uc7
    uc3 --> gateway
    uc4 --> gateway
```

## 5. Core Entities

| Entity | Responsibility |
|---|---|
| `Vehicle` (record) | Plate (normalised) and `VehicleType`. |
| `VehicleType` / `SpotType` | Compatibility table: which spot types a vehicle fits, best fit first. |
| `ParkingSpot` | One bay. Occupant held in an `AtomicReference` so claiming is a CAS. |
| `ParkingFloor` | Per-type pool of free spots ordered by distance (`ConcurrentSkipListSet`) plus O(1) counters. |
| `Ticket` | Entry record: vehicle, spot, entry time, tariff version, status (CAS-driven). |
| `Receipt` (record) | Immutable proof of payment; returned again on retries. |
| `ParkingLot` | Facade: park, quote, checkout, lost ticket, tariffs, maintenance, listeners. |
| `EntranceGate` / `ExitGate` | Physical terminals; thin wrappers over the facade. |
| `SpotAllocationStrategy` | `BestFitStrategy`, `LeastOccupiedFloorStrategy`. |
| `PricingStrategy` | `HourlyPricingStrategy`, wrapped by `SurgePricingDecorator`. |
| `PaymentProcessor` | `CashPaymentProcessor`, `GatewayPaymentProcessor` (idempotent per key). |
| `ParkingEventListener` | Observer; `DisplayBoard` is an event-fed read model. |

## 6. Class Diagram

```mermaid
classDiagram
    direction LR
    class ParkingLot {
        -floors
        -tariffs
        -activeByPlate
        +park(Vehicle) Ticket
        +quote(String) BigDecimal
        +checkout(String, PaymentMode) Receipt
        +checkoutLostTicket(String, PaymentMode) Receipt
        +updatePricingStrategy(PricingStrategy) int
        +markSpotOutOfService(int, String)
    }
    class ParkingFloor {
        -freeSpots
        -freeCount
        +claimNearest(SpotType, Vehicle) Optional
        +release(ParkingSpot, Vehicle)
        +markOutOfService(String) boolean
        +returnToService(String) boolean
    }
    class ParkingSpot {
        -String id
        -SpotType type
        -AtomicReference occupant
        +tryOccupy(Vehicle) boolean
        +release(Vehicle)
    }
    class Ticket {
        -String id
        -Instant entryTime
        -int tariffVersion
        -AtomicReference status
        +compareAndSetStatus(TicketStatus, TicketStatus) boolean
        +markPaid(Receipt)
    }
    class Vehicle {
        <<record>>
        +String licensePlate
        +VehicleType type
    }
    class SpotAllocationStrategy {
        <<interface>>
        +allocate(List, Vehicle) Optional
    }
    class PricingStrategy {
        <<interface>>
        +calculateFee(VehicleType, Instant, Instant) BigDecimal
    }
    class PaymentProcessor {
        <<interface>>
        +pay(String idempotencyKey, BigDecimal) PaymentResult
    }
    class ParkingEventListener {
        <<interface>>
        +onVehicleParked(Ticket)
        +onVehicleExited(Ticket, Receipt)
    }
    ParkingLot "1" *-- "1..*" ParkingFloor
    ParkingFloor "1" *-- "1..*" ParkingSpot
    ParkingLot "1" o-- "*" Ticket
    Ticket --> ParkingSpot
    Ticket --> Vehicle
    ParkingLot --> SpotAllocationStrategy
    ParkingLot --> PricingStrategy
    ParkingLot --> PaymentProcessor
    ParkingLot --> ParkingEventListener
    SpotAllocationStrategy <|.. BestFitStrategy
    SpotAllocationStrategy <|.. LeastOccupiedFloorStrategy
    PricingStrategy <|.. HourlyPricingStrategy
    PricingStrategy <|.. SurgePricingDecorator
    SurgePricingDecorator o-- PricingStrategy : wraps
    PaymentProcessor <|.. CashPaymentProcessor
    PaymentProcessor <|.. GatewayPaymentProcessor
    ParkingEventListener <|.. DisplayBoard
    EntranceGate --> ParkingLot
    ExitGate --> ParkingLot
```

## 7. Sequence Diagrams

### Entry

```mermaid
sequenceDiagram
    actor D as Driver
    participant G as EntranceGate
    participant L as ParkingLot
    participant S as SpotAllocationStrategy
    participant F as ParkingFloor
    participant P as ParkingSpot
    D->>G: arrive with vehicle
    G->>L: park(vehicle)
    L->>S: allocate(floors, vehicle)
    loop each compatible spot type, best fit first
        S->>F: claimNearest(type, vehicle)
        F->>F: pollFirst() removes nearest free spot atomically
        F->>P: tryOccupy(vehicle) CAS
        P-->>F: true
    end
    S-->>L: spot
    L->>L: activeByPlate.putIfAbsent(plate, ticket)
    alt plate already inside
        L->>F: release(spot) compensation
        L-->>G: VehicleAlreadyParkedException
    else first entry
        L-->>G: Ticket (spot, entry time, tariff version)
        L-)L: notify listeners (DisplayBoard)
    end
```

### Exit

```mermaid
sequenceDiagram
    actor D as Driver
    participant X as ExitGate
    participant L as ParkingLot
    participant T as Ticket
    participant PS as PricingStrategy
    participant PP as PaymentProcessor
    participant F as ParkingFloor
    D->>X: insert ticket
    X->>L: checkout(ticketId, CARD)
    alt ticket already PAID
        L-->>X: original Receipt (idempotent retry)
    else ticket ACTIVE
        L->>T: CAS ACTIVE to PROCESSING
        L->>PS: calculateFee(type, entry, now) with the ticket's tariff
        PS-->>L: amount
        L->>PP: pay(idempotencyKey = ticketId, amount)
        alt declined
            PP-->>L: failure
            L->>T: CAS PROCESSING to ACTIVE
            L-->>X: PaymentFailedException (driver may retry)
        else approved
            PP-->>L: reference
            L->>T: markPaid(receipt)
            L->>F: release(spot)
            L-->>X: Receipt
            X-->>D: open barrier
        end
    end
```

## 8. State Machine Diagrams

### Ticket

```mermaid
stateDiagram-v2
    [*] --> ACTIVE : park
    ACTIVE --> PROCESSING : checkout wins the CAS
    PROCESSING --> ACTIVE : payment declined or error
    PROCESSING --> PAID : payment approved
    PAID --> PAID : retried checkout returns same receipt
    PAID --> [*]
```

### Parking spot

```mermaid
stateDiagram-v2
    [*] --> Free
    Free --> Occupied : claimNearest and CAS
    Occupied --> Free : checkout releases it
    Free --> OutOfService : markOutOfService
    Occupied --> OccupiedBlocked : markOutOfService
    OccupiedBlocked --> OutOfService : car leaves, spot stays out of the pool
    OccupiedBlocked --> Occupied : returnToService
    OutOfService --> Free : returnToService
```

## 9. Activity Diagram: Spot Allocation

```mermaid
flowchart TD
    start(["Vehicle at entry gate"]) --> dup{"Plate already inside?"}
    dup -- yes --> reject(["Reject: already parked"])
    dup -- no --> type["Next compatible spot type, smallest first"]
    type --> floor["Next floor in strategy order"]
    floor --> poll{"pollFirst on free pool"}
    poll -- empty --> moreFloors{"More floors?"}
    moreFloors -- yes --> floor
    moreFloors -- no --> moreTypes{"More spot types?"}
    moreTypes -- yes --> type
    moreTypes -- no --> full(["Reject: ParkingFullException"])
    poll -- got spot --> oos{"Out of service?"}
    oos -- yes --> poll
    oos -- no --> cas{"CAS occupy"}
    cas -- lost --> poll
    cas -- won --> ticket["Create ticket with current tariff version"]
    ticket --> register{"putIfAbsent plate"}
    register -- already present --> compensate["Release the spot"] --> reject
    register -- ok --> notify["Notify listeners"] --> done(["Hand ticket to driver"])
```

## 10. Data Flow Diagram: Tickets, Tariffs and Payments

How a car's data moves from the entrance to the exit: what each step reads, what it writes and where it is kept.

```mermaid
flowchart LR
    car([Car at the entrance]) -- "plate, vehicle type" --> park["ParkingLot.park via EntranceGate"]
    floors[("Floors: free-spot pools per spot type")] -- "free spots" --> alloc["SpotAllocationStrategy: best fit or least occupied floor"]
    alloc -- "spot claimed by CAS" --> park
    park -- "one ticket per plate" --> active[("Active tickets by plate")]
    tariffs[("Tariff versions")] -- "version live at entry" --> park
    park -- "ticket: spot, entry time, tariff version" --> tickets[("Tickets")]
    park -- "parked event" --> boards["Display boards: free spots per floor"]
    driver([Driver at the exit]) -- "ticket id, or plate if lost" --> settle["ParkingLot.checkout via ExitGate"]
    tickets --> settle
    active -- "lost ticket: find by plate" --> settle
    tariffs -- "the ticket's own version" --> fee["Fee: hourly after grace, daily cap, surge by occupancy"]
    settle --> fee
    fee -- "amount" --> pay["PaymentProcessor: cash or card, ticket id as idempotency key"]
    pay -- "payment reference" --> receipt["Receipt"]
    receipt -- "ticket PAID" --> tickets
    receipt -- "spot freed" --> floors
    receipt -- "exited event" --> boards
```

- The ticket stores the tariff version that was live at entry, so a price change at noon never re-prices a car that came in at nine.
- The ticket id is the payment idempotency key, so a retried payment at a flaky exit gate returns the first receipt instead of charging twice.
- A lost ticket is found through the plate index and charged at least the flat lost-ticket fee.

## 11. Design Patterns, Principles and Best Practices

### Design patterns

| Pattern | Where | Why it fits here |
|---|---|---|
| **Strategy** | `SpotAllocationStrategy` (`BestFitStrategy`, `LeastOccupiedFloorStrategy`), `PricingStrategy`, `PaymentProcessor` | Allocation, tariffs and payment rails change independently of the parking workflow; each is swapped by injecting a different object. |
| **Decorator** | `SurgePricingDecorator` | Adds surge on top of any base tariff; rules stack (surge, weekend, member discount) without a subclass per combination. |
| **Observer** | `ParkingEventListener`, `DisplayBoard` | Boards, analytics and billing react to park and exit events; the lot does not know they exist. |
| **Builder** | `ParkingLot.Builder` | Many collaborators, some optional; validation happens once in `build()`. |
| **Facade** | `ParkingLot` | Gates call one object; floors, pools, strategies and payments stay hidden. |
| **Factory method** | `ParkingFloor.of(...)`, `HourlyPricingStrategy.standard()` | Named constructors for common setups keep tests and the demo readable. |
| **Value object** | `Vehicle`, `Receipt`, `PaymentResult` records | Immutable, compared by value, safe to share between threads. |

**Deliberately not used: Singleton.** A singleton `ParkingLot` hides its dependencies, shares state between tests and breaks as soon as one service manages two lots. One instance is built and injected instead.

### Principles

| Principle | How it shows up | Why |
|---|---|---|
| **Single responsibility** | `ParkingFloor` owns spot pools, `ParkingLot` owns the ticket workflow, strategies own policy, `DisplayBoard` owns presentation. | A pricing change never touches allocation code. |
| **Open/closed** | New vehicle type = enum entry with its compatibility list; new pricing rule = new decorator; new allocation rule = new strategy. | Features are added as new code instead of edits to tested code. |
| **Liskov substitution** | Every `SpotAllocationStrategy` returns a claimed spot or nothing; every `PricingStrategy` returns a non-negative fee for a valid interval. | The lot uses any implementation without special cases. |
| **Interface segregation** | `ParkingEventListener` methods are `default`. | A board implements only the events it shows. |
| **Dependency inversion** | `ParkingLot` depends on interfaces; implementations arrive through the builder. | Tests inject fakes (declining gateway, fixed clock); production injects real adapters. |
| **Composition over inheritance** | Surge wraps a tariff instead of a `SurgeHourlyPricingStrategy` subclass. | Rules combine at runtime in any order. |
| **Fail fast** | The builder and entities validate input; unknown tickets and exit-before-entry are rejected. | Bad input stops at the boundary instead of corrupting state later. |
| **KISS / YAGNI** | Reservations, sensors and multi-lot routing are listed as extensions, not built. | Interview time goes to the hard parts: allocation races and payments. |

### Best practices

| Practice | Where | Why |
|---|---|---|
| Immutable value objects (records) | `Vehicle`, `Receipt`, `PaymentResult` | No defensive copies or locks needed when shared. |
| Domain exception hierarchy | `ParkingException` and subclasses (`ParkingFullException`, `InvalidTicketException`, ...) | Callers handle each business failure specifically; messages mean something to the gate. |
| Injected `Clock`, `Instant` for time | `ParkingLot`, pricing | Deterministic tests; durations are immune to DST and time-zone changes. |
| `BigDecimal` with explicit rounding | Pricing | No binary floating-point errors in money. |
| Idempotency key per payment | `GatewayPaymentProcessor`, keyed by ticket id | A retry after a timeout never charges twice. |
| Lock-free structures over coarse locks | `ConcurrentSkipListSet`, `AtomicReference`, `AtomicInteger` | Correct under contention without one global bottleneck. |
| Compensation instead of nested locks | Duplicate plate: the loser releases the spot it claimed | Each step stays atomic and lock-free. |
| Isolated observers | `CopyOnWriteArrayList`, try/catch per listener | A broken display board cannot stop cars from entering. |
| Tests as the specification | 16 tests, one per rule, including a 200-thread race | Every row of the edge-case table points at a test. |

## 12. Concurrency and Thread Safety

| Shared state | Technique | Guarantee |
|---|---|---|
| Free spots per floor and type | `ConcurrentSkipListSet.pollFirst()` | Atomic remove-nearest; two threads never get the same spot. O(log n), lock-free. |
| Spot occupant | `AtomicReference.compareAndSet(null, vehicle)` | Second guard; release checks the expected vehicle. |
| Free counters | `AtomicInteger`, changed only on a successful pool add/remove/poll | Counter cannot drift from the pool. |
| One active ticket per plate | `ConcurrentHashMap.putIfAbsent` + compensation | Two gates admitting the same plate: exactly one wins, the loser frees its spot. |
| Ticket checkout | CAS `ACTIVE -> PROCESSING -> PAID` | Two exit gates cannot charge one ticket; retries return the receipt. |
| Receipt visibility | `volatile` receipt written before the status CAS | Reading `PAID` guarantees seeing the receipt (happens-before). |
| Tariff changes | Versioned map, publish before switching the version | Readers always find the version they read. |
| Listeners | `CopyOnWriteArrayList`, each callback in try/catch | Iteration never throws `ConcurrentModificationException`; a broken observer cannot fail parking. |

`ParkingLotTest.concurrentEntriesNeverShareASpot` fires 200 virtual threads at 50 spots behind a `CountDownLatch` start gun and asserts exactly 50 tickets with 50 distinct spots.

**Why not `synchronized park()`?** It is correct and is a fine first answer, but it serialises every gate on one monitor. The lock-free version keeps the same guarantees and scales with the number of gates. Say both in the interview, then show the upgrade.

## 13. Edge Cases and Cross-Questions

| # | Interviewer asks | Answer in this design | Code / test |
|---|---|---|---|
| 1 | Two cars race for the last spot. | `pollFirst()` is atomic, then a CAS on the spot. Exactly one wins; the other moves on or gets `ParkingFullException`. | `ParkingFloor.claimNearest`, `concurrentEntriesNeverShareASpot` |
| 2 | Same plate at two gates at once (cloned plate, double tap). | `putIfAbsent` on `activeByPlate`; the loser releases the spot it already claimed (compensation). | `ParkingLot.park`, `sameVehicleCannotEnterTwice` |
| 3 | Two exit gates scan the same ticket. | CAS `ACTIVE -> PROCESSING`; the second gate gets "being processed", or the original receipt if payment already finished. | `ParkingLot.settle` |
| 4 | Gateway times out after charging; the driver presses pay again. | Ticket id is the idempotency key; the gateway caches successes per key, so there is one charge. | `GatewayPaymentProcessor`, `checkoutChargesPerStartedHourAndIsIdempotent` |
| 5 | Card declined. | Status goes back to `ACTIVE`; driver retries with another card or cash. Declines are not cached. | `declinedPaymentKeepsTicketActiveSoDriverCanRetry` |
| 6 | Lost ticket. | Look up the active ticket by plate; charge `max(fee, lostTicketFee)`. | `checkoutLostTicket`, `lostTicketPaysAtLeastTheFlatPenalty` |
| 7 | Rates change at noon; a car came in at 9. | Every ticket stores the tariff version live at entry; checkout uses that version. | `updatePricingStrategy`, `tariffChangeOnlyAffectsCarsThatEnterAfterIt` |
| 8 | A spot needs repair, maybe with a car in it. | Out-of-service flag: free spot leaves the pool now; occupied spot does not return on exit; allocation skips flagged spots that are still in the pool. | `markOutOfService`, `outOfServiceSpotIsSkippedUntilRepaired` |
| 9 | All EV spots are full. | EV falls back to compact, then large (compatibility list order). | `VehicleType.ELECTRIC_CAR` |
| 10 | A motorcycle takes a truck spot. | Best fit tries the smallest compatible type across all floors first. Extension: spot capacity (3 bikes per large spot). | `BestFitStrategy` |
| 11 | Driver leaves within 10 minutes. | Grace period gives 0.00; no gateway call ("FREE"). | `HourlyPricingStrategy`, `settle` |
| 12 | Car stays 3 days. | Daily cap per 24-hour block. | `appliesDailyCapPerTwentyFourHourBlock` |
| 13 | DST switch overnight. | Durations come from `Instant` (UTC), never local wall-clock time. | `HourlyPricingStrategy` |
| 14 | Gate clocks disagree, exit is before entry. | Fee calculation rejects it. In production all times come from the server clock. | `rejectsExitBeforeEntry` |
| 15 | Display board shows a stale number. | It is an event-fed read model (eventually consistent). Allocation never trusts counts; `claimNearest` is the source of truth. | `DisplayBoard`, `LeastOccupiedFloorStrategy` |
| 16 | An observer throws or is slow. | Each callback is isolated in try/catch. For slow ones: publish to a queue or event bus instead of calling inline. | `notifyListeners` |
| 17 | Surge price at exit is unfair if the lot filled up after I came in. | Policy choice. Options: snapshot the multiplier on the ticket at entry, or show the surge on the entry display. | `SurgePricingDecorator` |
| 18 | Ticket IDs across many gates and restarts. | In-memory `AtomicLong` here. Production: DB sequence, Snowflake ID or UUID; offline gates use a gate prefix. | `nextTicketId` |
| 19 | Gate loses network. | Gate issues offline tickets (gate-prefixed IDs, local clock) and syncs later; central allocation is skipped and the driver parks in any free spot. | Section 14 |
| 20 | Driver parks in a different spot than assigned. | Needs spot sensors. On mismatch, swap the assignment or alert an attendant. | Extension |
| 21 | Truck declared as a car. | ANPR / height sensor at the gate, or reclassify at exit and charge the right tariff. | Extension |
| 22 | Monthly passes, validated parking (shop stamps). | New `PricingStrategy` decorators (zero fee for pass holders, discount for stamps). No core change. | Extension |
| 23 | Reservations. | Add a `RESERVED` state with expiry; allocation skips reserved spots; a scheduler releases no-shows. | Extension |

## 14. Scaling to Production

**API**

```
POST /lots/{lotId}/tickets                    {plate, vehicleType}      -> 201 Ticket
GET  /tickets/{ticketId}/quote                                          -> {amount}
POST /tickets/{ticketId}/payments             Idempotency-Key: <uuid>   -> Receipt
POST /lots/{lotId}/lost-ticket-checkouts      {plate, paymentMode}      -> Receipt
GET  /lots/{lotId}/availability                                         -> per floor / type
PUT  /lots/{lotId}/spots/{spotId}/service     {inService: false}
```

**Schema (PostgreSQL)**

```sql
CREATE TABLE parking_spot (
    id            VARCHAR PRIMARY KEY,
    lot_id        BIGINT  NOT NULL,
    floor         INT     NOT NULL,
    type          VARCHAR NOT NULL,
    distance      INT     NOT NULL,
    vehicle_plate VARCHAR NULL,
    out_of_service BOOLEAN NOT NULL DEFAULT FALSE
);
CREATE TABLE ticket (
    id             VARCHAR PRIMARY KEY,
    plate          VARCHAR NOT NULL,
    spot_id        VARCHAR NOT NULL REFERENCES parking_spot(id),
    entry_time     TIMESTAMPTZ NOT NULL,
    exit_time      TIMESTAMPTZ,
    tariff_version INT NOT NULL,
    status         VARCHAR NOT NULL,
    amount         NUMERIC(10,2),
    payment_ref    VARCHAR
);
-- "one active ticket per plate", enforced by the database:
CREATE UNIQUE INDEX one_active_ticket_per_plate ON ticket(plate) WHERE status <> 'PAID';
```

Claim the nearest free spot without blocking other gates:

```sql
SELECT id FROM parking_spot
 WHERE lot_id = ? AND type = ? AND vehicle_plate IS NULL AND NOT out_of_service
 ORDER BY floor, distance
 LIMIT 1
 FOR UPDATE SKIP LOCKED;   -- concurrent gates skip rows another gate is claiming
```

**Distributed shape**
- Stateless allocation service per lot; partition by `lot_id`.
- Hot path in Redis: one sorted set per `(lot, spotType)` scored by distance; `ZPOPMIN` is the distributed version of `pollFirst()`. Durable state stays in the database.
- Exit flow writes an idempotency record (`ticket_id -> payment_ref`) in the same transaction as the status change.
- Events (`VehicleParked`, `VehicleExited`) go to Kafka; boards, analytics and billing consume them (CQRS read models).
- Gates keep a local buffer to survive network loss.

## 15. Design Decisions and Trade-offs

No design is best in every setting. Each row records what this solution chose, what else was considered, why the choice fits these requirements, and what it costs or when the alternative wins.

### Modelling

| Decision | Chosen | Alternatives | Why | Cost / when the alternative wins |
|---|---|---|---|---|
| Vehicle-to-spot fit | `VehicleType` enum with an ordered list of compatible `SpotType`s | `Vehicle` subclasses with `canFitIn(spot)`; compatibility table in a database | Fit is data, not behaviour; the list order doubles as the fallback order (EV, then compact, then large) | Changing it needs a deploy; move it to configuration if operators add vehicle types at runtime |
| Spot assignment | The system assigns a specific spot | Count-only lot (gate opens while count > 0, driver picks) | Enables EV and large-spot planning, out-of-service handling and "find my car" | Needs signage or sensors to enforce; count-only is cheaper for small open lots |
| Active tickets | One active ticket per plate | Tickets only, no plate index | Detects cloned plates and double taps; enables lost-ticket lookup by plate | Fails when plates are unreadable; fall back to ticket id only |
| Money | `BigDecimal`, HALF_UP, 2 decimals | `double`; `long` cents | Exact; rates like 2.50/h with a 1.25 surge multiplier need decimal rounding rules | Slower than `long` cents, which does not matter at gate volumes |
| Lot instance | One instance built and injected | Singleton | Testable; several lots per JVM | Needs wiring (a DI container in production) |

### Allocation and concurrency

| Decision | Chosen | Alternatives | Why | Cost / when the alternative wins |
|---|---|---|---|---|
| Claiming a spot | `ConcurrentSkipListSet.pollFirst()` per (floor, type) + CAS on the spot | `synchronized park()`; lock per floor; database row lock | Atomic "take the nearest" with no global bottleneck; gates never wait for each other | Subtler than one lock; for a single small lot `synchronized` is fine and easier to defend |
| Free counts | `AtomicInteger` changed only after a successful pool operation | Count the pool on every read | O(1) availability for boards and strategies | Two representations, kept consistent by updating only on success |
| Same plate at two gates | `putIfAbsent` on the plate index; the loser releases its spot | Lock per plate taken before claiming | No second lock; the loser undoes only its own work | A spot is claimed and released for a moment; harmless |
| Double exit | CAS `ACTIVE -> PROCESSING -> PAID` | `synchronized` per ticket | Non-blocking; same shape as a conditional `UPDATE` in SQL | The second gate gets "being processed" instead of waiting for the result |
| Allocation policy | Pluggable: best fit, least-occupied floor | Hard-coded nearest spot | Lots optimise for different goals: walking distance, spreading wear, keeping large spots free | More classes than an MVP needs |

### Pricing

| Decision | Chosen | Alternatives | Why | Cost / when the alternative wins |
|---|---|---|---|---|
| Rule composition | Strategy plus decorators | `if/else` in checkout; rules engine | Each rule is tested alone, and rules stack | Decorator order matters (discount before or after surge); a rules engine wins when business users edit rules weekly |
| Tariff changes | Tariff version stored on the ticket at entry | Always use the current tariff | Drivers pay what was posted when they entered; auditable | Old versions must be kept; surge is still evaluated at exit (a policy choice) |
| Billing unit | Started hour, grace period, daily cap per 24-hour block | Per minute; flat fee | Matches typical signage; caps keep long stays predictable | Per minute is fairer but harder to display at the gate |
| Lost ticket | `max(computed fee, flat penalty)` via plate lookup | Flat penalty only | Stops people "losing" the ticket after a 3-day stay | Needs plate recognition |

### Events and read models

| Decision | Chosen | Alternatives | Why | Cost / when the alternative wins |
|---|---|---|---|---|
| Availability board | Event-fed counters (eventually consistent) | Query floors on demand | Decoupled; works for remote boards; no contention with gates | Can be stale for a moment; allocation never relies on it |
| Listener delivery | Synchronous, each isolated with try/catch | Asynchronous event bus | Simple and failure-isolated | A slow listener still slows the gate; use a queue in production |

## 16. Interview Q&A

Follow-up questions an interviewer typically asks once the design is on the board. Try answering before reading the answer.

### Modelling

#### Q1. Why is `VehicleType` an enum with a compatibility list instead of a `Vehicle` class hierarchy?

Vehicles differ in data (which spots fit, in which order), not in behaviour. A hierarchy adds classes that each override one method. The enum keeps all fit rules in one place, and the list order doubles as the fallback order. If behaviour ever diverges (EV charging sessions), it goes into its own component, not a subclass.

#### Q2. Why not make `ParkingLot` a singleton?

A singleton hides dependencies, makes tests share state, and fails the day one deployment manages two lots. Building one instance and injecting it gives the same "one lot object" without those costs.

#### Q3. What is the source of truth for free spots: the counters or the pools?

The pools. `claimNearest` removes a spot from a pool atomically; counters change only after a successful pool operation and serve displays and floor selection. A stale counter can make a choice less optimal, never incorrect.

#### Q4. Why a `ConcurrentSkipListSet` and not a `PriorityQueue` or `ConcurrentLinkedQueue`?

We need ordering (nearest spot first), an atomic "remove first" under concurrency, and removal of a specific spot when it goes out of service. `PriorityQueue` is not thread-safe; `PriorityBlockingQueue` takes one lock and removes arbitrary elements in O(n); `ConcurrentLinkedQueue` has no ordering. The skip list gives all three in O(log n) without locks.

### Concurrency

#### Q5. Two cars race for the last spot. Walk me through it.

Both gates call `pollFirst()` on the same pool. It is atomic, so only one receives the spot. The winner CASes the spot's occupant from null to its vehicle. The loser finds the pool empty, tries the next compatible type and floor, and finally gets `ParkingFullException`. The 200-thread test asserts exactly 50 tickets with 50 distinct spots for 50 spots.

#### Q6. If `pollFirst()` is atomic, why is there also a CAS on the spot?

Defence in depth. Spots re-enter pools on exit and after repair; the CAS guarantees a spot is never occupied twice even if a bug or race re-adds it. Release also checks the expected vehicle, so a stale exit cannot free someone else's spot.

#### Q7. How do you stop two exit gates from charging the same ticket?

The ticket moves `ACTIVE -> PROCESSING` by CAS; only one gate wins. The other gets "being processed", or the stored receipt if payment already finished. The gateway call uses the ticket id as its idempotency key, so a retried charge returns the first result.

#### Q8. Why are declined payments not cached by the idempotency layer?

A decline is final for that card, not for the ticket. The driver must be able to retry with another card or cash; caching the decline would block every retry. Only successes are cached.

#### Q9. The interviewer prefers locks. How do you defend lock-free?

Start with `synchronized park()` and `synchronized exit()`: correct and simple. Then note that every gate now waits on one monitor. The lock-free version keeps the same guarantees (one spot, one ticket, one charge) and lets gates proceed independently. Both are valid; the choice depends on gate count and latency goals.

### Pricing

#### Q10. Why store the tariff version on the ticket?

If prices change at noon, a car that entered at 9 should pay the tariff posted at 9. Storing the version rather than a price lets checkout apply the right rules to any duration.

#### Q11. Surge is applied at exit. Isn't that unfair?

It is a product decision. Either snapshot the multiplier on the ticket at entry (fair to drivers), or apply it at exit and show it on entry displays (protects revenue during spikes). The decorator supports both; the ticket would carry the multiplier.

#### Q12. How would you add monthly passes or validated (stamped) parking?

As pricing decorators: a pass holder pays zero during the pass period; a shop stamp subtracts a discount. `ParkingLot` does not change.

#### Q13. How would you charge for EV charging?

As a separate charging session billed by kWh, linked to the ticket and added to the receipt. Time-based and energy-based billing stay separate.

### Extensions and scale

#### Q14. How would you add reservations?

A `RESERVED` spot state with an expiry: reserved spots leave the free pool, the holder's entry claims that exact spot, and a scheduler returns no-shows to the pool. A reservation-fee decorator handles pricing.

#### Q15. How does this change for a city-wide system with 1,000 lots?

Partition by `lot_id`; lots are independent. Stateless services in front, PostgreSQL as the source of truth (`FOR UPDATE SKIP LOCKED` to claim spots), Redis sorted sets per (lot, type) for a fast `ZPOPMIN`, and Kafka events for boards and billing.

#### Q16. What happens when a gate loses connectivity?

It issues offline tickets with a gate prefix and local time, lets the driver park in any free spot, and syncs when the network returns. Exit accepts offline tickets and reconciles.

### Testing and scope

#### Q17. How did you test the concurrency claims?

200 virtual threads wait on a `CountDownLatch`, then call `park` together against 50 spots. The test asserts exactly 50 tickets and 50 distinct spots. A fixed `Clock` makes the pricing tests deterministic.

#### Q18. What would you cut if the interviewer said "one gate, 50 spots"?

Lock-free pools, versioned tariffs and decorators. A `synchronized` facade over a list of spots with one hourly rate covers it; mention the upgrades as the scaling path (YAGNI).

## 17. Complexity

| Operation | Time | Notes |
|---|---|---|
| `park` | O(T × F × log S) worst case | T compatible types (≤ 3), F floors, S spots per pool. Usually the first pool hits. |
| `checkout` | O(log S) | Pool re-insert; pricing is O(1). |
| `quote` | O(1) | |
| Availability | O(1) per floor and type | Counters. |
| Memory | O(total spots + active tickets) | |

## 18. Interview Plan (60-90 min)

| Minutes | Focus |
|---|---|
| 0-5 | Clarify: assigned spots? vehicle and spot types? pricing? number of gates? |
| 5-12 | Functional and non-functional requirements, use cases. |
| 12-25 | Entities and class diagram: Vehicle, Spot, Floor, Ticket, Lot, strategies. |
| 25-50 | Code: `park`, `claimNearest`, `checkout`, pricing strategy and decorator. |
| 50-65 | Concurrency: race for the last spot, duplicate entry, double checkout, idempotent payment. |
| 65-80 | Edge cases from section 13: lost ticket, tariff change, maintenance, DST. |
| 80-90 | Production: schema, `SKIP LOCKED`, Redis `ZPOPMIN`, events, offline gates. |

## 19. Project Structure and How to Run

```
parking-lot-system/
├── src/main/java/com/lld/parkinglot/
│   ├── ParkingLotDemo.java
│   ├── model/          Vehicle, VehicleType, SpotType, ParkingSpot, ParkingFloor, Ticket, TicketStatus, Receipt
│   ├── strategy/
│   │   ├── allocation/ SpotAllocationStrategy, BestFitStrategy, LeastOccupiedFloorStrategy
│   │   └── pricing/    PricingStrategy, HourlyPricingStrategy, SurgePricingDecorator
│   ├── payment/        PaymentMode, PaymentProcessor, CashPaymentProcessor, GatewayPaymentProcessor, PaymentResult
│   ├── observer/       ParkingEventListener, DisplayBoard
│   ├── service/        ParkingLot (facade + builder), EntranceGate, ExitGate
│   └── exception/      ParkingException and subclasses
└── src/test/java/com/lld/parkinglot/
    ├── ParkingLotTest.java       allocation, idempotency, lost ticket, tariffs, maintenance, concurrency
    ├── PricingStrategyTest.java  grace period, rounding, daily cap, surge
    └── support/MutableClock.java
```

```bash
# from the repository root
mvn -pl parking-lot-system test                  # run the tests
mvn -q -pl parking-lot-system compile exec:java  # run the demo
```
