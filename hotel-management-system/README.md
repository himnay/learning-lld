# Hotel Management System

> Design the core of a hotel property management system: search and booking with holds, dynamic prices and cancellation policies, check-in with room assignment, upgrades and overbooking, folios and the night audit, housekeeping and repairs.

A hotel looks like a calendar of rooms, but the hard parts are elsewhere. Guests book a *type* of room months ahead while the physical room is chosen on the day. The last room for a night is fought over by many guests at once. Prices move with demand while a guest is typing in their card. And hotels deliberately sell more rooms than they have, because some guests never come. This module models these the way real property management systems do: nightly inventory per room type, holds with a time limit and a locked price, a pipeline of pricing rules, tiered cancellation policies, an append-only folio, and a night audit that closes each business day.

---

## Table of Contents

1. [Problem Statement](#1-problem-statement)
2. [Clarifying Questions](#2-clarifying-questions)
3. [Requirements](#3-requirements)
4. [Use Case Diagram](#4-use-case-diagram)
5. [Core Entities](#5-core-entities)
6. [Class Diagram](#6-class-diagram)
7. [Sequence Diagram: Booking](#7-sequence-diagram-booking)
8. [Sequence Diagram: Check-in, Waiting and Housekeeping](#8-sequence-diagram-check-in-waiting-and-housekeeping)
9. [State Machine Diagrams](#9-state-machine-diagrams)
10. [Activity Diagram: Check-in Decisions](#10-activity-diagram-check-in-decisions)
11. [Inventory, Prices and Money in Detail](#11-inventory-prices-and-money-in-detail)
12. [Design Patterns, Principles and Best Practices](#12-design-patterns-principles-and-best-practices)
13. [Concurrency and Thread Safety](#13-concurrency-and-thread-safety)
14. [Edge Cases and Cross-Questions](#14-edge-cases-and-cross-questions)
15. [Scaling to Production](#15-scaling-to-production)
16. [Design Decisions and Trade-offs](#16-design-decisions-and-trade-offs)
17. [Interview Q&A](#17-interview-qa)
    - [Q1. Why book room types rather than rooms?](#q1-why-book-room-types-rather-than-rooms)
    - [Q2. Per-night counters or an interval tree per room?](#q2-per-night-counters-or-an-interval-tree-per-room)
    - [Q3. Why a hold with a timer before payment?](#q3-why-a-hold-with-a-timer-before-payment)
    - [Q4. Two guests want the last room for overlapping dates at the same moment. What happens?](#q4-two-guests-want-the-last-room-for-overlapping-dates-at-the-same-moment-what-happens)
    - [Q5. How would you do this in a database?](#q5-how-would-you-do-this-in-a-database)
    - [Q6. How is a retried booking request kept from taking two rooms?](#q6-how-is-a-retried-booking-request-kept-from-taking-two-rooms)
    - [Q7. How do you hold several rooms all or nothing?](#q7-how-do-you-hold-several-rooms-all-or-nothing)
    - [Q8. How do date changes avoid losing the room?](#q8-how-do-date-changes-avoid-losing-the-room)
    - [Q9. How does dynamic pricing work, and how do you add a rule?](#q9-how-does-dynamic-pricing-work-and-how-do-you-add-a-rule)
    - [Q10. Prices change while the guest types in their card. Which price applies?](#q10-prices-change-while-the-guest-types-in-their-card-which-price-applies)
    - [Q11. Why round tax per night?](#q11-why-round-tax-per-night)
    - [Q12. How are cancellation fees decided, and in which time zone?](#q12-how-are-cancellation-fees-decided-and-in-which-time-zone)
    - [Q13. Why hold the card for flexible bookings instead of charging?](#q13-why-hold-the-card-for-flexible-bookings-instead-of-charging)
    - [Q14. What does the night audit do, and why a business date?](#q14-what-does-the-night-audit-do-and-why-a-business-date)
    - [Q15. What happens to no-shows and early departures?](#q15-what-happens-to-no-shows-and-early-departures)
    - [Q16. Why overbook at all, and who gets relocated?](#q16-why-overbook-at-all-and-who-gets-relocated)
    - [Q17. When is a guest upgraded?](#q17-when-is-a-guest-upgraded)
    - [Q18. A guest arrives before their room is clean. Then what?](#q18-a-guest-arrives-before-their-room-is-clean-then-what)
    - [Q19. A room breaks. How does the system react?](#q19-a-room-breaks-how-does-the-system-react)
    - [Q20. How would you add room pre-assignment, for a returning guest who wants room 305?](#q20-how-would-you-add-room-pre-assignment-for-a-returning-guest-who-wants-room-305)
    - [Q21. How does this work across many hotels and booking sites?](#q21-how-does-this-work-across-many-hotels-and-booking-sites)
18. [Complexity](#18-complexity)
19. [Interview Plan (60-90 min)](#19-interview-plan-60-90-min)
20. [Project Structure and How to Run](#20-project-structure-and-how-to-run)

---

## 1. Problem Statement

Guests search for a stay (check-in and check-out dates, number of guests), see the room types that fit with a price per rate plan, hold a room for a few minutes while they pay, and confirm. Before arrival they can change dates or cancel under their plan's policy. On the arrival day the front desk gives them a physical room, upgrading them or moving them to another hotel when the booked type is full. During the stay, charges go to the guest's folio; at check-out the folio is settled and the room goes to housekeeping. Every night the night audit charges the night, deals with guests who never arrived and closes the business day. Maintenance can take rooms out of service.

## 2. Clarifying Questions

| Question | Assumption |
|---|---|
| Do guests book a room or a room type? | A type. The physical room is chosen at check-in. Needs that must be guaranteed, such as accessibility, are their own room types; wishes such as a sea view are preferences. |
| What exactly is booked? | Nights: a stay from the 5th to the 7th holds the nights of the 5th and 6th. Dates and times are local to the hotel. |
| How long can a guest think before paying? | A hold keeps the room and its price for 10 minutes. |
| How are prices set? | Per night: base rate, then season, weekend, demand (share already sold) and long-stay rules, then the rate plan's discount, then 10% tax, rounded per night. |
| Which rate plans? | Flexible: paid at check-out, free cancellation until 48 hours before 15:00 on the arrival day, then the first night. Non-refundable: 12% cheaper, paid when booking, never refunded. |
| Overbooking? | Allowed per type as a percentage of its rooms, for expected no-shows. A guest who arrives to no room is upgraded if a better type has a spare room, else relocated at the hotel's cost. |
| Payments? | Card tokens only. Flexible bookings place a hold for the most the policy could charge; prepaid bookings are charged at once. Every call carries an idempotency key. |
| Several rooms at once? | A group request holds all its rooms or none. |
| Out of scope | Booking sites and channel managers, loyalty, currencies, per-person city tax, pre-assigning a specific room, connecting rooms. Discussed in the Q&A. |

## 3. Requirements

**Functional**
- Search by dates, party size and number of rooms: types with rooms on every night, priced per night and per rate plan, cheapest first.
- Hold with a client idempotency key, confirm with a card; holds lapse after 10 minutes. Group holds are all or nothing.
- Change dates (flexible plans, while cancellation is still free) and cancel under the plan's policy.
- Check-in on the arrival date: a clean room matching preferences, else a free upgrade, else a place in line for a room being cleaned, else relocation.
- Charges during the stay, extensions, check-out (including leaving early) with a receipt.
- Night audit: charge in-house nights, charge no-shows, expire holds, charge and flag guests who stayed on, extend repairs running late, move the business date.
- Housekeeping queue ordered by urgency; rooms out of order and back in service.

**Non-functional**
- No night of a type is ever sold beyond its rooms plus the overbooking allowance, under any concurrency.
- Retries never charge twice or take a second room.
- The price agreed at hold time is the price charged; folio totals equal the quote to the cent.
- Different bookings and different room types proceed in parallel, and nothing can deadlock.
- Every night-audit step can be repeated safely, so a failed audit is simply run again.

## 4. Use Case Diagram

```mermaid
flowchart LR
    guest(["Guest"])
    desk(["Front desk"])
    keeping(["Housekeeping"])
    maintenance(["Maintenance"])
    scheduler(["Night audit (2 a.m.)"])
    gateway(["Payment gateway"])
    subgraph pms ["Hotel Management System"]
        search(["Search and compare prices"])
        book(["Hold, confirm, hold a group"])
        change(["Change dates, cancel"])
        checkin(["Check in: assign, upgrade, wait, relocate"])
        stay(["Post charges, extend the stay"])
        checkout(["Check out, early departure"])
        clean(["Clean the most urgent room"])
        repair(["Room out of order and back"])
        audit(["Close the day: nights, no-shows, holds, overstays"])
    end
    guest --> search
    guest --> book
    guest --> change
    desk --> checkin
    desk --> stay
    desk --> checkout
    keeping --> clean
    maintenance --> repair
    scheduler --> audit
    book --> gateway
    change --> gateway
    checkout --> gateway
    audit --> gateway
```

## 5. Core Entities

| Entity | Responsibility |
|---|---|
| `HotelService` | Facade for guests, front desk, housekeeping, maintenance and the night audit; owns the business date. |
| `RoomInventory` | Per room type: rooms sold per night, rooms out of order per night, overbooking allowance; one lock per type. |
| `Booking` | One room for one stay: status, locked quote, card hold or prepayment, room, folio; one lock per booking. |
| `BookingStatus` | `HELD`, `CONFIRMED`, `CHECKED_IN`, `CHECKED_OUT`, `CANCELLED`, `EXPIRED`, `NO_SHOW`, `RELOCATED`, with the allowed moves. |
| `Room`, `RoomStatus` | A physical room; vacant clean, occupied, vacant dirty, cleaning, out of order, changed by compare-and-set. |
| `RoomType`, `Feature` | Category with capacity, base rate and rank (for upgrades); preferences such as sea view. |
| `PricingEngine`, `PricingRule` | Prices each night through `SeasonRule`, `WeekendRule`, `OccupancyRule`, `LongStayRule`; adds the plan discount and tax. |
| `Quote`, `RatePlan` | Price and tax of every night; flexible or non-refundable with their cancellation policy. |
| `CancellationPolicy` | Tiers by notice before arrival (`NoCharge`, `FirstNight`, `PercentOfStay`, `WholeStay`) and the no-show penalty. |
| `Folio` | Append-only bill: room, tax, extras, fees, payments, refunds; the balance is what the guest owes. |
| `Housekeeping` | Dirty rooms in the order they became dirty; hands out the most urgent one. |
| `RoomAssigner` | Strategy that ranks clean rooms for an arriving guest. |
| `PaymentGateway` | Authorise, capture, void, charge, refund, all idempotent; `SimulatedPaymentGateway` for tests and the demo. |
| `HoldRequest`, `GroupRequest`, `Offer`, `CheckInResult`, `Cancellation`, `Receipt`, `AuditReport` | Requests and results passed across the facade. |

## 6. Class Diagram

```mermaid
classDiagram
    direction LR
    class HotelService {
        -Map~String,RoomInventory~ inventories
        -Map~String,Booking~ bookings
        -LocalDate businessDate
        +search(stay, guests, rooms) List~Offer~
        +hold(HoldRequest) Booking
        +holdGroup(GroupRequest) List~Booking~
        +confirm(bookingId, card) Booking
        +changeDates(bookingId, stay) Booking
        +cancel(bookingId) Cancellation
        +checkIn(bookingId) CheckInResult
        +extendStay(bookingId, checkOut) Booking
        +checkOut(bookingId, card) Receipt
        +runNightAudit() AuditReport
        +startCleaning(attendant) Optional~String~
        +finishCleaning(room)
        +takeRoomOutOfOrder(room, until) List~LocalDate~
    }
    class RoomInventory {
        -Map~LocalDate,Integer~ sold
        -Map~LocalDate,Integer~ outOfOrder
        -int rooms
        -int overbookingPercent
        +tryReserve(stay) boolean
        +tryReservePhysical(stay) boolean
        +move(from, to) boolean
        +release(stay)
        +occupancy(night) double
        +takeOutOfOrder(nights) List~LocalDate~
    }
    class Booking {
        -BookingStatus status
        -Quote quote
        -RoomType stayType
        -String roomNumber
        -String guaranteeId
        -String prepaymentId
        -ReentrantLock lock
        +folio() Folio
    }
    class Room {
        -AtomicReference~State~ state
        +occupy(bookingId) boolean
        +vacate(bookingId) boolean
        +startCleaning() boolean
        +finishCleaning() boolean
        +takeOutOfOrder() boolean
    }
    class PricingEngine {
        +price(type, stay, plan, occupancy) Quote
    }
    class PricingRule {
        <<interface>>
        +apply(night, rate) Money
    }
    class Quote {
        +nights SortedMap~LocalDate,Night~
        +total() Money
        +extendedBy(later) Quote
        +endingOn(date) Quote
    }
    class RatePlan {
        <<enumeration>>
        FLEXIBLE
        NON_REFUNDABLE
    }
    class CancellationPolicy {
        +penalty(at, arrival, quote) Money
        +maxPenalty(quote) Money
    }
    class Folio {
        +entries() List~Entry~
        +balance() Money
    }
    class Housekeeping {
        +needsCleaning(room)
        +startNext(attendant, urgency) Optional~Room~
        +finish(room)
    }
    class RoomAssigner {
        <<interface>>
        +rank(rooms, preferences) List~Room~
    }
    class PaymentGateway {
        <<interface>>
        +authorize(key, card, amount) String
        +capture(authorization, amount)
        +voidAuthorization(authorization)
        +charge(key, card, amount) String
        +refund(key, payment, amount)
    }
    class CheckInResult {
        <<sealed interface>>
    }
    HotelService --> RoomInventory
    HotelService --> Booking
    HotelService --> Room
    HotelService --> PricingEngine
    HotelService --> Housekeeping
    HotelService --> RoomAssigner
    HotelService --> PaymentGateway
    HotelService ..> CheckInResult
    PricingEngine --> PricingRule
    PricingRule <|.. SeasonRule
    PricingRule <|.. WeekendRule
    PricingRule <|.. OccupancyRule
    PricingRule <|.. LongStayRule
    Booking --> Quote
    Booking --> Folio
    Quote --> RatePlan
    RatePlan --> CancellationPolicy
    CheckInResult <|.. CheckedIn
    CheckInResult <|.. Waiting
    CheckInResult <|.. Relocated
```

## 7. Sequence Diagram: Booking

```mermaid
sequenceDiagram
    autonumber
    actor G as Guest app
    participant H as HotelService
    participant P as PricingEngine
    participant I as RoomInventory (Double)
    participant B as Booking
    participant Pay as PaymentGateway
    G->>H: search(5-7 March, 2 guests, 1 room)
    H->>I: available(stay): the tightest night decides
    H->>P: price each night, each plan
    H-->>G: offers, cheapest first
    G->>H: hold(key "web-7f3a", Double, Flexible)
    H->>H: first request with this key? (else return its result)
    H->>P: price the nights (this price is locked)
    H->>I: tryReserve(stay) under the type's lock
    I-->>H: true: every night had a room
    H->>B: new booking, HELD, expires in 10 minutes
    H-->>G: B1001
    Note over G,H: the app times out and retries with the same key
    G->>H: hold(key "web-7f3a", same request)
    H-->>G: B1001 again, no second room
    G->>H: confirm(B1001, card token)
    H->>B: lock the booking, check the hold has not lapsed
    H->>Pay: authorize("B1001/guarantee-1", first night)
    Pay-->>H: auth-1
    H->>B: CONFIRMED
    H-->>G: confirmation message
```

## 8. Sequence Diagram: Check-in, Waiting and Housekeeping

```mermaid
sequenceDiagram
    autonumber
    actor D as Front desk
    participant H as HotelService
    participant R as Rooms (compare-and-set)
    participant S as Suite inventory
    participant Q as Waiting line (Double)
    participant K as Housekeeping
    actor A as Attendant
    D->>H: checkIn(B1006) on the arrival business date
    H->>R: occupy the best clean Double
    R-->>H: none is clean yet
    H->>S: tryReservePhysical(stay) for a free upgrade
    S-->>H: false: no Suite spare on every night
    H->>Q: rooms usable tonight (2) > guests waiting (0): join the line
    H-->>D: Waiting(1), staff told
    A->>H: startCleaning("Rosa")
    H->>K: startNext(urgency: Double 2, Suite 1)
    K-->>A: room 101, although the Suite has waited longer
    A->>H: finishCleaning(101)
    H->>Q: first guest in line
    H->>R: occupy(101, B1006)
    H-->>D: B1006 checked in to 101; guest told "your room is ready"
```

## 9. State Machine Diagrams

**Booking**

```mermaid
stateDiagram-v2
    [*] --> HELD: hold (room and price kept 10 minutes)
    HELD --> CONFIRMED: confirm (card held or charged)
    HELD --> EXPIRED: 10 minutes pass
    HELD --> CANCELLED: guest lets go
    CONFIRMED --> CHECKED_IN: room assigned, upgraded, or after waiting
    CONFIRMED --> CANCELLED: cancel (policy fee)
    CONFIRMED --> NO_SHOW: night audit, never arrived
    CONFIRMED --> RELOCATED: no room tonight
    CHECKED_IN --> CHECKED_OUT: folio settled
    CHECKED_OUT --> [*]
    CANCELLED --> [*]
    EXPIRED --> [*]
    NO_SHOW --> [*]
    RELOCATED --> [*]
```

**Room**

```mermaid
stateDiagram-v2
    [*] --> VACANT_CLEAN
    VACANT_CLEAN --> OCCUPIED: check-in (compare-and-set)
    OCCUPIED --> VACANT_DIRTY: check-out (only by its own guest)
    VACANT_DIRTY --> CLEANING: attendant starts
    CLEANING --> VACANT_CLEAN: attendant finishes; a waiting guest gets it
    VACANT_CLEAN --> OUT_OF_ORDER: repair
    VACANT_DIRTY --> OUT_OF_ORDER: repair
    OUT_OF_ORDER --> VACANT_DIRTY: back in service, needs cleaning
```

## 10. Activity Diagram: Check-in Decisions

```mermaid
flowchart TD
    start([Guest at the desk]) --> valid{Confirmed and arriving on this business date?}
    valid -- no --> refuse[Refuse with the reason]
    valid -- yes --> inLine{Already waiting?}
    inLine -- yes --> place([Tell them their place in line])
    inLine -- no --> others{Others already waiting for this type?}
    others -- no --> clean{Clean room of the booked type?}
    clean -- yes --> occupy[Compare-and-set the best match] --> done([Checked in])
    clean -- no --> better{Better type with a spare room every night, and one clean now?}
    better -- yes --> upgrade[Move the nights to the better type at the booked price] --> done
    better -- no --> usable
    others -- yes --> usable{Rooms usable tonight more than guests waiting?}
    usable -- yes --> wait([Waiting: housekeeping cleans this type first])
    usable -- no --> relocate([Relocated: refund or release the card, pay for the partner hotel])
```

## 11. Inventory, Prices and Money in Detail

### Availability: nightly counts per room type

Each room type keeps, per night, how many rooms are sold and how many are out of order. A stay can be sold when every one of its nights has `sold < sellable`, where

```
physical(night) = rooms - out of order that night
sellable(night) = physical + physical x overbooking% / 100   (rounded down)
```

The check and the reservation of all nights happen under the type's lock, so the last room cannot go to two guests, and a stay is reserved for all its nights or none. Rooms are matched to bookings only at check-in. This is safe: if no night ever has more bookings than rooms, then on every night each guest can be given some room.

| | Nightly counts per type (chosen) | Interval list or tree per room |
|---|---|---|
| Book a stay | O(nights) checks under one lock | Find one room free over the whole interval: O(rooms x log bookings) |
| Fragmentation | None: any free room on each night works | Gaps: a 3-night stay can be refused although every night has a room, just a different one |
| Upgrades, room moves | Change counts | Re-plan room assignments |
| Specific room promised in advance | Not supported (see Q&A) | Natural |
| Overbooking | One number | Awkward: the extra bookings have no room |

`tryReservePhysical` ignores the overbooking allowance. It is used where the night will certainly be used: upgrades (otherwise the upgrade just pushes one of the better type's own guests out) and extensions for guests already in the hotel.

### Prices

```
night rate = base rate -> season -> weekend -> demand (occupancy) -> long stay -> rate plan discount
tax        = 10% of the night rate, rounded half up to the cent, per night
```

| Rule | Example |
|---|---|
| `SeasonRule(1 Jul - 31 Aug, +30%)` | A window may wrap over the new year (20 Dec - 5 Jan). |
| `WeekendRule(Fri, Sat nights, +20%)` | A Friday night is the night that starts on Friday. |
| `OccupancyRule(50% -> +10%, 80% -> +25%)` | The highest step reached applies; occupancy is sold over physical rooms for that night. |
| `LongStayRule(7 nights, -10%)` | Every night of a stay of 7 or more nights. |

A summer week from Thursday 2 July (test `nightsArePricedOneByOneThroughTheRules`): Thursday 100 -> 130.00 (season) -> 117.00 (long stay). Friday 130.00 -> 156.00 (weekend) -> 140.40. Saturday, 90% sold: 156.00 -> 195.00 (demand) -> 175.50. Week: rooms 900.90 + tax 90.09 = 990.99.

Tax is rounded per night because the night audit posts one night at a time. With a rate of 99.95, each night's tax is 9.995, rounded to 10.00, so two nights are 20.00 of tax. Taking 10% of the 199.90 total instead would give 19.99, and the folio would never match the quote.

The quote is computed when the room is held and stored in the booking, so later demand never changes it. A date change is re-priced at the day's prices, but the booking's own nights are left out of the demand count: otherwise moving from Thursday-Saturday to Friday-Sunday would charge the guest a surcharge on Friday that they cause themselves (test `aDateChangeIsNotChargedForItsOwnDemand`).

### Cancellation policies

Notice is measured to arrival: check-in time (15:00) on the arrival date in the hotel's zone. Tiers are tried from the longest notice down, and the first one the notice reaches applies.

| Plan | 48 h or more before arrival | Less than 48 h | No-show | Card |
|---|---|---|---|---|
| Flexible | free | first night (with tax) | first night | held for the first night (the policy's maximum) |
| Non-refundable | whole stay | whole stay | whole stay | charged in full when booking |

Exactly 48 hours before is still free; one second later costs the first night (test `cancellationTiers`). Arbitrary tiers work too, for example 7 days free, 2 days 25%, then the whole stay.

### Folio and money flow

Entries are appended, never edited. Charges are positive, payments negative and refunds positive, so the balance is what the guest still owes.

```
2026-03-02  Minibar                                  8.50
2026-03-02  Room 102, night of 2026-03-02          100.00
2026-03-02  Tax, night of 2026-03-02                10.00
2026-03-03  Card payment                          -118.50     balance 0.00
```

```mermaid
flowchart LR
    guest([Guest]) -- card token --> confirm[Confirm]
    confirm -- authorise or charge --> gateway([Payment gateway])
    confirm -- prepayment --> folio[(Folio)]
    quote[(Locked quote)] -- price of each night --> audit[Night audit]
    audit -- room and tax per night, no-show fee --> folio
    desk[Front desk] -- extras --> folio
    quote -- penalty basis --> cancel[Cancel or no-show]
    cancel -- capture fee or refund --> gateway
    cancel -- fee, payment, refund --> folio
    folio -- balance --> checkout[Check-out]
    checkout -- charge balance, void card hold --> gateway
    checkout -- payment --> folio
```

### Night audit and the business date

A business date, not the wall clock, decides which night it is. The audit runs around 2 a.m. and still closes "yesterday"; a guest who arrives at 1:30 a.m. checks in for the night that has begun (test `theBusinessDateNotTheClockDecidesTheNight`). The audit, in order:

1. Expires holds whose 10 minutes have passed.
2. For each booking, under its lock:
   - In-house guests: charges every night up to today that is not yet charged. A guest still here after the last booked night is charged for that night too, the night is counted as sold, and the guest is flagged.
   - Confirmed guests whose arrival day has passed:
     - if waiting in line, they are relocated;
     - otherwise they are marked as a no-show and charged the policy's no-show fee.
3. Extends repairs that are running late by one night, so a broken room is never sold.
4. Moves the business date on.

Every step checks before acting (nights already charged are skipped, finished bookings are left alone), so a failed audit can run again, and a booking that failed is picked up by the next one.

## 12. Design Patterns, Principles and Best Practices

### Design patterns

| Pattern | Where | Why it fits here |
|---|---|---|
| **Facade** | `HotelService` | Guests, the front desk, housekeeping, maintenance and the scheduler see one small API; inventory, pricing, payments and rooms stay hidden. |
| **State machine** | `BookingStatus.canMoveTo`, `Room` states | Every move is checked in one place; "check in a cancelled booking" or "clean an occupied room" cannot happen. |
| **Strategy** | `PricingRule`, `RoomAssigner`, `CancellationPolicy.Penalty` | Revenue managers change pricing ideas, assignment rules and fee tiers without touching booking code. |
| **Chain (pipeline)** | `PricingEngine` runs the rules in order | Each rule adjusts the previous result; adding a rule is adding a class. |
| **Sealed result types** | `CheckInResult` (`CheckedIn`, `Waiting`, `Relocated`), `Penalty` | Callers must handle every outcome; an exhaustive `switch` breaks the build if one is added. |
| **Idempotent receiver** | `HotelService.once` keyed by the client's request id; payment keys | Retries return the first result; concurrent duplicates wait for it instead of taking a second room. |
| **Compensating action** | Group holds, date changes, failed card holds | No lock spans several types or the payment provider; work is undone instead. |
| **Value objects** | `Money`, `DateRange`, `Quote`, `Offer`, `Cancellation`, `Receipt`, `AuditReport` | Immutable, safe to share across threads, easy to assert on. |
| **Observer (notifications)** | `Notifier` | Booking logic does not know whether messages go by email, text or a staff screen. |

### Principles

| Principle | How it shows up | Why |
|---|---|---|
| **Single responsibility** | Inventory counts nights; pricing prices; the policy decides fees; the folio records money; housekeeping orders cleaning; the facade coordinates. | Each part is tested alone (14 component tests) and together (31 service tests). |
| **Open/closed** | New pricing rule, assignment rule, fee tier or rate plan without editing the engine or the service. | The parts that change most often are plugged in. |
| **Dependency inversion** | Clock, payment gateway, notifier and assigner are injected. | Hold expiry, deadlines, declines and races are deterministic in tests. |
| **Tell, don't ask** | `Room.occupy(bookingId)` either succeeds atomically or not; callers never check status and then set it. | No check-then-act races. |
| **Make illegal states unrepresentable** | `DateRange` refuses check-out on or before check-in; `Quote` must price exactly the stay's nights; booking mutators refuse to run without the booking's lock. | Mistakes fail fast at their source. |
| **Fail safe for the guest** | A declined card or a full new date changes nothing; payments happen before state changes that depend on them. | A guest is never left with neither the old nor the new booking, nor charged for something that did not happen. |

### Best practices

| Practice | Where | Why |
|---|---|---|
| Money in cents, half-up rounding per night | `Money`, `PricingEngine` | Exact sums; folios match quotes to the cent. |
| Append-only folio, corrections as new entries | `Folio` | An audit trail that can always explain a balance. |
| Hotel-local business date | `HotelService.businessDate` | Night audits at 2 a.m., late arrivals and DST changes behave correctly. |
| Idempotency keys from the client, one per action | `HoldRequest.idempotencyKey`, `B1001/guarantee-1`, `B1001/checkout` | Safe retries over unreliable networks. |
| Work out the amount, charge, then change state | `checkOut`, `cancel`, `changeDates` | A failed payment leaves everything as it was. |
| One lock per booking, per type; compare-and-set for rooms | `Booking`, `RoomInventory`, `Room` | Contention only where it is real. |
| Deterministic, adversarial tests | `MutableClock`, latch-started virtual threads, a seeded random stress test | Races, deadlines and retries are shown, not assumed. |

## 13. Concurrency and Thread Safety

| Shared state | Protection | Guarantee (and test) |
|---|---|---|
| Rooms sold per night of a type | `ReentrantLock` per `RoomInventory` | 50 guests holding the last 3 Doubles at once: exactly 3 succeed; 300 tasks doing random holds, confirmations, changes and cancellations leave every night's count equal to the bookings holding it. |
| A booking's status, quote and folio | `ReentrantLock` per `Booking`; mutators check it is held | A confirmation racing a cancellation ends cancelled 30 times out of 30, with the room freed once and no card hold left; check-in racing the night audit is either checked in and charged, or a no-show. |
| Physical room status and occupant | `AtomicReference` compare-and-set on the value | Three desks checking in three guests at once always hand out three different rooms; of 50 grabs of one room exactly one wins. |
| Duplicate requests | `ConcurrentHashMap.putIfAbsent` of a `CompletableFuture` per key | Ten simultaneous retries get the same booking and take one room. |
| Waiting line per type | Monitor on the line; join decisions are made while holding it | Two arrivals cannot both join a line with room for one. |
| Cleaning queue | Monitor in `Housekeeping`; urgency computed before taking it | No other lock is ever taken while it is held. |
| Night audit | One `ReentrantLock`; the business date is volatile | One audit at a time; check-ins read a consistent date. |

**Lock order**: audit, then booking, then waiting line, then inventory, housekeeping or room. Nothing takes a booking lock while holding any of the later ones, so no cycle, so no deadlock. Payment calls happen under the booking's lock. This is deliberate: it serialises the confirmation, the hold timer and cancellations of that one booking, and blocks nothing else.

## 14. Edge Cases and Cross-Questions

| # | Interviewer asks | Answer | Test |
|---|---|---|---|
| 1 | Does a stay ending on the 7th clash with one starting on the 7th? | No: nights exclude the check-out date. | `nightsExcludeTheCheckOutDate` |
| 2 | One night of the stay is full? | The whole stay is refused and no night is touched. | `theTightestNightDecidesAndReservationsAreAllOrNothing` |
| 3 | Last rooms, many guests at once? | Exactly as many succeed as there are rooms. | `theLastRoomsGoToExactlyAsManyGuestsAsThereAreRooms` |
| 4 | The app retries a booking after a timeout? | Same booking returned, one room taken, even for simultaneous retries; same key with another request refused. | `retriedHoldsAreIdempotent` |
| 5 | A refused request, retried later? | Refusals are not remembered; it can succeed once a room frees up. | `refusedHoldsCanBeRetried` |
| 6 | Guest walks away from the payment page? | The hold lapses after 10 minutes, swept or on the next touch; the room is back on sale. | `holdsExpireAndReleaseTheirRoom` |
| 7 | Confirm and cancel at the same moment? | One booking lock: always cancelled, room freed once, no card hold left. | `confirmationAndCancellationOfOneHoldNeverInterleave` |
| 8 | Price rises while the guest pays? | The held price is kept; later guests pay more. | `aHoldLocksTheRoomAndPriceAndConfirmingGuaranteesIt` |
| 9 | Declined card? | Booking stays on hold; another card works. | `aDeclinedCardKeepsTheHold` |
| 10 | Cancelling exactly at the deadline? | Free at 48 h 00 s; first night one second later; non-refundable keeps everything; cancelling twice charges once. | `cancellationsFollowTheRatePlansPolicy`, `cancellationTiers` |
| 11 | New dates are full? | Booking unchanged, the replacement card hold voided. | `changingDatesIsAtomic` |
| 12 | Does a date change pay a surcharge it causes? | No: its own nights are left out of the demand count. | `aDateChangeIsNotChargedForItsOwnDemand` |
| 13 | Change a non-refundable booking, or inside 48 h? | Refused. | `dateChangeRules` |
| 14 | Three rooms for a family, one type short? | Nothing held; rooms already taken are given back. | `groupsAreHeldAllOrNothing` |
| 15 | Which room does a guest get? | Clean, of the booked type, most preferences met, lowest number; asking again changes nothing. | `checkInAssignsRoomsByPreference`, `roomAssignerRanksByPreferences` |
| 16 | Guest arrives before any room is clean? | They wait; their type is cleaned first; they get the room the moment it is clean. | `arrivingGuestsWaitForTheFirstRoomHousekeepingFinishes` |
| 17 | Booked type full at check-in? | Free upgrade only into a type with a spare room on every night; same price. | `freeUpgradesUseOnlySpareRoomsOfTheBetterType` |
| 18 | Oversold and every room taken? | Last to arrive relocated at the hotel's cost, prepayment refunded. | `theLastArrivalIsRelocatedWhenTheHotelIsOversold` |
| 19 | Two desks, same room? | Compare-and-set: never the same room. | `simultaneousCheckInsNeverShareARoom`, `roomsChangeByCompareAndSet` |
| 20 | Guest never arrives? | Night audit: no-show fee by policy, remaining nights back on sale. | `theNightAuditClosesTheDay` |
| 21 | Guest does not leave on the check-out day? | The audit charges the extra night, counts it as sold and flags the guest. | `theNightAuditClosesTheDay` |
| 22 | Guest waited all day and no room freed up? | Relocated by the audit, not marked a no-show. | `guestsStillWaitingAtTheAuditAreRelocated` |
| 23 | Does the bill match the quote? | Tax rounded per night; room and tax postings equal the quote exactly. | `checkOutSettlesTheFolio`, `taxIsRoundedPerNight` |
| 24 | Leaving early? | Flexible pays nights used, non-refundable keeps the rest, same-day departure pays one night; unused nights resold. | `earlyDepartures` |
| 25 | Staying longer when the hotel is "full" only thanks to overbooking? | Refused: extensions need a real room, not the allowance. | `extensionsNeedARealRoom` |
| 26 | Card declined at check-out? | Nothing changes until another card pays. | `aDeclinedCardAtCheckOutChangesNothing` |
| 27 | Minibar before arrival, or negative charges? | Refused. | `extrasAreOnlyForGuestsInHouse` |
| 28 | A room breaks? | Only when empty; oversold nights reported; late repairs extended; back in service needs cleaning. | `outOfOrderRooms`, `outOfOrderRoomsReportOversoldNights` |
| 29 | Check-in racing the night audit? | Either checked in and charged, or a no-show, never both. | `checkInRacingTheNightAuditHasOneOutcome` |
| 30 | Arrives at 1:30 a.m.? | Still the previous business date: checks in for that night. | `theBusinessDateNotTheClockDecidesTheNight` |
| 31 | Past dates, 31 nights, too far ahead, too many guests? | Refused before anything is held. | `invalidStaysAreRefused` |
| 32 | Hundreds of operations at once? | Counts always equal the bookings holding each night, never above the rooms. | `inventoryMatchesBookingsUnderConcurrency` |
| 33 | Payment retried after a timeout? | Same key, same result; key reused for another amount refused. | `paymentsAreIdempotent` |
| 34 | Season over the new year, demand steps? | Wrapping windows; highest step reached. | `seasonsWrapAroundTheNewYearAndDemandUsesTheHighestStep` |

## 15. Scaling to Production

**Storage**
- `inventory(hotel_id, room_type, night, sold, out_of_order, capacity)` with one row per type and night. A hold is one transaction: `UPDATE inventory SET sold = sold + 1 WHERE hotel_id = ? AND room_type = ? AND night >= ? AND night < ? AND sold < capacity` and commit only if the number of rows updated equals the number of nights (else roll back). The row locks give the same all-or-nothing guarantee as the type lock here, at the finer grain of single nights. Under heavy contention, `SELECT ... FOR UPDATE ORDER BY night` avoids lock-order deadlocks between overlapping stays.
- Holds expire through an index on `hold_expires_at` (or a Redis key with a TTL feeding a sweeper), never by scanning all bookings.
- Idempotency table `(client_key, request_hash, booking_id)` with a retention window; the payment provider's own idempotency keys for money.
- Room-level assignments, if ever needed, are protected by a PostgreSQL exclusion constraint `EXCLUDE USING gist (room_id WITH =, stay WITH &&)`.

**Services**
- Search reads a cache of availability and rates per hotel, type and night, updated from inventory changes; the hold re-checks the source of truth.
- A channel manager pushes availability, rates and inventory to booking sites and takes their reservations through the same hold path, so every channel shares one inventory.
- Notifications and accounting exports go through an outbox table written in the booking's transaction, so a message is never lost or sent for a rolled-back change.
- The night audit runs per hotel at 2 a.m. local time, sharded by hotel and time zone; it is idempotent, so a failed run is retried.
- Card holds expire after about 7 days, so bookings far ahead keep a card token (customer consent for merchant-initiated charges) and authorise closer to arrival.
- Reporting: occupancy, ADR (average daily rate) and RevPAR (revenue per available room) come from the folios and inventory, never from bookings alone.

## 16. Design Decisions and Trade-offs

No design is best in every setting. Each row records what this solution chose, what else was considered, why the choice fits these requirements, and what it costs or when the alternative wins.

### Inventory and availability

| Decision | Chosen | Alternatives | Why | Cost / when the alternative wins |
|---|---|---|---|---|
| What is booked | Room type; room chosen at check-in | Specific room at booking | No fragmentation; upgrades and moves are count changes; how real PMSs work | Cannot promise room 305; a hybrid adds per-room blocks on top |
| Availability model | Nightly counts per type | Interval tree per room; bitset per room | O(nights) check, trivially all-or-nothing, overbooking is one number | Needs per-room data anyway for pre-assignment or maintenance planning |
| Lock grain | One lock per type | Global lock; lock per night; optimistic versions | Simple, correct, types independent | Long stays of one type serialise; per-night row locks (database) scale further |
| Overbooking | Fixed percentage per type | No overbooking; forecast per night from no-show history | Simple and explainable | Loses revenue to no-shows; forecasting is better but needs data |
| Accessibility | Separate room types | A feature flag with per-feature counters | The inventory can only promise what it counts | More types to manage and price |

### Booking flow

| Decision | Chosen | Alternatives | Why | Cost / when the alternative wins |
|---|---|---|---|---|
| Two steps | Hold with timer, then confirm | Book and pay in one call; reserve only after payment | The room cannot vanish while the guest types a card; abandoned holds free themselves | Rooms are briefly unavailable to others; a hold can be wasted |
| Price lock | At hold, stored in the booking | Re-price at confirm; quote token with expiry | The guest pays what they saw at the payment page | The hotel misses a demand rise in those minutes |
| Retries | Client idempotency key, single-flight future | Deduplicate by guest and dates | Exact and race-free | Clients must send keys; keys need retention |
| Group holds | Reserve type by type, give back on failure | Lock all types in a fixed order | No multi-lock code; deadlock-free | Others may briefly see rooms that end up given back |
| Date changes | Atomic move under the type lock, re-priced without own demand | Cancel and rebook | The guest never loses the old dates; fair price | Only within one type; type changes would need two locks |

### Prices and policies

| Decision | Chosen | Alternatives | Why | Cost / when the alternative wins |
|---|---|---|---|---|
| Pricing | Ordered rule pipeline per night | One formula; a rules engine; ML price per night | Each idea is a class; nights priced independently | Rule order matters and must be agreed; a revenue system would drive the base rate |
| Rounding | Per night, half up | On the total | Folio postings equal the quote | Can differ by a cent from "10% of the total" |
| Policy | Tiers by notice plus no-show penalty | Fixed rules per plan | Any tier structure without code changes | Policies must be shown clearly to guests |
| Flexible guarantee | Card hold for the policy's maximum | Charge a deposit; no guarantee (release at 6 p.m.) | Late fees and no-shows are collectable; nothing charged up front | Holds expire after days; re-authorisation needed for long lead times |
| Early departure on long stays | Keep the agreed nightly prices | Re-rate the shorter stay (lose the long-stay discount) | Simple and guest-friendly | Some hotels re-rate; would need the rules re-run without the long-stay step |

### Front desk, housekeeping and money

| Decision | Chosen | Alternatives | Why | Cost / when the alternative wins |
|---|---|---|---|---|
| No room at arrival | Upgrade, else wait, else relocate | Always relocate; always wait | Matches front-desk practice and keeps guests in the hotel when possible | More states to reason about |
| Who is relocated | Last to arrive | Lowest-value or shortest booking; non-members | Simple and fair to those already here | Revenue-optimal choices would relocate earlier, before guests arrive |
| Waiting guests | First in line gets the next clean room automatically | Desk calls guests manually | No guest is skipped; no room sits clean while someone waits | Less staff discretion |
| Cleaning order | Urgency computed on request | Stored priority queue | Urgency changes all day; a stored queue goes stale | O(dirty rooms x bookings) per request; production indexes arrivals |
| Folio | Append-only, signed entries | Mutable balance field | Audit trail; corrections visible | Balance computed by summing (tiny per stay) |
| Payment calls | Under the booking's lock | Outside the lock with state checks before and after | Simple exactly-once behaviour per booking | A slow provider delays other actions on that one booking |

## 17. Interview Q&A

Follow-up questions an interviewer typically asks once the design is on the board. Try answering before reading the answer.

### Design

#### Q1. Why book room types rather than rooms?

Because the type is what the guest buys and what the hotel can promise months ahead. If bookings named rooms, stays would fragment the calendar: a 3-night stay could be refused although some room is free each night, just not the same one. With nightly counts per type, a stay is sellable exactly when every night has a free unit, and the actual room is chosen at check-in when the hotel knows which rooms are clean. Upgrades and room moves become count changes instead of re-planning assignments.

#### Q2. Per-night counters or an interval tree per room?

Counters per type and night: the availability check is O(nights), the reservation is all-or-nothing under one lock, and overbooking is a single number. Interval trees per room answer "is room 305 free from the 5th to the 9th?", which matters only when specific rooms are promised in advance or for maintenance planning. A production system can keep both: counts for selling, room-level blocks for the rare pre-assignment.

#### Q3. Why a hold with a timer before payment?

Paying takes a minute or two and can fail. Without a hold, two guests could both reach the payment page for the last room and one would be charged for a room that is gone. The hold reserves the nights and locks the price for 10 minutes; if the guest walks away, the hold lapses (swept regularly, and checked again whenever the booking is touched) and the room is back on sale.

### Availability and concurrency

#### Q4. Two guests want the last room for overlapping dates at the same moment. What happens?

Both requests reach `tryReserve` for the same type, which checks every night and increments them under the type's lock. The first to get the lock takes the room; the second sees a full night and is refused without touching any night. The test fires 50 holds at once at 3 rooms: exactly 3 succeed and every night shows 3 sold.

#### Q5. How would you do this in a database?

One row per type and night. Within one transaction: `UPDATE inventory SET sold = sold + 1 WHERE type = ? AND night >= ? AND night < ? AND sold < capacity`, then commit only if the number of rows updated equals the number of nights, otherwise roll back. Row locks make concurrent holds on the same nights wait for each other; locking rows in night order avoids deadlocks between overlapping stays. Optimistic versions work too, but retry badly under the contention of a sell-out.

#### Q6. How is a retried booking request kept from taking two rooms?

The client sends an idempotency key with each hold. The first request with a key stores a future under it and does the work; a retry with the same key (even one arriving at the same moment) waits for that future and gets the same booking. A key reused for a different request is refused. Refusals are not stored, so a sold-out request can succeed later. Payments use their own keys, such as `B1001/guarantee-1` and `B1001/checkout`.

#### Q7. How do you hold several rooms all or nothing?

Reserve each room type in turn; if one runs short, give back the rooms already taken and refuse the group. This compensating action avoids locking several types at once. The cost is that another guest may briefly see a room as taken that is then given back. Locking all the types in a fixed order would make it truly atomic, at the price of multi-lock code.

#### Q8. How do date changes avoid losing the room?

`RoomInventory.move` frees the old nights and takes the new ones under one lock; if a new night is full, it puts the old nights back before anyone else can grab them. A card hold for the new amount is placed first and voided if the move fails, so a failed change leaves both the booking and the card as they were.

### Prices

#### Q9. How does dynamic pricing work, and how do you add a rule?

Each night is priced on its own through an ordered list of rules: season, weekend, demand (the share of the type sold that night), long stay, then the rate plan's discount and tax. A rule is a function from the night's context and the current rate to a new rate. Adding "early booking discount" is a new `PricingRule` added to the list; nothing else changes.

#### Q10. Prices change while the guest types in their card. Which price applies?

The price computed when the room was held: the quote is stored in the booking and the night audit, fees and check-out all use it. Search results are only a snapshot, and the hold prices again at that moment. A date change re-prices the new dates at the day's prices, leaving the booking's own nights out of the demand count.

#### Q11. Why round tax per night?

Because the night audit posts one night at a time. If the quote rounded tax on the total, the posted nights could differ from the quote by a cent, and every such folio would need a correction. Rounding each night means the postings add up exactly to the quote.

### Policies and money

#### Q12. How are cancellation fees decided, and in which time zone?

The plan's policy lists tiers by notice before arrival, measured to 15:00 on the arrival date in the hotel's time zone, wherever the guest is. The first tier the notice reaches applies; less notice than any tier, or not arriving, costs the no-show penalty. Exactly 48 hours before is free; one second later costs the first night.

#### Q13. Why hold the card for flexible bookings instead of charging?

Nothing is owed unless the guest cancels late or does not come, but then the fee must be collectable. Holding the most the policy could charge (here the first night) guarantees that, and charging happens at check-out. Holds expire after about a week, so long-lead bookings keep a card token and authorise again closer to arrival.

#### Q14. What does the night audit do, and why a business date?

It closes the business day:
- expires holds;
- charges every in-house night not yet charged, including a night a guest stayed past check-out;
- charges no-shows;
- relocates guests who waited all day;
- extends late repairs;
- moves the business date on.

The business date exists because the audit runs after midnight but belongs to the previous day, and a guest arriving at 1:30 a.m. is checking in for the night that began. Every step checks before acting, so the audit can be run again.

#### Q15. What happens to no-shows and early departures?

A no-show is charged the policy's no-show fee (the first night, or the whole stay if non-refundable) and the remaining nights go back on sale. Leaving early frees the unused nights: a flexible stay pays only the nights used (at least one), a non-refundable stay keeps the money for the unused nights.

### Front desk

#### Q16. Why overbook at all, and who gets relocated?

Some guests never arrive, and an empty room earns nothing, so hotels sell a few rooms more than they have, based on history. When everyone comes, the last guest to arrive with no room left is relocated: the hotel refunds or releases their card, books them elsewhere and pays for transport. Revenue-driven hotels decide earlier and pick who to move (short stays, discounted rates), which this design allows by replacing the check-in rule.

#### Q17. When is a guest upgraded?

When no clean room of the booked type is available and a better type has a spare physical room on every night of the stay and a clean room now. "Spare" ignores the overbooking allowance: upgrading into a type that is only full thanks to its allowance would just push one of that type's guests out. The guest keeps the booked price, and the nights move from the booked type to the better one.

#### Q18. A guest arrives before their room is clean. Then what?

If a room of the type will be usable tonight (dirty, being cleaned, or kept by a guest leaving today) and fewer guests are already waiting than such rooms, the guest joins the line for the type and the staff is told. Housekeeping then cleans rooms of types with waiting guests first, and the moment a room is clean, the first guest in line is checked in and told their room is ready. Guests still waiting at the night audit are relocated.

#### Q19. A room breaks. How does the system react?

Maintenance takes it out of order until a date, but only once it is empty and not being cleaned (an occupied room needs the guest moved first). The type's sellable count drops for those nights. Nights already sold beyond the remaining rooms are reported to staff, who can move or relocate guests early. If the repair runs late, the audit extends it a night at a time. When the room returns it must be cleaned first.

### Extensions

#### Q20. How would you add room pre-assignment, for a returning guest who wants room 305?

Keep selling by type, and add per-room blocks: an interval set per room (or a database exclusion constraint) recording pre-assigned stays. Pre-assigning takes a block on the room and still counts one unit of the type. Check-in then honours blocks first and assigns other guests from rooms without a block that night. The counts stay authoritative, so pre-assignment can fail but never oversell.

#### Q21. How does this work across many hotels and booking sites?

Partition everything by hotel: inventory, bookings and audits are per property, so hotels scale independently and audits run at each hotel's local night. Booking sites receive availability and rates from a channel manager and send reservations through the same hold path, so all channels sell from one inventory. Search reads a cache of availability per type and night, and the hold re-checks the source of truth, so a stale cache can disappoint a guest but never oversell.

## 18. Complexity

| Operation | Time |
|---|---|
| Availability or hold for a stay of n nights | O(n) under the type's lock |
| Search over t types | O(t x n x rules) |
| Quote | O(n x rules) |
| Check-in | O(rooms of the type) to find clean rooms, compare-and-set per candidate |
| Night audit | O(bookings x nights per booking) |
| Next room to clean | O(dirty rooms + types x bookings) for urgency |
| Memory | O(types x nights on sale) for inventory, O(bookings + folio entries) |

## 19. Interview Plan (60-90 min)

| Minutes | Focus |
|---|---|
| 0-8 | Clarify: type or room, what a night is, plans and policies, overbooking, payments, groups. |
| 8-20 | Entities and class diagram; booking and room state machines. |
| 20-35 | Availability: nightly counts, all-or-nothing holds, the last-room race, idempotent retries, holds with a timer. |
| 35-47 | Pricing pipeline, price lock, rounding; cancellation tiers, card holds and prepayment. |
| 47-62 | Check-in: assignment, upgrades, waiting and housekeeping, overbooking and relocation. |
| 62-75 | Folio, check-out, early departure, extensions, the night audit and the business date. |
| 75-90 | Concurrency and lock order; database design; channels and many hotels. |

## 20. Project Structure and How to Run

```
hotel-management-system/
├── src/main/java/com/lld/hotel/
│   ├── HotelManagementDemo.java, HotelException.java
│   ├── booking/       HotelService, Booking, BookingStatus, Folio, HoldRequest, GroupRequest, Offer,
│   │                  CheckInResult, Cancellation, Receipt, AuditReport, HotelSettings, Notifier, RoomAssigner
│   ├── inventory/     RoomInventory
│   ├── pricing/       PricingEngine, PricingRule, SeasonRule, WeekendRule, OccupancyRule, LongStayRule,
│   │                  NightContext, Quote, RatePlan, CancellationPolicy
│   ├── housekeeping/  Housekeeping
│   ├── payment/       PaymentGateway, SimulatedPaymentGateway, PaymentDeclinedException
│   └── model/         Money, DateRange, RoomType, Room, RoomStatus, Feature, Guest
└── src/test/java/com/lld/hotel/
    ├── support/MutableClock.java, support/RecordingNotifier.java
    ├── ComponentsTest.java    (nights, inventory, overbooking, pricing, rounding, policies, rooms, housekeeping, payments)
    └── HotelServiceTest.java  (booking flow, races, cancellations, check-in, upgrades, relocation, audit, check-out)
```

```bash
mvn -pl hotel-management-system test
mvn -q -pl hotel-management-system compile exec:java
```
