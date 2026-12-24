# <span style="color:hsl(201,80%,58%)">Airline Reservation System</span>

Design the booking side of an airline: travellers search for trips, hold seats, pay, and get tickets, and the airline fills its planes without letting anyone down.

**The design in one breath:** each flight has its own lock and counts the seats it has sold. A booking locks all the flights of its trip in one fixed order, checks them all, and only then sells them all, so it gets every flight or none. The seats are held for 20 minutes while the traveller pays, and no lock is held while the card provider answers. Prices come from *fare classes*: the same seat is sold at several prices, and the cheap ones close first.

This page is the explanation you can give aloud. The questions that usually come next are in [FOLLOW-UPS.md](FOLLOW-UPS.md).

---

<a id="table-of-contents"></a>
## <a name="h-00-table-of-contents"><img src="images/icons/heading/README/00-table-of-contents.svg" height="36" align="middle" alt="Table of contents"></a>

1. [Requirements](#1-requirements)
2. [The main objects](#2-the-main-objects)
3. [The decisions that matter](#3-the-decisions-that-matter)
4. [How a booking flows](#4-how-a-booking-flows)
5. [When two users act at once](#5-when-two-users-act-at-once)
6. [What changes at scale](#6-what-changes-at-scale)
7. [Run it](#7-run-it)

---

<a id="1-requirements"></a>
## 1. <a name="h-01-requirements"><img src="images/icons/heading/README/01-requirements.svg" height="36" align="middle" alt="Requirements"></a>

- **Search** trips with up to two stops, priced for the whole party.
- **Book every flight of a trip or none.** A seat to Chicago is worth nothing without the seat from Chicago to New York.
- **Never sell more seats than the airline allows**, however many people buy at the same moment.
- **Hold, pay, ticket.** A hold may not run out while the card is being charged, and a repeated request may not charge twice.
- **Seats and waitlists.** Travellers choose seats, or wait for a fare class that is full.
- **The airport.** Passengers check in, and an *oversold* flight, one with more passengers than seats, is settled fairly at the gate.
- **Bad days.** When a flight is cancelled or gets a smaller aircraft, the airline moves people or pays them back.

Assumptions to agree on first:

- A booking is for one to nine people and up to eight flights. A round trip is one booking.
- A child under 2 travels on an adult's lap and takes no seat, but each aircraft may carry only a few. The age counts on the day of each flight.
- Sales close one hour before departure, check-in 45 minutes before.
- The card provider accepts a key with each request and answers a repeated key with its first answer.
- Changing to another flight by choice, bags, miles and other airlines are out of scope.

<a id="2-the-main-objects"></a>
## 2. <a name="h-02-the-main-objects"><img src="images/icons/heading/README/02-the-main-objects.svg" height="36" align="middle" alt="The main objects"></a>

```mermaid
classDiagram
    direction LR
    class ReservationService {
        +search(request) List~Itinerary~
        +book(request) BookingView
        +pay(locator) BookingView
        +cancel(locator) BookingView
        +selectSeat(locator, flightId, passengerId, seatCode) BookingView
        +joinWaitlist(request, fareClass) BookingView
        +expireHolds() int
    }
    class DepartureControl {
        +checkIn(locator, flightId) CheckInResult
        +closeFlight(flightId) GateReport
    }
    class DisruptionService {
        +cancelFlight(flightId, reason) DisruptionReport
        +changeAircraft(flightId, replacement) List~String~
    }
    class Booking {
        lock
        status
        holdUntil
    }
    class Segment {
        fareClass
        fares
        seats
    }
    class FlightInventory {
        lock
        status
        seatHolders
    }
    class CabinInventory {
        +available(index, now, departure) int
        +sell(index, seats)
        +release(index, seats)
    }
    class FareBucket {
        code
        price
        limitPercent
        refundable
    }
    class PaymentGateway {
        <<interface>>
        +charge(key, amount) PaymentResult
        +refund(key, amount)
    }
    DepartureControl --> ReservationService
    DisruptionService --> ReservationService
    ReservationService --> PaymentGateway
    ReservationService "1" o-- "*" Booking
    Booking "1" *-- "1..8" Segment
    Segment --> FlightInventory
    FlightInventory "1" *-- "2" CabinInventory
    CabinInventory "1" o-- "*" FareBucket
```

- `ReservationService` does everything a traveller asks for.
- `DepartureControl` is the airport: check-in and the gate. `DisruptionService` handles cancelled flights and aircraft changes.
- `Booking` is what the six-character code on your confirmation (the *locator*) stands for. It has one `Segment` per flight. The segment keeps the price and rules that were valid when it was sold.
- `FlightInventory` is everything that can change about one flight: seats sold, the seat map, who is on it. One lock guards it all.
- `CabinInventory` counts the seats sold in business or in economy, per fare class.
- `FareBucket` is one fare class, such as Q: a price, a limit and the refund rule.
- `ConnectionSearch` finds trips. A `SeatRule` tells it which seats it may offer: normal sale, one class for the waitlist, or any empty seat for someone whose flight was cancelled.

<a id="3-the-decisions-that-matter"></a>
## 3. <a name="h-03-the-decisions-that-matter"><img src="images/icons/heading/README/03-the-decisions-that-matter.svg" height="36" align="middle" alt="The decisions that matter"></a>

### Hold first, then pay

If the traveller paid first, the seats could be gone by the time the card is approved. So `book` takes the seats at once and `pay` comes later. A job, `expireHolds`, runs every minute and puts unpaid seats back on sale.

```mermaid
stateDiagram-v2
    [*] --> HELD : book
    [*] --> WAITLISTED : join a waitlist
    WAITLISTED --> HELD : a seat came free
    HELD --> PAYMENT_PENDING : pay
    PAYMENT_PENDING --> HELD : declined
    PAYMENT_PENDING --> TICKETED : approved
    PAYMENT_PENDING --> EXPIRED : approved too late to fly, refunded
    HELD --> EXPIRED : 20 minutes over
    WAITLISTED --> EXPIRED : class no longer sold
    HELD --> CANCELLED
    WAITLISTED --> CANCELLED
    PAYMENT_PENDING --> CANCELLED : airline cancelled, refunded
    TICKETED --> CANCELLED
    EXPIRED --> [*]
    CANCELLED --> [*]
```

`PAYMENT_PENDING` solves the hard moment. The provider may take seconds, and the hold could run out in between. But the job only ends bookings that are `HELD`, so a booking that is being paid is safe.

If the provider doesn't answer at all, nobody knows whether the card was charged. The booking keeps its seats, and the same request is sent again with the same key. The provider then returns its first answer or charges now, but never twice. Refunds work the same way: a refund the provider didn't confirm stays in `owedRefunds` and is sent again.

### Cheap seats close first

Someone who books months ahead for a holiday wants a low price. Someone who must fly tomorrow will pay more. So the airline sells the same economy seat in several classes and gives each a limit. On a flight with 16 economy seats:

| Class | Price | May sell | Sold | Still open |
|---|---|---|---|---|
| Y | 240.00 | 16 | 0 | 11 |
| M | 160.00 | 11 | 0 | 6 |
| K | 112.00 | 7 | 2 | 2 |
| Q | 80.00 | 3 | 3 | 0 |

The limits are *nested*: the 3 seats of Q are part of the 7 of K, which are part of the 11 of M. So a sale in Q also uses up K, M and Y. K has sold 2 seats and Q 3, which leaves K 7 - 5 = 2. This way the airline never turns away a traveller who pays more while it would still sell to one who pays less. `CabinInventory.available` does this sum.

Cheap classes also close with time: Q is sold until 14 days before departure, K until 7. A party always flies in one class, the cheapest with room for all of them.

### Sell a few seats too many, and settle it at the gate

About one passenger in ten doesn't turn up. An airline that sells exactly 180 seats flies with empty ones. `OverbookingPolicy` decides how many more to sell. With 90% turning up and a risk of at most 5% that too many come, a plane with 180 seats may sell 193, and one with 16 seats may sell none extra.

When too many do come, `closeFlight` looks for the mildest way out, in this order:

1. Give away the seats of passengers who didn't check in.
2. Move the best economy passengers up to free business seats.
3. Take volunteers, who get a voucher and a later flight.
4. Refuse the passengers with the lowest priority. They get compensation and a later flight, or their money back.

<a id="4-how-a-booking-flows"></a>
## 4. <a name="h-04-how-a-booking-flows"><img src="images/icons/heading/README/04-how-a-booking-flows.svg" height="36" align="middle" alt="How a booking flows"></a>

Two flights, San Francisco to Chicago (201) and Chicago to New York (202):

```mermaid
sequenceDiagram
    actor T as Traveller
    participant R as ReservationService
    participant A as Flight 201
    participant B as Flight 202
    participant P as PaymentGateway
    T->>R: book(key, 201 and 202, accepts 170.00)
    R->>A: lock
    R->>B: lock
    R->>A: cheapest class with room?
    R->>B: cheapest class with room?
    Note over R: both have room, the price is not higher
    R->>A: sell
    R->>B: sell
    Note over A,B: unlock both
    R-->>T: HELD for 20 minutes
    T->>R: pay(locator)
    Note over R: PAYMENT_PENDING, no lock held
    R->>P: charge("pay-ABC234-1", 170.00)
    P-->>R: approved
    R-->>T: TICKETED, one ticket number each
```

- **If one flight is full**, nothing is sold on the other. The locks are released and the traveller learns which flight it was.
- **If the price went up** since the search, `book` refuses with a `PriceChangedException` that carries the new price. If it went down, the traveller pays less.
- **If the card is declined**, the booking is `HELD` again until the same deadline, and the traveller can try another card.

<a id="5-when-two-users-act-at-once"></a>
## 5. <a name="h-05-when-two-users-act-at-once"><img src="images/icons/heading/README/05-when-two-users-act-at-once.svg" height="36" align="middle" alt="When two users act at once"></a>

- **Two buyers, one seat left.** The first to lock the flight gets the seat. The second then finds nothing and holds nothing, on this flight or on any other of the trip.
- **Two trips that share flights.** One booking wants 201 and 202, the other 202 and 201. `locked` always takes flights in the order of their ids, so they can't each hold one and wait for the other. A booking has a lock too, and it always comes before the flights.
- **Two people click seat 3C.** The seat map belongs to the flight's lock. One gets the seat, the other reads "taken".
- **A double click on "book".** Both requests have the same key. The second waits for the first and gets the same booking.
- **The airline cancels the flight while the card is being charged.** The trip is moved to another flight and ticketed there. If there is none, the booking is cancelled, and the charge is refunded when the approval arrives.
- **The gate closes while someone cancels.** `closeFlight` must lock every booking on the flight, but it has to know the flight's bookings first. `lockedWithPassengers` reads the list, lets go, takes the locks in the usual order, and starts again if the list has changed.

Finding a new flight for someone takes time, so `rebook` searches without locks. Then it locks, checks that the seats are still free, and searches again if they are not.

`ReservationServiceTest` starts these races with threads that begin together. One test lets eight threads book, pay, cancel and choose seats at random while a flight is cancelled. `ReservationService.check()` then counts everything again from the bookings.

<a id="6-what-changes-at-scale"></a>
## 6. <a name="h-06-what-changes-at-scale"><img src="images/icons/heading/README/06-what-changes-at-scale.svg" height="36" align="middle" alt="What changes at scale"></a>

- **Locks become conditional updates.** One row per flight, date and class. A sale is an `UPDATE` that only succeeds if enough seats are open. Flights of one trip are updated in one transaction, in id order.
- **Flights on different databases** can't share a transaction. Then the trip becomes a saga: hold each flight for a few minutes, confirm when all are held, and let the holds run out otherwise.
- **Search is served from a cache.** People search hundreds of times for each booking. The answer may be slightly old, because `book` checks the price again.
- **Payments and messages go through an outbox**, written in the same transaction as the booking. A payment without an answer is asked again a few times and then given to a daily reconciliation.
- **Limits come from forecasts.** A revenue management system works them out every night. Here they are fixed percentages.
- **Cancelled flights are solved in batches.** An optimiser looks at all passengers together. Here they are moved one booking at a time, best customers first.

<a id="7-run-it"></a>
## 7. <a name="h-07-run-it"><img src="images/icons/heading/README/07-run-it.svg" height="36" align="middle" alt="Run it"></a>

From the repository root:

```bash
mvn -pl airline-reservation-system verify                 # build and test
mvn -q -pl airline-reservation-system compile exec:java   # demo: fares, races, a full gate, a cancelled flight
```

To read the code, start with `ReservationService.hold`, which is the first half of the sequence diagram, then `pay` and `settle`. `CabinInventory` is short and holds the fare rule.

In an interview, write only `hold`, `pay` and `CabinInventory`. Waitlists, the gate and rebooking are there to talk about.
