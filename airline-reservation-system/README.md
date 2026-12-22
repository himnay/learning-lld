# Airline Reservation System

> Design an airline reservation system. Travellers search nonstop and connecting trips across time zones, priced for the whole party. Seats are sold through nested fare classes, with advance-purchase rules and overbooking. A trip of several flights is booked all or nothing, held until it is paid, and ticketed once however often the app retries. Travellers choose seats within the cabin, exit-row and lap-infant rules, or wait on a waitlist for a full fare class. On the day, passengers check in, an oversold gate is resolved with upgrades, volunteers and compensated denied boarding, and cancelled flights and aircraft swaps move people fairly.

Selling a seat sounds like decrementing a counter. The hard parts are elsewhere:
- **Time.** A flight leaves Sydney at 10:00 and lands in Los Angeles at 04:45 on the same date. Connections, holds and check-in windows must compare instants, not local clocks.
- **Revenue management.** The same seat sells at six prices. Cheap classes close as they fill and as departure nears, and every sale uses up the limits of the classes above it.
- **Overbooking.** Roughly one passenger in ten does not show up. Selling exactly the seats flies empty seats; selling too many leaves people at the gate.
- **Connections.** A trip is several flights. Holding the first and failing the second strands a seat, and two buyers racing for the last seat on a shared flight must not both win.
- **Money.** Payment calls are slow and time out. A hold must not expire during the payment, a retry must not charge twice, and the airline may cancel the flight while the card is being charged.
- **People.** Children, lap infants with a limit per aircraft, exit-row rules, families seated together, and a toddler who turns two halfway through the trip.
- **Bad days.** No-shows, oversold gates, cancellations and aircraft swaps, each with rules about who goes first and what they are owed.

This module models all of it in memory:
- Flights stored as instants, and a connection search over a departures index with minimum connection times, per-party pricing and the options nothing beats.
- Nested fare classes with advance purchase, and overbooking from a binomial show-up model.
- All-or-nothing booking under ordered locks, price checks, idempotency keys, holds, and a payment flow that never holds a lock while the provider answers.
- Seats with cabin, exit-row and lap rules, and an allocator that keeps parties together.
- Waitlists per fare class that clear best status first and all or nothing, and end when their class stops selling.
- Check-in and gate closing: no-shows, upgrades, volunteers, denied boarding with compensation by distance.
- Irregular operations: re-accommodation by priority, partial reroutes that keep a round trip's return, aircraft swaps.
- A consistency checker that recomputes every count from the bookings.

---

## Table of Contents

1. [Problem Statement](#1-problem-statement)
2. [Clarifying Questions](#2-clarifying-questions)
3. [Requirements](#3-requirements)
4. [Use Case Diagram](#4-use-case-diagram)
5. [Core Entities](#5-core-entities)
6. [Class Diagram](#6-class-diagram)
7. [Sequence Diagram: Booking a Connection, All or Nothing](#7-sequence-diagram-booking-a-connection-all-or-nothing)
8. [Sequence Diagram: Paying Without Holding a Lock](#8-sequence-diagram-paying-without-holding-a-lock)
9. [Sequence Diagram: Re-accommodating a Cancelled Flight](#9-sequence-diagram-re-accommodating-a-cancelled-flight)
10. [State Machine Diagrams](#10-state-machine-diagrams)
11. [Activity Diagram: Closing the Gate](#11-activity-diagram-closing-the-gate)
12. [Fares, Inventory and Overbooking in Detail](#12-fares-inventory-and-overbooking-in-detail)
13. [Search and Time in Detail](#13-search-and-time-in-detail)
14. [Bookings, Seats and the Airport in Detail](#14-bookings-seats-and-the-airport-in-detail)
15. [Data Flow Diagram: Search, Inventory, Bookings and Money](#15-data-flow-diagram-search-inventory-bookings-and-money)
16. [Design Patterns, Principles and Best Practices](#16-design-patterns-principles-and-best-practices)
17. [Concurrency and Thread Safety](#17-concurrency-and-thread-safety)
18. [Edge Cases and Cross-Questions](#18-edge-cases-and-cross-questions)
19. [Scaling to Production](#19-scaling-to-production)
20. [Design Decisions and Trade-offs](#20-design-decisions-and-trade-offs)
21. [Interview Q&A](#21-interview-qa)
    - [Q1. Why fare classes at all, and why nested limits?](#q1-why-fare-classes-at-all-and-why-nested-limits)
    - [Q2. How do you work out what a class can still sell?](#q2-how-do-you-work-out-what-a-class-can-still-sell)
    - [Q3. Three travellers, and only two Q seats left?](#q3-three-travellers-and-only-two-q-seats-left)
    - [Q4. How many extra seats should a flight sell?](#q4-how-many-extra-seats-should-a-flight-sell)
    - [Q5. Why do passengers from a cancelled flight get seats a normal sale would refuse?](#q5-why-do-passengers-from-a-cancelled-flight-get-seats-a-normal-sale-would-refuse)
    - [Q6. How do you store times when flights cross time zones and the date line?](#q6-how-do-you-store-times-when-flights-cross-time-zones-and-the-date-line)
    - [Q7. How does the connection search work, and how do you stop it exploding?](#q7-how-does-the-connection-search-work-and-how-do-you-stop-it-exploding)
    - [Q8. Cheapest, fastest or fewest stops: which do you show?](#q8-cheapest-fastest-or-fewest-stops-which-do-you-show)
    - [Q9. The price changed between search and booking. What happens?](#q9-the-price-changed-between-search-and-booking-what-happens)
    - [Q10. How do you book several flights atomically?](#q10-how-do-you-book-several-flights-atomically)
    - [Q11. Two people want the last seat. Who gets it?](#q11-two-people-want-the-last-seat-who-gets-it)
    - [Q12. With a lock per flight and per booking, why can you not deadlock?](#q12-with-a-lock-per-flight-and-per-booking-why-can-you-not-deadlock)
    - [Q13. The app times out and retries "book". Why is there only one booking?](#q13-the-app-times-out-and-retries-book-why-is-there-only-one-booking)
    - [Q14. Why hold seats before payment, and for how long?](#q14-why-hold-seats-before-payment-and-for-how-long)
    - [Q15. The hold expires while the card is being charged. What happens?](#q15-the-hold-expires-while-the-card-is-being-charged-what-happens)
    - [Q16. The payment provider times out. Was the card charged?](#q16-the-payment-provider-times-out-was-the-card-charged)
    - [Q17. The airline cancels the flight while the card is being charged. What happens?](#q17-the-airline-cancels-the-flight-while-the-card-is-being-charged-what-happens)
    - [Q18. How would you let a traveller change to another flight?](#q18-how-would-you-let-a-traveller-change-to-another-flight)
    - [Q19. How do you generate booking references and ticket numbers?](#q19-how-do-you-generate-booking-references-and-ticket-numbers)
    - [Q20. How do children and lap infants change prices and seats?](#q20-how-do-children-and-lap-infants-change-prices-and-seats)
    - [Q21. An infant turns two in the middle of the trip. What changes?](#q21-an-infant-turns-two-in-the-middle-of-the-trip-what-changes)
    - [Q22. Two people click the same seat at the same moment. What happens?](#q22-two-people-click-the-same-seat-at-the-same-moment-what-happens)
    - [Q23. How do you seat a family together?](#q23-how-do-you-seat-a-family-together)
    - [Q24. Who clears from the waitlist, and why every flight or none?](#q24-who-clears-from-the-waitlist-and-why-every-flight-or-none)
    - [Q25. What happens to a waitlist request when its fare class stops selling?](#q25-what-happens-to-a-waitlist-request-when-its-fare-class-stops-selling)
    - [Q26. Walk through closing an oversold gate.](#q26-walk-through-closing-an-oversold-gate)
    - [Q27. How is denied boarding compensated?](#q27-how-is-denied-boarding-compensated)
    - [Q28. Why does missing the first flight cancel the rest of the trip?](#q28-why-does-missing-the-first-flight-cancel-the-rest-of-the-trip)
    - [Q29. A flight is cancelled. Who gets the scarce seats?](#q29-a-flight-is-cancelled-who-gets-the-scarce-seats)
    - [Q30. How do you reroute only part of a trip and keep a round trip's return?](#q30-how-do-you-reroute-only-part-of-a-trip-and-keep-a-round-trips-return)
    - [Q31. What happens when a smaller aircraft replaces the scheduled one?](#q31-what-happens-when-a-smaller-aircraft-replaces-the-scheduled-one)
    - [Q32. How are refunds worked out?](#q32-how-are-refunds-worked-out)
    - [Q33. How do you know the books balance?](#q33-how-do-you-know-the-books-balance)
    - [Q34. How would this scale to a real airline?](#q34-how-would-this-scale-to-a-real-airline)
22. [Complexity](#22-complexity)
23. [Interview Plan (60-90 min)](#23-interview-plan-60-90-min)
24. [Project Structure and How to Run](#24-project-structure-and-how-to-run)

---

## 1. Problem Statement

An airline sells seats on scheduled flights between airports in different time zones.
- **Search.** Travellers search by origin, destination, date, cabin and party, and see nonstop and connecting trips priced for everyone travelling.
- **Fares.** Each cabin sells through fare classes: the same seat at different prices, with different refund and advance-purchase rules. The cheap classes close first.
- **Overbooking.** A flight may sell more seats than the aircraft has, because some passengers do not show up.
- **Booking.** A booking holds seats on every flight of a trip for a short time. The traveller then pays and gets one ticket per person. Bookings can be cancelled, with refunds that depend on the fare.
- **Seats and waitlists.** Travellers choose seats within the rules, or join a waitlist for a full fare class.
- **The airport.** Passengers check in, the gate closes, and an oversold flight is resolved fairly.
- **Disruptions.** Flights are cancelled and aircraft are swapped, and the people affected are moved or refunded.

## 2. Clarifying Questions

| Question | Assumption |
|---|---|
| Time zones? | Every airport has a zone. A flight is scheduled in local time at its origin and stored as departure and arrival instants. Its id is "number/local date", such as `301/2026-12-20`. |
| What is a trip? | 1 to 8 flights in one booking. Each leaves from where the previous one landed, no sooner than that airport's minimum connection time. A long gap is a stopover, so a round trip is one booking with two journeys. |
| Who travels? | 1 to 9 people per booking. Under 2 on the day of a flight is a lap infant (no seat, 10% of the fare, no tax); under 12 a child (75%); otherwise an adult. Every booking needs an adult and every infant an adult's lap. Each aircraft carries a limited number of lap infants. |
| Cabins and fares? | Business and economy, each with a ladder of fare classes from the highest down. A class has a price, a booking limit as a share of the cabin, a refund rule and an advance-purchase rule. A party flies in one class on each flight. |
| Taxes? | 25.00 per seated passenger per flight (configurable). |
| Overbooking? | A policy per flight: none, a fixed number of extra seats, or a binomial show-up model with a risk limit. |
| How long is a hold? | 20 minutes, and never past one hour before departure, when sales close. |
| Payment? | An external gateway, idempotent per key. Paying issues one ticket number per traveller. |
| Seats? | Optional when booking; check-in assigns the rest. Exit rows are for travellers aged 15 or older without a lap infant. |
| Waitlist? | Per fare class, priced when joining. It clears best loyalty status first, then first come, first served. A cleared booking has 24 hours to pay. |
| Check-in? | From 24 hours to 45 minutes before departure, for the whole booking at once. |
| Oversold gate? | No-shows free their seats first. Then come upgrades, volunteers (a 300.00 voucher per seat), and finally denied boarding with compensation by distance, in the style of EU261. |
| Refunds? | Within 24 hours of booking a trip at least 7 days away: everything. Otherwise refundable fares return fare and taxes, and other fares the taxes only. An airline cancellation refunds everything unflown. |
| Out of scope | Voluntary changes to other flights (see the Q&A), fare construction for multi-city trips, codeshares and other airlines, bags and meals, loyalty miles, real payments, passport and visa checks, schedule changes of a few minutes. Discussed in the Q&A. |

## 3. Requirements

**Functional**
- Network:
  - airports with zones, minimum connection times and coordinates;
  - aircraft with seat maps (cabins, blocks, exit rows) and an infant limit;
  - flights with a fare ladder and an overbooking policy.
- Search: trips leaving on a local date, with up to 2 stops, layovers up to 6 hours and journeys up to 36 hours, priced for the party; and the options nothing beats on price, time and stops.
- Booking:
  - hold every flight of a trip or none, at today's price, and refuse if it now costs more than the traveller accepted;
  - retry safely with an idempotency key;
  - pay and issue tickets; a declined payment keeps the hold;
  - cancel, with refunds by fare; expire unpaid holds.
- Seats: choose and change seats within the cabin, exit-row and lap rules.
- Waitlist: join for a fare class; clear by itself; end when the class or the flight stops selling.
- Airport: check in; volunteer; close the gate (no-shows, forfeited onward flights, upgrades, volunteers, denied boarding, compensation, rebooking).
- Disruptions: cancel a flight and re-accommodate or refund everyone; change the aircraft.
- Reading: a booking with its history, availability by fare class, taken seats, a waitlist, and a consistency check.

**Non-functional**
- **Never sell past the policy.** Seats sold never exceed what any class may sell, however many requests run at once.
- **All or nothing.** A booking, a rebooking and a waitlist clearance change every flight involved, or none.
- **No double charges and no lost money.** Payments are idempotent, and a payment that races a cancellation is refunded.
- **No deadlocks.** Locks are always taken in one order; the stress test runs under a timeout.
- **Fairness that can be explained.** Every priority (waitlist, gate, re-accommodation) is one written comparator.
- **Times are instants.** Local times appear only at the edges, for people.
- **The books balance.** `check()` recomputes seats sold per class, infants, seat maps, passenger lists, tickets, holds and waitlists from the bookings, and finds nothing wrong.

## 4. Use Case Diagram

```mermaid
flowchart LR
    traveller(["Traveller"])
    agent(["Airport agent"])
    ops(["Operations control"])
    gateway(["Payment provider"])
    scheduler(["Scheduler"])
    subgraph airline ["Airline Reservation System"]
        search(["Search trips"])
        book(["Book a trip: every flight or none"])
        pay(["Pay and get tickets"])
        cancel(["Cancel and get a refund"])
        seat(["Choose seats"])
        wait(["Join or leave a waitlist"])
        checkin(["Check in"])
        volunteer(["Volunteer for a later flight"])
        gate(["Close the gate"])
        disrupt(["Cancel a flight or swap its aircraft"])
        sweep(["Expire holds, end dead waitlists, retry unanswered payments"])
        audit(["Check consistency"])
    end
    traveller --> search
    traveller --> book
    traveller --> pay
    traveller --> cancel
    traveller --> seat
    traveller --> wait
    traveller --> checkin
    traveller --> volunteer
    agent --> checkin
    agent --> gate
    ops --> disrupt
    ops --> audit
    scheduler --> sweep
    pay --> gateway
    cancel --> gateway
    disrupt --> gateway
```

## 5. Core Entities

| Entity | Responsibility |
|---|---|
| `ReservationService` | Facade for bookings: search, book, waitlist, pay, cancel, seats, the sweeper, reading and `check()`. Owns the bookings, idempotency keys and waitlists, and the lock order. |
| `DepartureControl` | Check-in, volunteers and closing the gate. |
| `DisruptionService` | Cancelled flights and aircraft swaps. |
| `FlightCatalog` | Airports, and flights indexed by origin and departure instant in a skip list per airport. |
| `Flight` | Number, local date, origin, destination, departure and arrival instants. |
| `FlightInventory` | A flight's changing state behind its lock: status, aircraft, a `CabinInventory` per cabin, seat map, passenger list, infants and the check-in counter. |
| `CabinInventory` | Seats sold per fare class, nested availability, capacity and authorized seats. |
| `FareLadder`, `FareBucket` | A flight's fare classes, highest first: price, booking limit, refund rule, advance purchase. |
| `OverbookingPolicy` | Authorized seats from capacity: none, fixed extra seats, binomial. |
| `Airport`, `AircraftType`, `Seat`, `SeatPosition` | Zone, minimum connection time and coordinates; a seat map built from rows and block patterns such as `"AB|CD"`, with positions and exit rows. |
| `ConnectionSearch`, `SeatRule`, `SearchLimits`, `Itinerary`, `PricedLeg` | The walk over the departures index; which class a flight offers (normal sale, one class, protection); stop and time limits; a priced trip and one of its flights. |
| `Pricing`, `Money` | Child and infant shares and the tax; exact cents with half-up rounding and splitting that adds up. |
| `Booking`, `Segment` | The booking record (a PNR): passengers, one segment (coupon) per flight with its fare frozen when sold, seats, tickets, status, money and history. |
| `Passenger`, `Traveler`, `PassengerType`, `Tier` | A traveller in a booking, typed by age on each flight's date; loyalty status. |
| `SeatAllocator` | Seats a party together: one block, else one row, else scattered, keeping exit rows for those allowed. |
| `RecordLocators`, `TicketNumbers` | Six-character references without look-alike characters; ticket numbers with a check digit. |
| `Compensation` | Denied-boarding compensation by distance and delay. |
| `PaymentGateway`, `PaymentResult`, `Notifier` | The payment provider and the message outbox, injected. |
| `BookingRequest`, `BookingView`, `SegmentView`, `BoardingPass`, `CheckInResult`, `GateReport`, `DisruptionReport`, `BucketAvailability` | Immutable requests and answers. |
| `ReservationException`, `PriceChangedException` | Errors written for people; the second carries the new price. |

## 6. Class Diagram

```mermaid
classDiagram
    direction LR
    class ReservationService {
        -Map bookings
        -Map attempts
        -Map waitlists
        +search(SearchRequest) List~Itinerary~
        +book(BookingRequest) BookingView
        +joinWaitlist(BookingRequest, char) BookingView
        +pay(String) BookingView
        +cancel(String) BookingView
        +selectSeat(String, String, String, String) BookingView
        +expireHolds() int
        +check() List~String~
    }
    class DepartureControl {
        +checkIn(String, String) CheckInResult
        +volunteer(String, String)
        +closeFlight(String) GateReport
    }
    class DisruptionService {
        +cancelFlight(String, String) DisruptionReport
        +changeAircraft(String, AircraftType) List~String~
    }
    class FlightCatalog {
        +addFlight(Flight, AircraftType, FareLadder, OverbookingPolicy) FlightInventory
        +departures(String, Instant, Instant) List~FlightInventory~
    }
    class FlightInventory {
        -ReentrantLock lock
        -FlightStatus status
        -Map seatHolders
        -Set bookings
        +cabin(Cabin) CabinInventory
        +freeSeats(Cabin) List~Seat~
        +changeAircraft(AircraftType) Map
    }
    class CabinInventory {
        -int capacity
        -int authorized
        -int[] sold
        +available(int, Instant, Instant) int
        +cheapestOpen(int, Instant, Instant) OptionalInt
        +sell(int, int)
        +release(int, int)
    }
    class FareBucket {
        +char code
        +Money price
        +int limitPercent
        +boolean refundable
        +Duration advancePurchase
    }
    class OverbookingPolicy {
        <<interface>>
        +authorized(int) int
    }
    class Flight {
        +String number
        +LocalDate date
        +Instant departure
        +Instant arrival
    }
    class Airport {
        +String code
        +ZoneId zone
        +Duration minimumConnection
    }
    class AircraftType {
        +seats(Cabin) List~Seat~
        +infantLimit() int
    }
    class ConnectionSearch {
        +search(Airport, Airport, Instant, Instant, Cabin, List, SeatRule) List~Itinerary~
        +offer(FlightInventory, Cabin, List, SeatRule) Optional
        +bestOptions(List) List~Itinerary~
    }
    class SeatRule {
        <<interface>>
        +bucket(FlightInventory, Cabin, int, int, Instant) OptionalInt
    }
    class Itinerary {
        +List~PricedLeg~ legs
        +Money baseFare
        +Money taxes
        +dominates(Itinerary) boolean
    }
    class Booking {
        -ReentrantLock lock
        -BookingStatus status
        -Instant holdUntil
        -Money total
        -Money paid
        -Money refunded
    }
    class Segment {
        -char fareClass
        -int bucket
        -Cabin cabin
        -CouponStatus status
        -Map seats
    }
    class Passenger {
        +String id
        +LocalDate birthDate
        +Tier tier
        +typeOn(LocalDate) PassengerType
    }
    class PaymentGateway {
        <<interface>>
        +charge(String, Money) PaymentResult
        +refund(String, Money)
    }
    class Notifier {
        <<interface>>
        +send(String, String)
    }
    ReservationService --> FlightCatalog
    ReservationService --> ConnectionSearch
    ReservationService --> PaymentGateway
    ReservationService --> Notifier
    ReservationService "1" o-- "*" Booking
    DepartureControl --> ReservationService
    DisruptionService --> ReservationService
    FlightCatalog "1" o-- "*" FlightInventory
    FlightInventory --> Flight
    FlightInventory --> AircraftType
    FlightInventory "1" *-- "2" CabinInventory
    FlightInventory --> OverbookingPolicy
    CabinInventory "1" o-- "*" FareBucket
    Flight --> Airport
    ConnectionSearch --> SeatRule
    ConnectionSearch ..> Itinerary
    Booking "1" *-- "1..9" Passenger
    Booking "1" *-- "1..8" Segment
    Segment --> FlightInventory
```

## 7. Sequence Diagram: Booking a Connection, All or Nothing

```mermaid
sequenceDiagram
    actor T as Traveller
    participant R as ReservationService
    participant K as Idempotency keys
    participant F1 as Flight 201
    participant F2 as Flight 202
    participant N as Notifier
    T->>R: book(key, flights 201 and 202, party, accepted 160.00)
    R->>K: putIfAbsent(key, what the request asks for)
    alt key seen before
        K-->>R: the first attempt
        R-->>T: the same booking, or "already used for a different request"
    else new key
        R->>R: checkTrip: airports match, minimum connection, party rules
        R->>R: lock the new booking
        R->>F1: lock (flights in id order)
        R->>F2: lock
        R->>F1: offer: cheapest class with room for the whole party
        R->>F2: offer
        alt a flight has no room
            R-->>T: "Flight 202 has no seats left" and nothing was sold
        else the total is above what was accepted
            R-->>T: PriceChangedException with the new total
        else every flight has room
            R->>F1: sell(class, seats)
            R->>F2: sell(class, seats)
            R->>N: booking holds 201 and 202, pay by the deadline
            R-->>T: HELD until the earlier of now plus 20 minutes and sales close
        end
        R->>F2: unlock everything, in reverse order
    end
```

## 8. Sequence Diagram: Paying Without Holding a Lock

```mermaid
sequenceDiagram
    actor T as Traveller
    participant R as ReservationService
    participant B as Booking
    participant P as Payment provider
    participant S as Sweeper
    T->>R: pay(locator)
    R->>B: lock. HELD becomes PAYMENT_PENDING, payment key pay-LOCATOR-attempt
    Note over R,B: a hold already past its deadline expires here instead
    R->>B: unlock
    R->>P: charge(key, amount), no lock held
    S->>R: expireHolds()
    R->>B: PAYMENT_PENDING is not HELD, so it is left alone
    P-->>R: approved, declined, or no answer at all
    R->>B: lock again
    alt no answer (a timeout)
        R->>B: still PAYMENT_PENDING, marked in doubt, seats kept
        R-->>T: "did not answer", the same key is retried by the traveller or the sweeper
    else still PAYMENT_PENDING and approved
        R->>B: TICKETED, one ticket number per traveller
        R-->>T: tickets
    else still PAYMENT_PENDING and declined
        R->>B: back to HELD with the same deadline
        R-->>T: "declined, stays held until" the deadline
    else the airline cancelled the trip meanwhile
        R->>P: refund(refund key, amount)
        R-->>T: "cancelled while the payment ran, any charge was refunded"
    end
```

## 9. Sequence Diagram: Re-accommodating a Cancelled Flight

```mermaid
sequenceDiagram
    actor O as Operations
    participant D as DisruptionService
    participant F as Flight 121
    participant R as ReservationService
    participant S as ConnectionSearch
    participant G as Flight 122
    participant P as Payment provider
    O->>D: cancelFlight(121, "a snowstorm")
    D->>F: lock, CANCELLED, copy the passenger list, unlock
    D->>D: order bookings by status, then business first, then booked first
    loop each booking in that order
        D->>R: rebook(booking, 121)
        R->>R: lock the booking, plan the journey to replace, unlock
        R->>S: search from the journey's start to its end, protection rule, no locks
        S-->>R: options arriving in time for the next journey, soonest first
        alt nothing found
            R->>R: cancelInvoluntarily: release seats, refund everything unflown
            R->>P: refund(refund-LOCATOR, amount)
        else found
            R->>G: lock the booking, then the old and new flights in id order
            alt booking unchanged and the seats still free
                R->>G: release the old coupons, sell new ones in the top class
                R-->>D: rebooked
            else something changed meanwhile
                R->>R: put everything back, search again (at most 5 tries)
            end
        end
    end
    D->>R: end the flight's waitlist
    D-->>O: rebooked, refunded, waitlist requests ended
```

## 10. State Machine Diagrams

### A booking

```mermaid
stateDiagram-v2
    [*] --> HELD : book
    [*] --> WAITLISTED : join a waitlist
    WAITLISTED --> HELD : room on every flight in the class
    WAITLISTED --> CANCELLED : traveller leaves, or the flight is cancelled
    WAITLISTED --> EXPIRED : class or sales closed, or the flight left
    HELD --> PAYMENT_PENDING : pay
    PAYMENT_PENDING --> HELD : declined
    PAYMENT_PENDING --> PAYMENT_PENDING : no answer, retried with the same key
    PAYMENT_PENDING --> TICKETED : approved
    PAYMENT_PENDING --> CANCELLED : airline cancelled meanwhile, charge refunded
    HELD --> EXPIRED : hold ran out
    HELD --> CANCELLED : traveller cancels, or no flight can take it
    TICKETED --> TICKETED : seats chosen, checked in, rebooked
    TICKETED --> CANCELLED : traveller cancels, or no flight can take it
    CANCELLED --> [*]
    EXPIRED --> [*]
```

`PAYMENT_PENDING` is what keeps a hold alive while the provider answers: the sweeper only expires `HELD` bookings, and `cancel` asks the traveller to try again in a moment. A payment the provider never answered stays `PAYMENT_PENDING`, because money may have moved, until a retry with the same key gets an answer.

### A coupon (one flight of a booking)

```mermaid
stateDiagram-v2
    [*] --> OPEN : sold
    OPEN --> CHECKED_IN : check in
    CHECKED_IN --> FLOWN : gate closes, on board
    OPEN --> NO_SHOW : gate closes without a check-in
    OPEN --> FORFEITED : an earlier flight was a no-show
    CHECKED_IN --> Replaced : volunteered, or denied boarding
    OPEN --> Replaced : flight cancelled
    Replaced --> [*] : a new OPEN coupon on the new flight
    FLOWN --> [*]
    NO_SHOW --> [*]
    FORFEITED --> [*]
```

### A flight

```mermaid
stateDiagram-v2
    [*] --> SCHEDULED
    SCHEDULED --> SCHEDULED : sales, seats, check-in, aircraft swaps
    SCHEDULED --> CLOSED : gate closes
    SCHEDULED --> CANCELLED : operations cancel it
    CLOSED --> [*]
    CANCELLED --> [*]
```

## 11. Activity Diagram: Closing the Gate

```mermaid
flowchart TD
    start(["closeFlight"]) --> sweep["Expire unpaid holds"]
    sweep --> close["Flight becomes CLOSED: no more sales, seat changes or check-ins"]
    close --> lockall["Lock every booking on the flight, then the flight"]
    lockall --> ready{"Ticketed and checked in?"}
    ready -- no --> noshow["NO_SHOW: free the seats, later flights FORFEITED"]
    ready -- yes --> hasseats{"Everyone in the party has a seat?"}
    hasseats -- yes --> onboard["Seated"]
    hasseats -- no --> waiting["Waiting, best first: status, fare paid per seat, check-in order"]
    waiting --> fits{"Does the first waiting party fit in the free seats?"}
    fits -- yes --> onboard
    fits -- no --> upgrade{"Does a seated economy party fit in free business seats?"}
    upgrade -- yes --> up["Upgrade the best such party, freeing its economy seats"] --> fits
    upgrade -- no --> vol{"A volunteer in this cabin?"}
    vol -- yes --> offload["Offload the smallest volunteer party that covers the gap: voucher and a later flight"] --> fits
    vol -- no --> deny["Deny the lowest-priority waiting party: compensation, a later flight or a refund"] --> fits
    onboard --> flown["FLOWN"]
    flown --> waitlists["End the flight's waitlist; clear waitlists where no-shows freed seats"]
    noshow --> waitlists
    waitlists --> report(["GateReport"])
```

## 12. Fares, Inventory and Overbooking in Detail

### Fare classes are nested

`FareLadder.standard(economy, business)` builds the ladder every flight in the tests and demo uses:

| Class | Cabin | Price | Booking limit | Rules |
|---|---|---|---|---|
| J | Business | the business fare | 100% | refundable |
| C | Business | 70% of it | 60% | 7 days ahead |
| Y | Economy | 300% of the economy fare | 100% | refundable |
| M | Economy | 200% | 70% | |
| K | Economy | 140% | 45% | 7 days ahead |
| Q | Economy | the economy fare | 20% | 14 days ahead |

A ladder is checked when built: the top class can sell every seat, prices and limits never grow going down, and codes are unique.

Limits are **nested**. Q's seats are also K's, M's and Y's, so a sale in Q uses up every limit above it, and a sale in Y squeezes every class below. What class `i` can still sell is the tightest of its own limit and every limit above it:

```
limit(top) = authorized seats
limit(j)   = authorized seats x percent(j) / 100
available(i) = min over classes j from the top down to i of ( limit(j) - seats sold in j and every class below it )
```

The demo's flight 111 has 16 economy seats, so the limits are Y 16, M 11, K 7 and Q 3. Ann and Ben take two Q seats. Cy and Di need two seats in one class, but only one Q seat is left, so both pay K. Eve, alone, still gets the last Q seat:

| Class | Price | Limit | Sold | Can sell |
|---|---|---|---|---|
| Y | 240.00 | 16 | 0 | 11 |
| M | 160.00 | 11 | 0 | 6 |
| K | 112.00 | 7 | 2 | 2 |
| Q | 80.00 | 3 | 3 | 0 |

**Advance purchase** closes a class some days before departure (`FareBucket.onSale`). On 1 December the same flight shows every class open for 20 December, Q closed for 10 December, and Q and K closed for 5 December.

**One class for the party.** `cheapestOpen(seats)` walks up from the cheapest class and takes the first with room for every seated traveller; lap infants take no seat. The whole party pays that class on that flight, so one coupon has one fare and one set of rules.

### Overbooking

Authorized seats come from the flight's `OverbookingPolicy`, and every booking limit is a share of them, so overbooking flows through every class:
- `none()`: authorized seats equal the seats.
- `extraSeats(n)`: a fixed number more; an empty cabin stays empty.
- `binomial(showRate, maxRisk)`: the largest number N whose chance of more than `capacity` passengers turning up, P(Bin(N, showRate) > capacity), stays at or below `maxRisk`, capped at twice the capacity. The tail is summed in logarithms so that large flights do not underflow.

With 90% of passengers turning up and at most a 5% risk:

| Seats | Sell | Risk of too many passengers | Risk if selling one more |
|---|---|---|---|
| 16 | 16 | 0% | 16.7% |
| 30 | 31 | 3.8% | 15.6% |
| 180 | 193 | 4.5% | 7.3% |

A small cabin cannot be overbooked safely, while a big one sells 7% more at the same risk: the law of large numbers. When the model is wrong, the gate resolves it (section 14).

### Prices

- Each traveller pays per flight: the adult fare, 75% for a child, 10% for a lap infant. Tax is 25.00 per seated passenger per flight; lap infants pay none. An adult, a child and an infant on a 100.00 Q fare pay 100 + 75 + 10 = 185.00 plus 50.00 in taxes.
- The type comes from the traveller's age **on the date of each flight**, so a toddler turning two mid-trip pays an infant fare out and a child fare home.
- `Money` holds cents in a `long`. Percentages round half up, and `split(n)` hands the spare cents to the first parts so that the parts always add up; a rebooking uses it to spread a fare over new flights.

## 13. Search and Time in Detail

### Instants inside, local times at the edges

`Flight.of(number, origin, destination, localDeparture, duration)` turns the local departure at the origin into an instant and adds the duration. Local times are computed back only for display:

```
301/2026-12-20  JFK Sun 20 Dec 19:00 -> LHR Mon 21 Dec 07:00  (7h in the air, 5,540 km)
    stored as 21 Dec 00:00 UTC -> 21 Dec 07:00 UTC
901/2026-12-20  SYD Sun 20 Dec 10:00 -> LAX Sun 20 Dec 04:45  (13h 45m in the air, 12,061 km)
    stored as 19 Dec 23:00 UTC -> 20 Dec 12:45 UTC
```

- Flight 901 crosses the date line and lands "before" it left in local time; nothing breaks, because no rule compares local times.
- Daylight-saving changes are handled by `ZoneId` when converting.
- The id carries the local date at the origin, which is the date printed on the ticket.
- Connection times, holds, sales close, check-in windows, advance purchase and journey grouping all compare instants.

### The connection search

`ConnectionSearch` is a depth-first walk over a time-dependent graph:
- **Departures index.** `FlightCatalog` keeps a `ConcurrentSkipListMap` per airport, from departure instant to the flights leaving then. Asking for the flights that leave in a window costs O(log n + k).
- **First flights** leave the origin during the requested local day.
- **Onward flights** leave the landing airport between arrival plus its minimum connection time and arrival plus 6 hours.
- **The walk stops** at the destination, after 2 stops, when the journey would pass 36 hours, or at an airport already visited.
- **Each flight is offered as it is reached.** The flight is locked briefly, its `SeatRule` picks a class for the party, and a sold-out flight cuts its whole subtree.
- **Prices** are worked out per traveller per flight, and the results are sorted cheapest first, then shortest, then earliest.

In the demo, 201 then 203 is never offered: 203 leaves Chicago 30 minutes after 201 lands, and Chicago needs 50.

### The options nothing beats

An option dominates another when it is no dearer, no slower and has no more stops, and is strictly better in at least one of them. `bestOptions` keeps the options no other option dominates (the Pareto front):

```
201 SFO 07:00-ORD 13:00, 204 ORD 18:00-JFK 21:00 | 11h, 1 stop | 160.00        best: cheapest
201 SFO 07:00-ORD 13:00, 202 ORD 14:30-JFK 17:30 | 7h 30m, 1 stop | 170.00     best: a middle way
201 SFO 07:00-ORD 13:00, 205 ORD 16:00-JFK 19:00 | 9h, 1 stop | 180.00         dominated by 201 + 202
101 SFO 08:00-JFK 16:30 | 5h 30m, nonstop | 205.00                           best: fastest, nonstop
```

### Seat rules: one walk, three questions

| Rule | Used by | What a flight offers |
|---|---|---|
| `SeatRule.sale(cutoff)` | Search and booking | The cheapest open class with room for the party, until 1 hour before departure |
| `SeatRule.fareClass(code, cutoff)` | Waitlists | Only the requested class |
| `SeatRule.protection(cutoff)` | Rebooking after a cancellation or an offload | Any unsold physical seat (seats minus sold), held in the top class, until check-in closes |

Every rule also requires the flight to be scheduled, the cutoff not to have passed, and room for the party's lap infants.

## 14. Bookings, Seats and the Airport in Detail

### Holding before paying

- **Hold.** A booking holds its seats for 20 minutes, never past sales close one hour before the first departure. The sweeper (`expireHolds`, run every minute in production) releases expired holds and offers the seats to the waitlists. It also ends waitlist requests that can no longer clear, and retries payments the provider did not answer.
- **Price check.** Booking prices every flight again under the locks. If the trip now costs more than the traveller accepted, it fails with `PriceChangedException` carrying the new total. The app shows it, and the traveller retries with `request.accepting(newTotal)` under the same key. A lower price is simply charged.
- **Idempotency.** The first request for a key stores a `CompletableFuture` with a fingerprint: flights, cabin and travellers, without the price. A concurrent duplicate waits for that future and returns the same booking. Another request under the same key is refused, and a failed attempt is forgotten so that the retry can succeed.
- **References.** A record locator has 6 characters from a 31-symbol alphabet without I, L, O, 0 and 1, about 887 million codes, and is checked for uniqueness. Ticket numbers are `999-` plus a 9-digit serial and a check digit (the serial mod 7), as on real tickets.

### Paying in three steps

1. Under the booking's lock: `HELD` becomes `PAYMENT_PENDING`, and the payment key `pay-LOCATOR-attempt` is chosen. A hold past its deadline expires instead.
2. With no lock held: the gateway charges. A slow provider blocks nobody.
3. Under the lock again:
   - approved: `TICKETED`, with one ticket per traveller;
   - declined: back to `HELD` with the same deadline;
   - the airline cancelled the trip meanwhile: the charge is refunded under its own key, and the traveller is told.

A booking rebooked by the airline during step 2 stays `PAYMENT_PENDING` and is ticketed on its new flights.

**No answer.** If the provider times out, nobody knows whether the card was charged, so the system never guesses:
- the booking stays `PAYMENT_PENDING` with its seats, marked in doubt;
- the traveller paying again, or the next sweep, sends the same payment key again;
- the provider either returns its first answer (it had charged) or charges now (it never got the request); either way the card is charged once, and the answer is applied as usual.

### Cancelling and refunds

| Situation | Refund |
|---|---|
| Within 24 hours of booking a trip at least 7 days away | Fare and taxes |
| Refundable fare (J or Y) | Fare and taxes of the unflown flights |
| Any other fare | Taxes of the unflown flights |
| The airline cancels and cannot rebook, or denies boarding with no later flight | Everything unflown, whatever the fare |
| An unpaid hold | Nothing was paid; the seats go back |

A refund never exceeds what was paid minus what was already refunded. The refund key is fixed per booking, so a retried refund moves no money twice, and cancelling again returns the same result.

### Seats

`selectSeat` refuses, in order:
- a seat after check-in, or after check-in closes;
- a seat for a lap infant;
- a seat that does not exist, or is in another cabin;
- a taken seat;
- an exit row for anyone under 15, or for an adult holding a lap infant.

Lap infants are paired with adults in the order the travellers were listed. Choosing a new seat gives up the old one.

`SeatAllocator.together` seats a party at check-in, at the gate, after an upgrade and after an aircraft swap:
1. adjacent seats in one block of one row (side by side, not across an aisle);
2. otherwise any seats in one row;
3. otherwise scattered: passengers kept out of exit rows choose first from the other seats, then everyone else takes the frontmost seats left.

Exit rows are skipped in steps 1 and 2 unless everyone in the party may sit there.

### Waitlists

- **Joining.** Only for a class that exists, is still sold, and is full on at least one flight; otherwise the answer is "book it instead". The price is fixed when joining.
- **Order.** Best loyalty status, then the time of joining.
- **Clearing.** Runs after every release: a cancellation, an expiry, a no-show, a rebooking or an aircraft swap. Each candidate is cleared under its own locks, on every flight or none. Clearing is first-fit: a party too big for the free seats does not block a smaller one behind it.
- **Cleared.** The booking becomes `HELD` with 24 hours to pay, never past sales close, and the traveller is told.
- **Ending.**
  - The sweeper ends a request as soon as its class stops selling (advance purchase) or sales close.
  - The gate ends the requests still waiting.
  - A cancelled flight ends them as cancelled.

### Check-in and boarding

- Check-in is open from 24 hours to 45 minutes before departure, for a ticketed booking, and covers the whole party. Checking in again returns the same boarding passes.
- Seats are given together. When the cabin is oversold and the party does not fit, it checks in without seats and is told seats will be given at the gate.
- Boarding groups: business 1, gold and platinum 2, silver 3, everyone else 4. A lap infant's boarding pass says `INF`.

### Closing the gate

Section 11 shows the steps. Two rules decide who is affected:
- **Waiting parties, best first:** higher status, then the higher fare paid per seat, then earlier check-in. The last of them is the one denied.
- **Volunteers:** the smallest volunteer party that covers the gap, else the largest; earlier check-in breaks ties.

Vouchers are 300.00 per seat. Denied passengers are compensated per seated passenger, by the distance to the end of their journey, and get half when the new flight arrives soon enough:

| Distance | Compensation | Half if the new flight arrives within |
|---|---|---|
| Up to 1,500 km | 250.00 | 2 hours |
| Up to 3,500 km | 400.00 | 3 hours |
| Over 3,500 km | 600.00 | 4 hours |

In the demo, flight 301 to London sells 12 economy seats for 8:
- Zed does not check in, so his chosen seat 2C goes to Hugo, the first waiting passenger.
- Grace, a gold member, is upgraded to business, so Iris sits.
- Ben volunteers, so Jude sits.
- Kira, who checked in last, is denied. She is rebooked on the next morning's 302 with 600.00, because the trip is 5,540 km and she arrives 14 hours late.

### Cancelled flights

- **Order:** status, then business before economy, then who booked first. The best customers take the scarce seats; first-fit, and a party is never split.
- **Journeys:** a gap longer than the 6-hour maximum layover ends a journey. Only the disrupted journey is replaced:
  - it starts at its first unflown airport, after the previous arrival plus the minimum connection time;
  - it must arrive at least a connection time before the next journey leaves, so a round trip keeps its return.
- **Seats:** the protection rule sells physical unsold seats in the top class. Each coupon keeps its fare class letter and refund rule, and the old fares are split over the new flights.
- **Concurrency:** the search runs without locks. Then the booking and the old and new flights are locked and checked again. If the booking changed or the seats went, everything is put back and the search runs again, at most 5 times. Anyone who cannot be moved is refunded in full.

### Aircraft swaps

- Capacity and authorized seats follow the new seat map.
- Holders of seats that no longer exist, or that now belong to another cabin, lose them. Checked-in parties are seated together at once; the others are asked to choose again.
- A bigger aircraft may clear the waitlist at once.
- A smaller aircraft never offloads anyone at swap time: an oversale is resolved at the gate, after the no-shows.

## 15. Data Flow Diagram: Search, Inventory, Bookings and Money

```mermaid
flowchart LR
    traveller(["Traveller app"])
    agent(["Airport agent"])
    ops(["Operations control"])
    psp(["Payment provider"])
    outbox(["Message outbox"])
    p1["1. Search: departures index, seat rules, pricing"]
    p2["2. Book and hold: ordered locks, price check"]
    p3["3. Pay and ticket"]
    p4["4. Seats and waitlists"]
    p5["5. Check-in and gate"]
    p6["6. Disruptions: rebook or refund"]
    p7["7. Sweeper and consistency check"]
    sched[("Schedule and fares")]
    inv[("Inventory: sold per class, seat maps, passenger lists")]
    pnr[("Bookings: passengers, coupons, tickets, money, history")]
    keys[("Idempotency keys")]
    wl[("Waitlists")]
    traveller -- "origin, destination, date, party" --> p1
    sched --> p1
    inv -- "availability" --> p1
    p1 -- "priced options" --> traveller
    traveller -- "key, flights, accepted total" --> p2
    p2 -- "first attempt per key" --> keys
    p2 -- "sell seats" --> inv
    p2 -- "new booking" --> pnr
    traveller -- "pay, cancel" --> p3
    p3 -- "charge, refund" --> psp
    p3 -- "tickets, status, money" --> pnr
    p3 -- "released seats" --> inv
    traveller -- "seat choice, waitlist request" --> p4
    p4 -- "seat map" --> inv
    p4 -- "join, clear, end" --> wl
    agent -- "check-in, volunteers, close" --> p5
    p5 -- "seats, upgrades, offloads" --> inv
    p5 -- "coupon status, compensation" --> pnr
    ops -- "cancel flight, swap aircraft" --> p6
    p6 -- "moves, capacity" --> inv
    p6 -- "new coupons, refunds" --> pnr
    p6 -- "refunds" --> psp
    pnr -- "expired holds, counts" --> p7
    inv -- "counts" --> p7
    wl -- "requests" --> p7
    p2 & p3 & p4 & p5 & p6 & p7 -- "messages" --> outbox
```

## 16. Design Patterns, Principles and Best Practices

### Design patterns

| Pattern | Where | Why it fits here |
|---|---|---|
| **Facade** | `ReservationService`, `DepartureControl`, `DisruptionService` | Apps, airport agents and operations each see one API; inventory, bookings, locks and payments stay hidden. |
| **Strategy** | `SeatRule` (sale, one class, protection); `OverbookingPolicy` (none, extra seats, binomial) | One search walks the network for selling, waitlisting and rebooking; overbooking models change per flight without touching inventory. |
| **Builder** | `AircraftType.builder()` | Seat maps are written as rows and block patterns such as `"AB|CD"`; positions, columns and exit rows are derived. |
| **State machine** | `BookingStatus`, `CouponStatus`, `FlightStatus`, each change guarded by the current state | Paying twice, paying an expired hold, checking in twice or closing a gate twice are refused or harmless. |
| **Value objects** | `Money`, `Flight`, `Itinerary`, `PricedLeg`, every view and report | Immutable, so they cross threads and assertions safely. |
| **Factory methods** | `Flight.of`, `Segment.priced`, `Segment.rebooked`, `FareLadder.standard`, `Passenger.from` | Each way of creating an object states its rules in one place. |
| **Idempotent receiver** | `once()` with a future per key; payment keys per attempt, reused when an answer is lost; refund keys per booking | Mobile apps retry everything and providers time out; nothing is booked, charged or refunded twice. |
| **Reserve, then confirm** | Hold, pay, ticket | Seats are safe while the traveller pays, and abandoned carts give them back. |
| **Ordered locking** (resource hierarchy) | `locked()`: bookings by locator, then flights by id | Multi-flight changes are atomic, without deadlocks. |
| **Snapshot, lock, validate, retry** | `lockedWithPassengers`, `rebook` | Work that starts from a flight, or a slow search, runs without locks and is checked again under them. |
| **Outbox** | `Notifier` called under locks must not block | Messages are recorded with the change and sent later; a slow SMS provider never holds a flight. |
| **Guard** | `FlightInventory.guard()` | Changing a flight without holding its lock fails at once, instead of corrupting counts. |
| **Pareto filter** | `ConnectionSearch.bestOptions` | Shows the real choices without inventing weights for price against time. |
| **Scrubber** | `ReservationService.check()` | Recomputes every count from the bookings, as airlines reconcile inventory against their booking records. |

### Principles

| Principle | How it shows up | Why |
|---|---|---|
| **Single responsibility** | Inventory knows numbers, not people; bookings know people and money, not seat counts; the search knows routes; departure control knows the airport. | Each part is tested alone (14 component tests) and together (36 service and operations tests). |
| **Open/closed** | A new overbooking model or seat rule is a new lambda; a new fare ladder is data. | Revenue rules change often; code should not. |
| **Dependency inversion** | Clock, random source, payment gateway and notifier are injected. | Holds, check-in windows and advance purchase are deterministic in tests; the demo's references repeat. |
| **Rules as data** | Fare classes are rows with prices, limits, refund and advance-purchase rules. | Revenue managers change fares without a release. |
| **Fail fast, with reasons** | Validated records (airport codes, ladders, parties); `guard()`; messages such as "The connection at ORD is shorter than the 50 minute minimum". | Bad input stops at the edge, with a sentence the app can show. |
| **Fairness you can explain** | Every priority is one comparator: waitlist, gate, re-accommodation. | Customer service can answer "why them and not me?". |
| **Never hold a lock across I/O** | Payment, and in production notifications, run outside locks. | A slow provider cannot freeze a flight. |

### Best practices

| Practice | Where | Why |
|---|---|---|
| Instants inside, local time at the edges | `Flight`, all checks | Time zones, daylight saving and the date line cannot break a rule. |
| Money as whole cents with explicit rounding | `Money` | No floating-point drift; splits always add up. |
| One documented lock order, enforced by structure | `locked()`, `lockedBooking()`, `lockedWithPassengers()` | Deadlock freedom is shown, not hoped for. |
| Idempotency wherever money moves | booking keys, payment keys, refund keys | Retries are safe at every step. |
| A consistency check after every scenario | `assertThat(reservations.check()).isEmpty()` in the tests | Every test also proves the counts still agree. |
| Deterministic, adversarial tests | `MutableClock`, seeded random, threads released by a latch, timeouts, a random stress test | Races are shown, not assumed. |
| Messages written for people | every `ReservationException` | The app shows them as they are. |

## 17. Concurrency and Thread Safety

| Shared state | Protection | Guarantee (and test) |
|---|---|---|
| A flight's sold counts, seat map, passenger list, infants | The flight's `ReentrantLock`; every change calls `guard()` | 8 buyers for the last seat on a connection: one wins and the others hold nothing on either flight (`oneBuyerGetsTheLastSeatOnAConnection`). |
| A booking | The booking's `ReentrantLock`, taken before any flight lock | Seat choices, payment steps, cancellation and check-in see one consistent booking. |
| Changes across flights | `locked(bookings, flights)`: bookings by locator, then flights by id | A trip, a rebooking or a waitlist clearance changes every flight or none (`aBookingHoldsEveryFlightOrNone`, `aWaitlistedConnectionClearsOnlyWhenEveryFlightHasRoom`). |
| Idempotency keys | `ConcurrentHashMap.putIfAbsent` and a `CompletableFuture` per key | 8 identical requests at once: one booking (`aRetriedRequestReturnsTheSameBooking`). |
| Seats | The flight lock around the seat map | Two people clicking the same seat: one gets it (`twoPeopleCannotGetTheSameSeat`). |
| Payment | The `PAYMENT_PENDING` state; no lock during the call; an unanswered payment is retried with the same key | The sweeper cannot expire a hold mid-payment (`aRunningPaymentFreezesTheHold`); a cancellation mid-payment moves the trip or refunds the charge (`aCancellationDuringPaymentMovesTheTripOrRefunds`); a timeout before or after charging still charges once (`anUnansweredPaymentIsRetriedWithTheSameKey`). |
| Waitlists | Concurrent sets; clearing runs outside locks and re-checks each booking under its own locks | A request clears once, and a cancelled or expired one never clears. |
| Flight status | `volatile`, changed under the flight lock | Readers without the lock still see a closed or cancelled flight at once. |
| The gate, aircraft swaps | `lockedWithPassengers`: read the passenger list, lock every booking and then the flight, check the list again, retry if it moved | A booking that joins at the last moment is never missed. |
| Rebooking | Search without locks, then lock and check again, at most 5 tries | Searches never block sales; a stale plan is never applied. |
| Locators, tickets, sequence numbers | `synchronized` generator, a set of used locators, `AtomicLong` | No reference or ticket number is issued twice. |

**Lock order.** Every operation takes booking locks before flight locks, each group sorted (locators, then flight ids), and never asks for a booking lock while holding a flight lock:
- operations that start from a booking (pay, cancel, choose a seat, check in) lock it and then its flights;
- operations that start from a flight (the gate, swaps) read its passenger list under the flight lock, release it, and then lock bookings and flight in order;
- `cancelFlight` changes the flight's status under its lock alone, then rebooks each booking separately.

No thread can wait for a lock held by a thread that waits for one of its own, so there is no deadlock. The stress test would hang, and fail its 60-second timeout, if there were.

**Why a lock per flight.** Most bookings touch one or two flights, so independent flights sell in parallel, and a booking only blocks the flights it touches. A single global lock would be simpler but would serialise every sale in the airline. Optimistic versions per flight would also work and suit low contention; locks make the "all flights or none" step obvious.

**`ReentrantLock` rather than `synchronized`.** Locks are taken in loops and released in reverse, nested through helpers, and checked with `isHeldByCurrentThread()` by `guard()`. Virtual-thread pinning is not a factor: since JDK 24, `synchronized` does not pin either.

**Search is not a snapshot.** Each flight is read under its own lock as the walk reaches it, so an answer may be slightly stale by the time the traveller books. Booking prices everything again under the locks, and the price check catches the difference.

**What the stress test checks.** Eight threads each run 80 random steps over seven trips that share flights: bookings by families and in business, payments, cancellations, seat choices, waitlist requests, sweeps with the clock moving, and availability reads. At least 200 steps must succeed, so the run means something. Afterwards:
- no thread is stuck;
- `check()` finds nothing;
- no class on any flight has sold more than its cabin may.

## 18. Edge Cases and Cross-Questions

| # | Interviewer asks | Answer | Test |
|---|---|---|---|
| 1 | Splitting 10.00 three ways; rounding a percentage? | 3.34 + 3.33 + 3.33; half up. | `moneyRoundsAndSplitsExactly` |
| 2 | A traveller whose type changes between two flights? | The type comes from the age on each flight's date. | `typeComesFromAgeOnTheDayOfTheFlight` |
| 3 | A child alone; two infants and one adult; ten travellers; the same person twice; someone born after the flight? | Each refused with its reason. | `partiesFollowTheAgeRules` |
| 4 | A flight over the date line; an airport code like "JF"? | Instants, so it simply lands earlier in local time; refused. | `timesAreInstantsAcrossTimeZones` |
| 5 | Window, middle and aisle; seats across an aisle; exit rows? | Derived from the seat map; across an aisle is not "together". | `seatMapsKnowPositionsAndNeighbours` |
| 6 | Does a Q sale affect Y? Does a Y sale close Q? | Yes and yes: nested limits. | `fareClassesAreNested` |
| 7 | A cheap fare 13 days before departure? | Closed by advance purchase. | `advancePurchaseClosesCheapClasses` |
| 8 | How many extra seats? Everyone shows up? A cabin with no seats? | Binomial with a risk limit; none; none. | `binomialOverbookingKeepsTheRiskLow` |
| 9 | A family on a nearly full plane; a child and an exit row? | One block, one row, then scattered; children never in exit rows. | `seatsGoSideBySideWhenTheyCan` |
| 10 | A connection too tight, a layover too long, a trip circling back? | Not offered. | `connectionsRespectTheirLimits` |
| 11 | Cheapest or fastest? | The options nothing beats. | `bestOptionsFormTheParetoFront` |
| 12 | A reference with an O or a 0; a mistyped ticket number? | Not in the alphabet; the check digit catches it. | `referencesAndTicketNumbers` |
| 13 | Compensation for a short flight and a small delay? | By distance band, halved when the new arrival is close. | `compensationFollowsDistanceBands` |
| 14 | A fare ladder with a cheap top class, or a class twice? | Refused when built. | `fareLaddersAreChecked` |
| 15 | Pricing a family? | 185.00 + 50.00 in taxes; the infant pays no tax. | `searchPricesTheWholeParty` |
| 16 | The second flight of a connection is full? | Nothing is held on the first. | `aBookingHoldsEveryFlightOrNone` |
| 17 | Eight people race for the last seat on a connection? | One gets both flights; the rest get nothing anywhere. | `oneBuyerGetsTheLastSeatOnAConnection` |
| 18 | The fare rose since the quote? | Refused with the new price; booked once accepted. | `aPriceRiseIsRefusedUntilAccepted` |
| 19 | The fare fell? | The lower price is charged. | `aLowerPriceIsHonoured` |
| 20 | Eight retries at once; a key reused for another trip? | One booking; refused. | `aRetriedRequestReturnsTheSameBooking` |
| 21 | The traveller never pays; pays late? | The hold expires and the seats return; paying is refused. | `anUnpaidHoldExpires` |
| 22 | A declined card, then success, then paying again? | Still held; one ticket each; charged once. | `aDeclinedPaymentKeepsTheHold` |
| 23 | The hold expires while the gateway answers? | It cannot: `PAYMENT_PENDING` is never swept. | `aRunningPaymentFreezesTheHold` |
| 24 | The airline cancels while the card is charged? | Moved and ticketed on the new flight, or refunded. | `aCancellationDuringPaymentMovesTheTripOrRefunds` |
| 25 | The provider times out, before or after charging? | Seats kept; the same key is retried by the traveller or the sweeper; charged once. | `anUnansweredPaymentIsRetriedWithTheSameKey` |
| 26 | A third lap infant on an aircraft that takes two? | Refused; seats are not affected. | `lapInfantsCountAgainstTheInfantLimit` |
| 27 | An infant who turns two before the flight home? | Infant fare out, child fare and a seat home. | `anInfantWhoTurnsTwoNeedsASeatHome` |
| 28 | Flights that do not connect; a short connection; a flight twice; a long stopover? | Refused, refused, refused; allowed. | `aTripMustConnect` |
| 29 | Booking 59 minutes before departure; a hold that would outlast sales? | Closed; capped at sales close. | `salesCloseAnHourBeforeDeparture` |
| 30 | A seat in another cabin; a child or a lap holder in an exit row; a seat for an infant; a taken seat; changing seats? | Each refused with its reason; a change frees the old seat. | `seatSelectionFollowsTheRules` |
| 31 | Two people click the same seat at once? | One gets it. | `twoPeopleCannotGetTheSameSeat` |
| 32 | Who clears from the waitlist first, and how long do they have? | Best status, then first to join; 24 hours to pay. | `theWaitlistClearsBestStatusFirst` |
| 33 | Waitlisting for an open class, a missing class, a closed class? | Book it instead; refused; refused. | `theWaitlistIsOnlyForFullClasses` |
| 34 | A waitlisted discount class passes its advance-purchase date? | The request ends, and the traveller is told. | `aWaitlistRequestEndsWhenItsClassStopsSelling` |
| 35 | A waitlisted connection where only one flight frees up? | Waits until both have room. | `aWaitlistedConnectionClearsOnlyWhenEveryFlightHasRoom` |
| 36 | Cancelling within 24 hours, after it, with a refundable fare, twice? | Everything; taxes; everything; same result. | `refundsFollowTheFareRules` |
| 37 | Check-in too early, unpaid, twice, too late; a seat change after check-in? | Refused with the opening time; refused; same passes; closed; refused. | `checkInHasAWindow` |
| 38 | A family checking in when the first window seat is taken? | Seated together in the next block; group 2 for a gold member. | `checkInSeatsTheFamilyTogether` |
| 39 | More checked-in passengers than economy seats, with business seats free? | The best economy passengers are upgraded first. | `anOversoldGateUpgradesFirst` |
| 40 | Still oversold, with a volunteer? | The volunteer goes first; then the lowest priority is denied, compensated and rebooked. | `volunteersGoBeforeAnyoneIsDenied` |
| 41 | Denied with no later flight? | Full refund plus compensation. | `deniedWithNoLaterFlightIsRefunded` |
| 42 | The first flight of a connection is missed? | Later flights forfeited; their seats clear the waitlist. | `noShowsLoseTheirOnwardFlights` |
| 43 | A cancelled flight and too few seats on the next one? | Best customers first; the rest refunded. | `aCancelledFlightRebooksTheBestCustomersFirst` |
| 44 | The first flight of a connection is cancelled? | The whole journey is rerouted and the old connection freed. | `aCancelledFirstFlightReroutesTheJourney` |
| 45 | The second flight of a connection is cancelled? | Replaced from the connecting airport, keeping the first. | `aCancelledConnectionIsReplacedFromTheConnectingAirport` |
| 46 | The outbound of a round trip is cancelled? | Rebooked; the return stays. | `aRoundTripKeepsItsReturn` |
| 47 | A smaller aircraft? | Lost seats are taken back; checked-in passengers are reseated at once. | `aSmallerAircraftTakesAwaySeats` |
| 48 | A bigger aircraft with a waitlist? | The waitlist clears by itself. | `aBiggerAircraftClearsTheWaitlist` |
| 49 | Waitlists when the flight is cancelled or its sales close; closing a gate twice? | Cancelled; expired; refused. | `waitlistsEndWithTheirFlight` |
| 50 | Everything at once? | The books still balance. | `randomConcurrentUseKeepsTheBooksBalanced` |

## 19. Scaling to Production

- **The systems.** A real airline splits this into a passenger service system (reservations, inventory, departure control), distribution (its website, apps, global distribution systems and NDC partners), revenue management and a payments platform. Inventory is the hot spot.
- **Inventory.**
  - Keep one row per flight, date and cabin, with seats sold per class.
  - A sale is a conditional update (`... SET sold = sold + n WHERE <nested availability> >= n`) or an optimistic version check.
  - Shard by flight and date. A trip across shards becomes a saga: hold each flight with an expiry, confirm all, release on failure. Alternatively, use a database with transactions across shards (Spanner, CockroachDB), taking row locks in key order exactly as `locked()` does.
- **Search load.** Searches outnumber bookings by 100 to 1,000 times (the look-to-book ratio). So:
  - serve availability from caches updated on every sale, and precompute connection tables with minimum connection times;
  - use time-dependent algorithms such as RAPTOR or the connection scan algorithm on big networks;
  - always price again when booking, as this design does.
- **Holds.** Store an expiry with each hold, keep an index on it for the sweeper, and give each `PAYMENT_PENDING` booking a payment intent id. A reconciliation job asks the provider about payments whose outcome is unknown.
- **Payments.** Use idempotency keys at the provider and a transactional outbox for "charged" events. Payments in doubt are retried with their key a limited number of times, then handed to reconciliation, which asks the provider for the payment's status. A daily reconciliation matches charges, tickets and refunds.
- **Tickets.** Electronic ticket records with one coupon per flight, numbers allocated in ranges, and the mod-7 check digit.
- **Notifications.** A transactional outbox feeding a message bus, then email, SMS and push.
- **Revenue management.** Booking limits come from demand forecasts (EMSR-b) or bid prices across the network, recomputed nightly and pushed to inventory. No-show rates are modelled by route, day, time and fare mix; the fixed percentages and the binomial model here are the simple versions.
- **Departure control** often runs as a separate system. It receives the passenger list when check-in opens, and can work offline at the airport.
- **Irregular operations at scale.** Re-accommodate in batches with an assignment optimiser (minimum-cost flow over passengers and seats) instead of one booking at a time. The greedy order here is what many systems apply first.
- **Fraud and abuse.** Bots that hold seats without paying are stopped with limits per person, card and IP address, short holds, and challenges. A nightly duplicate check finds the same traveller booked twice on one flight. Booking lookups need the last name as well as the six-character reference.
- **Observability.** Track load factor, denied sales (spill), empty seats (spoilage), denied boarding rate, waitlist clear rate, hold expiry and payment decline rates, re-accommodation success, and scrubber findings.

## 20. Design Decisions and Trade-offs

No design is best in every setting. Each row records what this solution chose, what else was considered, why the choice fits these requirements, and what it costs or when the alternative wins.

### Fares and inventory

| Decision | Chosen | Alternatives | Why | Cost / when the alternative wins |
|---|---|---|---|---|
| Fare control | Nested booking limits per class | Separate (partitioned) seat counts per class; bid prices; continuous dynamic pricing | Simple and explainable, and a higher fare is never refused while a lower one would be sold | Depends on good limits. Bid prices handle connecting traffic across a network better; partitioned counts suit contracted group allotments |
| Limits | A fixed share of authorized seats | Limits forecast from demand and updated daily | Deterministic and testable | No learning from demand; real revenue management recomputes daily |
| Class for a party | One class per flight for the whole party, the cheapest with room for everyone | Split the party across classes | One fare and one set of rules per coupon, as most airlines do | The party may pay more than a split would cost (Cy and Di paid K) |
| Price check | Refuse if dearer than accepted, charge less if cheaper | Refuse on any change; always honour the quote | The traveller is never surprised by a higher price; a lower one is goodwill | Honouring stale quotes loses revenue; refusing on every change annoys people |
| Overbooking | A policy per flight: none, extra seats, binomial | A fixed percentage; machine-learned no-show predictions | A binomial risk limit is principled, and extra seats are easy to test | Assumes people turn up independently, which groups break; real systems model by route, day and fare mix |
| Seats for disrupted passengers | Physical unsold seats, ignoring class limits and advance purchase | Normal sale rules | People the airline let down come before future sales | Protected passengers may take seats a late high fare would have bought |
| Money | Whole cents in a `long`, half-up rounding | `BigDecimal`; `double` | Exact, fast and simple | One currency; real systems need currencies and their rounding rules |

### Booking, payment and time

| Decision | Chosen | Alternatives | Why | Cost / when the alternative wins |
|---|---|---|---|---|
| Atomic multi-flight booking | Lock every flight in order, check all, sell all | A saga holding each flight separately, with compensation | Exact and simple inside one process | Does not span databases; at scale a saga with expiring holds is usual |
| Lock granularity | One lock per flight and per booking | One global lock; optimistic versions per flight | Independent flights sell in parallel | Needs a strict order; optimistic versions suit low contention better |
| Hold length | 20 minutes, capped at sales close | Pay first, no holds; long holds | Time to pay without losing the seat | Bots can hold seats; long holds keep seats off sale |
| Payment call | A `PAYMENT_PENDING` state, with no lock during the call | Keep the lock during the call | A slow provider never blocks a flight | An extra state, and the outcome can race a cancellation (answered with a refund) |
| A payment with no answer | Keep the seats and retry the same key until the provider answers | Release the seats; assume it failed; assume it succeeded | Exactly one charge, and the traveller keeps the trip they paid for | Seats stay held while the provider is down; production caps the retries and reconciles |
| Idempotency | Key and fingerprint in memory; failures forgotten | Keep every result forever; no keys | Retries are safe, and a failed attempt can be retried | Memory grows; production keeps keys for a day |
| Time | Instants everywhere, local time at the edges | Local date-times | Daylight saving, the date line and connections across zones are simply right | Every display converts |
| Search | Depth-first walk over a departures index, pricing as it goes | Precomputed connections; RAPTOR or the connection scan algorithm | Exact and simple for small networks, and sold-out flights prune early | Exponential in the worst case; big networks precompute |
| Ranking | The options nothing beats, cheapest first | A weighted score | No invented weights; shows the real trade-off | Dense markets can list many options |

### Seats, waitlists and the airport

| Decision | Chosen | Alternatives | Why | Cost / when the alternative wins |
|---|---|---|---|---|
| Seat assignment | Optional when booking, automatic at check-in | Required when booking | Fewer seats to move when the aircraft changes; families are seated at check-in | Late check-in gets the worse seats |
| Seat allocation | One block, else one row, else scattered, exit rows only for those allowed | An optimal assignment over everyone | Fast and predictable | Not optimal overall; can strand single seats |
| Waitlist order | Status, then the time of joining | Fare paid; first come only | Rewards loyalty, as is common | Early joiners without status wait longer |
| Waitlist clearing | First-fit, every flight or none | Strict order (the head blocks the queue) | Seats do not stay empty because the first party is too big | A small later party can pass a bigger earlier one |
| Waitlist and advance purchase | A request ends when its class stops selling | Keep it and clear at the old price | Discount seats stay closed for late, higher fares, which is why advance purchase exists | Waitlisted travellers lose the cheap fare and must book again |
| Oversold gate | No-shows, then upgrades, volunteers, then the lowest priority is denied | An auction for volunteers; denying at random | The cheapest remedy comes first, and the order can be explained | Upgrades give away business seats; a fixed voucher may be too low or too high |
| Gate priority | Status, then fare paid per seat, then check-in order | Check-in order only | Protects valuable customers and higher fares | A low fare checked in early can still be denied |
| No-show | Later flights are forfeited | Keep later flights | Frees seats for resale and the waitlist, and stops skipping legs of cheaper connecting fares | Someone who missed a flight for a good reason must contact the airline |
| The unit | Whole bookings check in, move up, get offloaded and rebooked | Single passengers | Families are never split | A big party may be denied together |

### Disruptions

| Decision | Chosen | Alternatives | Why | Cost / when the alternative wins |
|---|---|---|---|---|
| Re-accommodation order | Status, business first, booked first | Fare paid; an optimiser over everyone | Simple, explainable, common | Greedy: a family may be refunded while later singles fit (Uma in the demo) |
| What is rerouted | Only the disrupted journey, arriving before the next one | Reprice the whole trip | Keeps returns and stopovers | Cannot move a whole trip to a better routing |
| Rebooking under concurrency | Search without locks, then lock and check again, at most 5 tries | Hold locks during the search | Searches never block sales | Can give up under heavy contention, and then refunds |
| Aircraft swap | Take back lost seats, reseat checked-in parties, leave oversales to the gate | Offload at swap time | Nobody is offloaded days early, when no-shows may solve it | People lose the seats they chose |
| Compensation | EU261-style bands by distance and delay | None; a flat amount; per-country rules | Concrete and familiar | Real rules differ by country (US rules depend on fare and delay, with caps) |

## 21. Interview Q&A

Follow-up questions an interviewer typically asks once the design is on the board. Try answering before reading the answer.

### Fares and inventory

#### Q1. Why fare classes at all, and why nested limits?

Travellers value the same seat differently. Someone booking two days ahead for a meeting pays more than someone booking two months ahead for a holiday. Fare classes sell one seat at several prices, and their rules (advance purchase, no refunds) keep the late, high-value traveller from buying the cheap fare.

Limits are nested because a seat sold in Q could have been sold in Y. With separate counts per class, a late Y traveller could be refused while Q seats sat empty. With nesting, every higher class may use any seat a lower class could, so the airline never refuses a higher fare while it would still sell a lower one.

#### Q2. How do you work out what a class can still sell?

Take the tightest of its own limit and every limit above it, each minus the seats sold in that class and below:

```
available(i) = min over j <= i of ( limit(j) - sold in classes j..last )
```

With limits Y 16, M 11, K 7 and Q 3, and two K and three Q seats sold, Q can sell 3 − 3 = 0, K 7 − 5 = 2, M 11 − 5 = 6 and Y 16 − 5 = 11. One pass of suffix sums makes it O(C) for C classes. Advance purchase sets a closed class to 0.

#### Q3. Three travellers, and only two Q seats left?

The party flies in one class on each flight: the cheapest with room for all three, which is K. Splitting would give one booking two fares on one flight, with different refund rules for people travelling together, so most airlines price a party in one class. The demo shows the cost: Cy and Di pay K, while Eve, alone, still gets the last Q seat.

#### Q4. How many extra seats should a flight sell?

As many as keep the chance of more passengers than seats below a limit. If each passenger turns up independently with probability p, the number who turn up out of N is binomial. `binomial(0.9, 0.05)` finds the largest N with P(Bin(N, 0.9) > seats) ≤ 5%: 31 for 30 seats, 193 for 180. Small cabins cannot be overbooked safely; big ones can, by the law of large numbers.

Real revenue management balances the cost of an empty seat against the cost of denying boarding, using no-show history by route, day and fare mix. Groups break the independence assumption, so they are counted separately.

#### Q5. Why do passengers from a cancelled flight get seats a normal sale would refuse?

The airline failed them and they have paid. So rebooking uses the protection rule: any physical seat not yet sold, whatever the class limits or advance purchase say, held in the top class. It never goes past the physical seats, because authorized seats include the overbooking. Each coupon keeps its original fare and refund rule. The cost is that a protected passenger may take a seat that a late, high-fare traveller would have bought.

### Search and time

#### Q6. How do you store times when flights cross time zones and the date line?

As instants. A flight is entered in local time at its origin, turned into an instant using the airport's zone, and given its arrival as departure plus duration. Local times are computed back only for display, and the flight id carries the local date at the origin, which is the date on the ticket.

Flight 901 leaves Sydney at 10:00 on 20 December and lands in Los Angeles at 04:45 on the same date, "before" it left. Nothing breaks, because connection times, holds, sales close, check-in and advance purchase all compare instants. Daylight-saving gaps and overlaps are handled by `ZoneId` at conversion time.

#### Q7. How does the connection search work, and how do you stop it exploding?

It walks depth first. It starts from each flight leaving the origin that day, then takes onward flights that leave the landing airport between arrival plus the minimum connection time and arrival plus 6 hours, found by a range query on a skip list of departures. It prunes on:
- more than 2 stops, or a journey over 36 hours;
- an airport already visited;
- a flight with no class open for the party, which cuts everything after it.

For a real network, precompute connection tables per market, cache availability, and use RAPTOR or the connection scan algorithm, which handle time-dependent graphs in near-linear time.

#### Q8. Cheapest, fastest or fewest stops: which do you show?

The options nothing beats. One option dominates another when it is no worse on price, journey time and stops, and strictly better on one. Among SFO to JFK trips, 201 + 205 (180.00, 9 hours, 1 stop) is dominated by 201 + 202 (170.00, 7.5 hours, 1 stop) and dropped. The cheapest connection, the middle one and the dearer nonstop all stay, because each wins on something. No weights are invented, and the list is sorted cheapest first.

#### Q9. The price changed between search and booking. What happens?

Search is a snapshot, so booking prices every flight again under the locks. If the total is above what the traveller accepted, booking fails with `PriceChangedException` carrying the new total, and nothing is held. The app shows the new price, and the traveller retries with `request.accepting(newTotal)`. The idempotency fingerprint leaves the price out, so the retry may use the same key. If the price fell, the lower price is charged.

### Booking and payment

#### Q10. How do you book several flights atomically?

Lock the new booking, then every flight of the trip in flight-id order. Offer each flight to the party, and sell them all only if every one has room; then unlock. Nobody sees a half-booked trip, because every read of a flight's inventory takes its lock.

Across databases this becomes a saga, where each flight is held with an expiry and released if a later one fails, or a transaction across shards that takes row locks in the same key order.

#### Q11. Two people want the last seat. Who gets it?

Whoever locks the flight first. The second finds nothing available and is told "Flight 202 has no seats left in Economy for 1 traveller". On a connection the race happens on the shared flight, and the losers hold nothing on any flight. The test sends 8 buyers at the last seat: exactly one gets both flights.

#### Q12. With a lock per flight and per booking, why can you not deadlock?

Every operation takes locks in one global order: bookings before flights, each group sorted, and never a booking lock while holding a flight lock. Work that starts from a flight (the gate, an aircraft swap) breaks the reverse order like this:
1. read the passenger list under the flight lock and release it;
2. lock every booking and then the flight;
3. check that the list has not changed, and retry if it has.

With one order there can be no cycle of waiting threads. The stress test runs 640 random operations over shared flights under a timeout.

#### Q13. The app times out and retries "book". Why is there only one booking?

Every request carries an idempotency key. The first request for a key stores a future and a fingerprint of what it asked for. A concurrent duplicate finds it and waits for the same answer; a later duplicate gets the same booking at once. The same key for a different trip is refused. A failed attempt is removed, so a retry after "no seats" or a price change can still succeed.

#### Q14. Why hold seats before payment, and for how long?

Payment takes time: entering card details, 3-D Secure, a slow provider. Without a hold, seats could vanish while the traveller types. A hold that lasts too long keeps seats off sale for abandoned carts and lets bots hoard inventory. Twenty minutes is a common compromise, capped at sales close one hour before departure. The sweeper returns expired holds to sale and to the waitlists.

#### Q15. The hold expires while the card is being charged. What happens?

It cannot. Paying first moves the booking from `HELD` to `PAYMENT_PENDING` under its lock, and the sweeper only expires `HELD` bookings. The provider is called with no lock held, and the answer is applied under the lock. A decline puts the booking back to `HELD` with its original deadline; if that has passed, the next sweep expires it.

#### Q16. The payment provider times out. Was the card charged?

Nobody knows, so the system never guesses. The booking stays `PAYMENT_PENDING` with its seats and is marked in doubt, because money may have moved. Paying again, or the next sweep, sends the **same** payment key:
- if the provider charged but the answer was lost, it returns its first answer, and the booking is ticketed;
- if the request never arrived, the provider charges now.

Either way the card is charged exactly once. Releasing the seats would take away a trip the traveller may have paid for. Assuming success would issue tickets without money, and assuming failure followed by a new key could charge twice. In production the retries are capped, and a reconciliation job asks the provider for the payment's status. The test `anUnansweredPaymentIsRetriedWithTheSameKey` times out once after charging and once before.

#### Q17. The airline cancels the flight while the card is being charged. What happens?

Rebooking treats `PAYMENT_PENDING` as holding seats.
- If the trip can be moved, it is, and the booking stays `PAYMENT_PENDING`. When the charge is approved, it is ticketed on the new flight.
- If it cannot be moved, the booking is cancelled. When the payment comes back approved, the money is refunded under its own key, and the traveller is told "Booking ... was cancelled while the payment ran; any charge was refunded".

The test `aCancellationDuringPaymentMovesTheTripOrRefunds` covers both.

#### Q18. How would you let a traveller change to another flight?

A voluntary change is a rebooking the traveller pays for, and the machinery already exists in `rebook`:
1. Lock the booking and the old and new flights in id order.
2. Offer the new flights under the normal sale rule, not the protection rule: a traveller who changes their mind gets only what the public can buy.
3. Price the change: the new fare, minus the unused value of the old coupons, plus the fare's change fee.
4. Hold the new seats while keeping the old ones, and charge the difference through the same two-step payment.
5. Only when it is paid, release the old coupons and issue new tickets. A refused card leaves the traveller on the original flights.

If the new trip is cheaper, the difference is refunded or kept as credit, according to the fare's rules. This module does not build it.

#### Q19. How do you generate booking references and ticket numbers?

A reference has 6 characters from a 31-symbol alphabet that drops I, L, O, 0 and 1, so nobody misreads it on the phone. That gives about 887 million codes. They are random, so they cannot be enumerated (production uses a secure random source), and checked against those already issued. Ticket numbers are an airline prefix, a 9-digit serial and a check digit (the serial mod 7), which catches most single-digit typos.

### Passengers and seats

#### Q20. How do children and lap infants change prices and seats?

- **Prices.** Children pay 75% of the fare, lap infants 10% and no tax.
- **Seats.** A lap infant takes no seat but needs an adult's lap. Each aircraft carries a limited number of infants (for example, spare oxygen masks), so flights count infants separately from seats.
- **Exit rows.** Not for anyone under 15, nor for an adult holding an infant. Infants are paired with adults in the order the travellers were listed.

#### Q21. An infant turns two in the middle of the trip. What changes?

Types are decided per flight from the age on that flight's date. Outbound, the toddler is an infant: 10% of the fare, no seat, no tax, one of the aircraft's infant places. On the way home the toddler is a child: 75%, a seat and tax. The test books both flights for 360.00 and checks that only the outbound flight counts an infant.

#### Q22. Two people click the same seat at the same moment. What happens?

Choosing a seat locks the booking and then the flight, and the flight's seat map is the single source of truth. The first to lock gets the seat; the second sees "Seat 3C on flight 101 is taken". The demo and a test both send several threads at one seat.

#### Q23. How do you seat a family together?

`SeatAllocator` looks for adjacent seats in one block of one row, which means side by side and not across an aisle. If none are free it takes any seats in one row, and otherwise seats scattered from the front. Exit rows are skipped unless everyone in the party may sit there. When scattering, the passengers kept out of exit rows choose first. Check-in runs it for the whole booking, so in the demo Lou, Max and Nia get 2A, 2B and `INF`.

### Waitlists

#### Q24. Who clears from the waitlist, and why every flight or none?

Order is best status first, then the time of joining. A seat freed on one flight of a connection is useless without the others, so a waitlisted booking clears only when every flight has room in its class, and then it takes them all at once under the locks. Clearing is first-fit: a party too big for the free seats is skipped, and the next one may clear. A cleared booking is held for 24 hours to pay.

#### Q25. What happens to a waitlist request when its fare class stops selling?

It ends. The sweeper checks every waiting request; once its class is past its advance-purchase date, or sales for its flight have closed, the request becomes `EXPIRED` and the traveller is told: "Class Q is no longer sold for flight 204, so waitlist request ... has ended". Clearing it later would sell a closed discount fare, which defeats the reason advance purchase exists: to keep seats for late, higher fares. Keeping the request and honouring the old price would be friendlier, at that cost.

### The airport

#### Q26. Walk through closing an oversold gate.

Flight 301 has 8 economy seats and sold 12:
1. Holds are swept and the flight is closed, so nothing else can change it.
2. Every booking on the flight is locked. Zed never checked in, so he is a no-show: his seat 2C is freed, and his return flight is forfeited.
3. Hugo, Iris, Jude and Kira checked in without seats; Hugo, the first by priority, takes 2C.
4. Still short, so Grace (gold) is upgraded into the free business seat, and Iris takes her seat.
5. Ben volunteered, so he is offloaded with a 300.00 voucher and rebooked, and Jude sits.
6. Nobody else can move, so Kira, the lowest priority, is denied: 600.00 and the next morning's flight.

#### Q27. How is denied boarding compensated?

In the style of the EU rules: 250.00 up to 1,500 km, 400.00 up to 3,500 km and 600.00 beyond, by the distance to the end of the journey. It is halved if the new flight arrives within 2, 3 or 4 hours of the original, and paid per seated passenger. With no later flight at all, the passenger also gets a full refund. US rules differ: compensation depends on the fare and the delay, up to caps.

#### Q28. Why does missing the first flight cancel the rest of the trip?

Coupons must be flown in order. A missed first flight usually means the passenger will not be on the second, so the second's seat is freed for sale and the waitlist instead of flying empty. It also stops people buying a cheaper connecting fare and skipping a leg. The passenger is told at once, and an agent can rebook someone who missed it for a good reason.

### Disruptions

#### Q29. A flight is cancelled. Who gets the scarce seats?

Bookings are taken in order: status, then business before economy, then who booked first. Each is moved to the soonest-arriving alternative in its cabin using any unsold seat, or refunded in full. A party is never split, and clearing is first-fit. In the demo, Pia (platinum) and Rex and Sam (business) get seats on 122. The Ortiz family needs two economy seats and only one is left, so they are refunded, and Uma, who booked later, fits the last seat.

#### Q30. How do you reroute only part of a trip and keep a round trip's return?

A gap longer than the maximum layover splits a booking into journeys, so a round trip has two. Only the journey containing the cancelled flight is replaced:
- **It starts** at its first unflown airport. That is the connecting airport if the first flight was flown, and the replacement may leave no sooner than the previous arrival plus the minimum connection time.
- **It must end in time.** It has to arrive at least one connection time before the next journey leaves.
- **Fares carry over.** The old fares are split over the new flights with `Money.split`, so the booking total does not change.

#### Q31. What happens when a smaller aircraft replaces the scheduled one?

Capacity and authorized seats follow the new seat map. Anyone holding a seat that no longer exists, or that is now in another cabin, loses it. Checked-in parties are seated together at once; the others are asked to choose again. Nobody is offloaded at swap time: if more are sold than the new aircraft holds, the gate resolves it after the no-shows. A bigger aircraft clears the waitlist straight away.

### Money and operations

#### Q32. How are refunds worked out?

- **The 24-hour rule.** Within 24 hours of booking a trip at least 7 days away, everything comes back.
- **The fare's rule.** Otherwise a refundable fare (J, Y) returns fare and taxes for the unflown flights, and other fares only the taxes. Taxes are owed only for flights actually flown.
- **The airline's fault.** An airline cancellation, or denied boarding with no later flight, refunds everything unflown, whatever the fare.

A refund never exceeds what was paid minus what was already refunded. Refund keys make retries harmless, and cancelling twice returns the same result.

#### Q33. How do you know the books balance?

`check()` locks everything and recomputes from the bookings alone:
- seats sold per class and cabin;
- lap infants per flight;
- every seat map, including that each seat is in its booking's cabin;
- every passenger list;
- tickets and payments for ticketed bookings;
- holds and waitlists.

It then compares them with what the flights say. Every test ends with it, including the random stress test. Airlines run the same kind of reconciliation between inventory, booking records, tickets and payments every night.

#### Q34. How would this scale to a real airline?

- **Inventory.** Shard it by flight and date, sell with conditional updates, and book across shards with a saga of expiring holds or with transactions across shards.
- **Search.** Searches outnumber bookings by 100 to 1,000 times, so serve them from cached availability and precomputed connections, and always price again at booking.
- **Money and messages.** Payments, tickets and refunds are tied together by idempotency keys and reconciliation jobs. Messages go through an outbox.
- **Fares.** Revenue management pushes booking limits or bid prices nightly.
- **The airport.** Departure control runs as its own system.
- **Disruptions.** An optimiser re-accommodates whole flights in batches.

Section 19 has the details.

## 22. Complexity

| Operation | Time |
|---|---|
| Availability of a class | O(C) for C classes, with suffix sums |
| Search | O(log F + k) per range query; the walk is bounded by the stop, layover and journey limits but exponential in stops in the worst case |
| Book a trip of L flights | O(L log L) to sort the locks + O(L × C) offers |
| Pay | O(P) tickets for P travellers, plus one gateway call |
| Cancel | O(L) releases, then waitlist clearing |
| Choose a seat | O(P) for the lap pairing, O(1) for the seat map |
| Clear waitlists after a release | O(W log W) to order W requests + O(W × L × C) checks |
| Check in | O(S) for S free seats in the cabin |
| Close the gate | O(B log B) to order B bookings + O(B × S) seat searches |
| Cancel a flight | O(B) searches and moves |
| Aircraft swap | O(seats on the old map) |
| `check()` | O(bookings × flights per booking + flights × classes) |
| Memory | O(flights × (classes + seats) + bookings × flights per booking × travellers) |

## 23. Interview Plan (60-90 min)

| Minutes | Focus |
|---|---|
| 0-8 | Clarify: time zones, trips and connections, fare classes, overbooking, holds and payment, seats, waitlists, the airport, disruptions. |
| 8-18 | Entities and class diagram: a flight versus its inventory, the booking (PNR) versus its coupons. |
| 18-30 | Inventory: nested fare classes, advance purchase, the availability formula, overbooking. |
| 30-40 | Search across time zones: instants, the departures index, connections, the options nothing beats. |
| 40-55 | Booking all or nothing: lock order, price checks, idempotency, holds, payment without locks. |
| 55-65 | Seats and waitlists. |
| 65-78 | The gate: no-shows, upgrades, volunteers, denied boarding and compensation. |
| 78-90 | Disruptions and scale: re-accommodation, sagas across shards, cached availability, revenue management. |

## 24. Project Structure and How to Run

```
airline-reservation-system/
├── src/main/java/com/lld/airline/
│   ├── AirlineReservationDemo.java, ReservationException.java, PriceChangedException.java
│   ├── model/        Money, Cabin, Tier, Traveler, Passenger, PassengerType
│   ├── network/      Airport, AircraftType, Seat, SeatPosition
│   ├── flight/       Flight, FlightStatus, FlightCatalog, FlightInventory, CabinInventory, FareBucket,
│   │                 FareLadder, BucketAvailability, OverbookingPolicy, Pricing, SeatAllocator
│   ├── search/       ConnectionSearch, SeatRule, SearchLimits, SearchRequest, Itinerary, PricedLeg
│   └── reservation/  ReservationService, DepartureControl, DisruptionService, Booking, Segment,
│                     BookingStatus, CouponStatus, AirlineSettings, BookingRequest, BookingView,
│                     SegmentView, BoardingPass, CheckInResult, GateReport, DisruptionReport,
│                     PaymentGateway, PaymentResult, Notifier, RecordLocators, TicketNumbers, Compensation
└── src/test/java/com/lld/airline/
    ├── support/                  MutableClock, FakePayments, RecordingNotifier, TestAirline
    ├── ComponentsTest.java       (money, ages, parties, time zones, seat maps, nested classes, advance
    │                              purchase, overbooking, seat allocation, connections, the best options,
    │                              references, compensation, fare ladders)
    ├── ReservationServiceTest.java  (party pricing, all-or-nothing booking, races, price changes,
    │                              idempotency, holds, payment, infants, trip rules, sales close, seats,
    │                              waitlists, refunds, a random stress test)
    └── AirportOperationsTest.java   (check-in, the oversold gate, no-shows, cancellations and reroutes,
                                   aircraft swaps, waitlists ending)
```

```bash
mvn -pl airline-reservation-system test
mvn -q -pl airline-reservation-system compile exec:java
```

An excerpt of the demo's output:

```
== 2. Nested fare classes: the cheapest close first, by sales and by advance purchase ==
  Flight 111, San Francisco, seats each class can still sell (16 economy seats; Q needs 14 days ahead, K 7):
    111/2026-12-20  Y 16 | M 11 | K 7 | Q 3
    111/2026-12-10  Y 16 | M 11 | K 7 | Q 0
    111/2026-12-05  Y 16 | M 11 | K 0 | Q 0

== 4. Booking is all or nothing across flights, and prices are checked again ==
  202 has 1 seat left; 8 people buy 201 + 202 at the same moment: 1 succeeds.
  Seats sold on 201: 1. The losers hold nothing on 201, because a booking takes every flight or none.
  Booking at the quote is refused: "The price changed: this now costs 180.00"

== 8. Overbooking and the gate: no-shows, upgrades, volunteers, then denied boarding ==
  18:45, the gate closes:
    no-show:   Zed; seat 2C goes to the first waiting passenger, and the return 701/2026-12-27 is cancelled (FORFEITED)
    upgraded:  Grace, to business seat 1B
    volunteer: Ben, now on [302/2026-12-21], voucher 300.00
    denied:    Kira, now on [302/2026-12-21], compensation 600.00 (5,540 km, 14h late)
    boarded 10 people; vouchers and compensation total 900.00
```
