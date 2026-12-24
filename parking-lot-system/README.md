# <span style="color:hsl(201,80%,58%)">Parking Lot System</span>

Design a parking lot with several floors and many gates. A car gets a ticket for one particular bay at the entrance, and pays for the time at the exit.

**The design in one breath:** each floor keeps its free bays sorted by distance, one list per size. Taking the nearest bay off that list is a single atomic step, so two gates never hand out the same one. The ticket remembers the bay, the time and the price list of that moment. At the exit the ticket goes from active to paid through a locked state in between, so two exits can't charge it twice.

This page is the explanation you can give aloud. The questions that usually come next are in [FOLLOW-UPS.md](FOLLOW-UPS.md).

---

<a id="table-of-contents"></a>
## <a name="h-00-table-of-contents"><img src="images/icons/heading/README/00-table-of-contents.svg" height="36" align="middle" alt="Table of contents"></a>

1. [Requirements](#1-requirements)
2. [The main objects](#2-the-main-objects)
3. [The decisions that matter](#3-the-decisions-that-matter)
4. [How a visit flows](#4-how-a-visit-flows)
5. [When two gates act at once](#5-when-two-gates-act-at-once)
6. [What changes at scale](#6-what-changes-at-scale)
7. [Run it](#7-run-it)

---

<a id="1-requirements"></a>
## 1. <a name="h-01-requirements"><img src="images/icons/heading/README/01-requirements.svg" height="36" align="middle" alt="Requirements"></a>

- **Enter:** a vehicle gets a free bay that fits it, and a ticket. If nothing fits, it is turned away.
- **Leave:** the driver sees the fee, pays by cash, card or UPI, and the bay is free again.
- **Never** give one bay to two vehicles, and **never** charge one ticket twice.
- A lost ticket, a new price list and a bay under repair must not stop the lot.
- Boards show the free bays per floor.

Assumptions to agree on first:

- The system chooses the bay, not the driver.
- A motorcycle fits everywhere except on a charging bay. A car needs a compact or a large bay. An electric car prefers a charging bay, then takes what a car takes. A truck needs a large one.
- The fee is per started hour. The first 10 minutes are free, and at most 10 hours count per 24 hours.
- Reservations and monthly passes are out of scope. [FOLLOW-UPS.md](FOLLOW-UPS.md#3-questions-and-answers) says where they would go.

<a id="2-the-main-objects"></a>
## 2. <a name="h-02-the-main-objects"><img src="images/icons/heading/README/02-the-main-objects.svg" height="36" align="middle" alt="The main objects"></a>

```mermaid
classDiagram
    class ParkingLot {
        +park(vehicle) Ticket
        +quote(ticketId) BigDecimal
        +checkout(ticketId, mode) Receipt
        +checkoutLostTicket(licensePlate, mode) Receipt
        +updatePricingStrategy(next) int
    }
    class ParkingFloor {
        -Map freeSpots
        +claimNearest(type, vehicle) Optional~ParkingSpot~
        +release(spot, vehicle)
    }
    class ParkingSpot {
        -AtomicReference~Vehicle~ occupant
        +tryOccupy(vehicle) boolean
        +release(expected)
    }
    class Ticket {
        spot
        entryTime
        tariffVersion
        status
    }
    class SpotAllocationStrategy {
        <<interface>>
        +allocate(floors, vehicle) Optional~ParkingSpot~
    }
    class PricingStrategy {
        <<interface>>
        +calculateFee(vehicleType, entryTime, exitTime) BigDecimal
    }
    class PaymentProcessor {
        <<interface>>
        +pay(idempotencyKey, amount) PaymentResult
    }
    ParkingLot *-- ParkingFloor
    ParkingFloor *-- ParkingSpot
    ParkingLot *-- Ticket
    Ticket --> ParkingSpot
    ParkingLot --> SpotAllocationStrategy
    ParkingLot --> PricingStrategy
    ParkingLot --> PaymentProcessor
```

- `ParkingLot` is the only object the gates talk to. `EntranceGate` and `ExitGate` just pass calls on to it.
- `ParkingFloor` owns its bays and the lists of free ones. `ParkingSpot` is one bay and knows who stands in it.
- `Ticket` ties a vehicle to a bay. `Receipt` is the proof of payment.
- The three interfaces are the rules an operator may want to change: which bay, what price, how to pay.

<a id="3-the-decisions-that-matter"></a>
## 3. <a name="h-03-the-decisions-that-matter"><img src="images/icons/heading/README/03-the-decisions-that-matter.svg" height="36" align="middle" alt="The decisions that matter"></a>

### What fits where is data, not a class hierarchy

The obvious first draft has `Car`, `Truck` and `Motorcycle` extending `Vehicle`. But they don't *do* anything different. They only fit into different bays. So `VehicleType` is an enum, and each value lists the bays it can use, smallest first:

```java
ELECTRIC_CAR(List.of(SpotType.EV, SpotType.COMPACT, SpotType.LARGE))
```

The order is also the rule for choosing. `BestFitStrategy` looks for the smallest type on all floors before it tries the next one, so a motorcycle doesn't block a truck bay while a small bay is free.

### Take the bay, don't look for it

"Find a free bay, then mark it" has a gap: two gates can find the same one. So `claimNearest` does both in one step. The free bays of a type sit in a `ConcurrentSkipListSet`, a sorted set that many threads may use. `pollFirst()` removes the nearest bay and returns it, and no other thread can get it.

A plain `synchronized park()` is also correct and a fine first answer. But then all gates wait for each other. Here they don't.

### Paying is a small state machine

```mermaid
stateDiagram-v2
    [*] --> ACTIVE : park
    ACTIVE --> PROCESSING : checkout
    PROCESSING --> PAID : payment accepted
    PROCESSING --> ACTIVE : declined, or no answer
    PAID --> [*]
```

Only one gate can move a ticket from `ACTIVE` to `PROCESSING`. A second exit is told that the ticket is being processed. Once it is `PAID`, asking again returns the same receipt.

What if the card provider doesn't answer? Then nobody knows whether the money was taken. The ticket keeps that charge. The next attempt first sends **the same charge again**, with the ticket id as its key. A provider that has already taken the money for this key answers with the first result. Without this, a driver whose card payment timed out would pay again in cash.

### The ticket remembers its price list

Prices change at noon, but a car that came at nine agreed to the morning's prices. So each price list has a version number, and the ticket stores the one from its entry. Rules can be stacked: `SurgePricingDecorator` wraps any price list and charges more when the lot is nearly full. That part depends on the moment of leaving, so it can still change while the car is inside.

<a id="4-how-a-visit-flows"></a>
## 4. <a name="h-04-how-a-visit-flows"><img src="images/icons/heading/README/04-how-a-visit-flows.svg" height="36" align="middle" alt="How a visit flows"></a>

```mermaid
sequenceDiagram
    actor D as Driver
    participant L as ParkingLot
    participant F as ParkingFloor
    participant P as PaymentProcessor
    D->>L: park(KA-01, CAR)
    L->>F: claimNearest(COMPACT, KA-01)
    F-->>L: bay F0-C1, off the free list
    Note over L: register the plate
    L-->>D: ticket T-1
    Note over D,L: 2 hours 30 minutes later
    D->>L: checkout(T-1, CARD)
    Note over L: T-1 is PROCESSING, 3 hours cost 60.00
    L->>P: pay(T-1, 60.00)
    P-->>L: accepted
    Note over L: T-1 is PAID
    L->>F: release(F0-C1)
    L-->>D: receipt, barrier opens
```

If the allocation finds no compact bay, it tries a large one, and then gives up with a `ParkingFullException`. After entry and exit the lot tells its listeners, for example the `DisplayBoard`.

<a id="5-when-two-gates-act-at-once"></a>
## 5. <a name="h-05-when-two-gates-act-at-once"><img src="images/icons/heading/README/05-when-two-gates-act-at-once.svg" height="36" align="middle" alt="When two gates act at once"></a>

- **Two cars, one bay left.** `pollFirst()` gives it to one. The other finds the list empty. With 200 cars and 50 bays, exactly 50 get a ticket, each for another bay (`concurrentEntriesNeverShareASpot`).
- **One plate at two entrances.** Both may claim a bay, but only one can register the plate (`putIfAbsent`). The loser gives its bay back.
- **One ticket at two exits.** Only one gate gets the ticket into `PROCESSING`, so the card is charged once (`onePlateOneTicketOneCharge`).
- **A bay is blocked for repair while a car leaves it.** Each first records its change, "empty" or "blocked", and then updates the free list under a lock on that one bay. Whoever comes second sees both changes, so a blocked bay stays off the list. When a repair ends during an exit, the bay goes back on it (`aRepairThatEndsDuringAnExitFreesTheBay`).
- **The board** doesn't count along. Every event makes it copy the floor's number again, so it can be late but never stays wrong (`theBoardNeverDrifts`).

<a id="6-what-changes-at-scale"></a>
## 6. <a name="h-06-what-changes-at-scale"><img src="images/icons/heading/README/06-what-changes-at-scale.svg" height="36" align="middle" alt="What changes at scale"></a>

- **A database.** Bays and tickets become tables. Taking the nearest bay becomes `SELECT ... ORDER BY floor, distance LIMIT 1 FOR UPDATE SKIP LOCKED`: a gate skips the rows another gate is just taking. "One ticket per plate" becomes a unique index over the unpaid tickets.
- **Many lots** don't share anything, so split the data by lot.
- **Boards and statistics** read from a stream of events instead of being called directly.
- **A gate without a network** prints tickets with its own prefix and sends them later.
- **Real drivers** park where they like. Sensors in the bays correct the list.

<a id="7-run-it"></a>
## 7. <a name="h-07-run-it"><img src="images/icons/heading/README/07-run-it.svg" height="36" align="middle" alt="Run it"></a>

From the repository root:

```bash
mvn -pl parking-lot-system verify                      # build and test
mvn -q -pl parking-lot-system compile exec:java        # demo: a normal visit, then 40 cars at once
```

Start reading at `ParkingLot.park()` and `ParkingFloor.claimNearest()`, then `ParkingLot.settle()`. In an interview, write `VehicleType`, the floor and `park` first, then the ticket's states. One price rule is enough; mention the decorator.
