# <span style="color:hsl(201,80%,58%)">Movie Ticket Booking System</span>

Design the booking of cinema seats: people choose a show, pick their seats on the plan, pay, and get the tickets.

**The design in one breath:** booking has two steps. First the seats are *held* for eight minutes, all of them or none, and the price is fixed. Then the user pays and the seats are *sold*. The hold is a lock that ends by itself, so a closed browser blocks nothing for long. The list of sold seats has the last word: even if a hold runs out during the payment, no seat is sold twice, and the money goes back.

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

- **Find shows** by city, film and day.
- **Seat plan** with the seats that are still free.
- **Hold** chosen seats, all of them or none.
- **Pay** and get the tickets.
- **Cancel** and get money back, depending on how early it is.

The system must guarantee:

- a seat is sold to one person only;
- nobody pays twice, however often they click;
- if there are no tickets, no money is kept, even when the payment provider is down for a while.

Assumptions to agree on first:

- A hold lasts eight minutes. There is a maximum number of seats per booking.
- The price depends on the kind of seat, and may rise as the show fills up. It is fixed when the seats are held.
- Until 24 hours before the show the refund is 100%, until 2 hours before it is 50%, after that nothing.
- The payment provider accepts a key with each charge and charges only once per key.
- Two shows in the same room don't overlap, and there is time to clean in between.

<a id="2-the-main-objects"></a>
## 2. <a name="h-02-the-main-objects"><img src="images/icons/heading/README/02-the-main-objects.svg" height="36" align="middle" alt="The main objects"></a>

```mermaid
classDiagram
    direction LR
    class BookingService {
        +availableSeats(showId) List~Seat~
        +holdSeats(userId, showId, seatIds) Booking
        +confirm(bookingId) Booking
        +cancel(bookingId) Booking
        +expireStaleHolds() int
        +retryRefunds() int
    }
    class CatalogService {
        +addShow(...) Show
        +searchShows(city, movieTitle, date, zone) List~Show~
    }
    class SeatLockProvider {
        <<interface>>
        +tryLock(showId, seatIds, ownerId, ttl) boolean
        +unlock(showId, seatIds, ownerId)
    }
    class Show {
        startTime
        bookedSeats
        +tryCommitSeats(seats, bookingId) boolean
    }
    class Booking {
        seats
        amount
        holdExpiresAt
        status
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
        +refund(idempotencyKey, amount)
    }
    BookingService --> CatalogService
    BookingService --> SeatLockProvider
    BookingService --> PricingStrategy
    BookingService --> RefundPolicy
    BookingService --> PaymentGateway
    BookingService "1" o-- "*" Booking
    CatalogService "1" o-- "*" Show
    Booking "*" --> "1" Show
```

- `BookingService` leads through holding, paying and cancelling.
- `SeatLockProvider` keeps the holds: which booking has which seat, and until when.
- `Show` is one film in one room at one time. It knows which seats are sold.
- `Booking` is what the user has: seats, price and status.
- `CatalogService` knows the films, the cinemas and the timetable.

A `Seat` belongs to the room (`Screen`) and has no status. Seat A1 can be sold for the evening and free for the afternoon, so its state belongs to the show.

<a id="3-the-decisions-that-matter"></a>
## 3. <a name="h-03-the-decisions-that-matter"><img src="images/icons/heading/README/03-the-decisions-that-matter.svg" height="36" align="middle" alt="The decisions that matter"></a>

### First hold, then sell

If we sold the seats at the first click, we would have to take them back from everybody who doesn't pay. If we locked nothing until the payment, two people would type in their card details for the same seat, and one of them would be annoyed.

So the seats are held while the user pays. The hold carries its end time, and after that everybody treats the seat as free. No timer has to fire for that. The job `expireStaleHolds` only closes the old bookings.

```mermaid
stateDiagram-v2
    [*] --> PENDING_PAYMENT : holdSeats
    PENDING_PAYMENT --> PAYMENT_IN_PROGRESS : confirm
    PAYMENT_IN_PROGRESS --> CONFIRMED : paid, seats sold
    PAYMENT_IN_PROGRESS --> PENDING_PAYMENT : declined, or no answer
    PAYMENT_IN_PROGRESS --> CANCELLED : seats were lost
    PAYMENT_IN_PROGRESS --> EXPIRED : hold was already over
    PENDING_PAYMENT --> CANCELLED : cancel
    PENDING_PAYMENT --> EXPIRED : eight minutes are over
    CONFIRMED --> CANCELLED : cancel
```

### The hold is a help, the list of sold seats decides

A payment can take longer than the hold. Then someone else may have the seats when the money arrives. So `confirm` doesn't trust the hold. It asks the show at the end: `tryCommitSeats` enters all the seats as sold, or none of them. If that fails, the booking is cancelled and the user gets the money back.

### Every answer from the payment provider can get lost

"Timeout" doesn't mean "not paid". The provider may have taken the money, and only the answer was lost. Two rules follow from that:

- **Charge with a fixed key.** The key is the booking id. If the user clicks again, the provider recognises the key and doesn't charge a second time.
- **Give back what was perhaps taken.** If the user gives up after a timeout, the booking ends unpaid. We then send a refund for that key anyway. If nothing was charged, the provider does nothing.

A refund can fail as well. So the amount is written down first, and `retryRefunds` sends it until it gets through. The seats don't wait for that, they are free at once.

<a id="4-how-a-booking-flows"></a>
## 4. <a name="h-04-how-a-booking-flows"><img src="images/icons/heading/README/04-how-a-booking-flows.svg" height="36" align="middle" alt="How a booking flows"></a>

```mermaid
sequenceDiagram
    actor U as User
    participant B as BookingService
    participant K as SeatLockProvider
    participant P as PaymentGateway
    participant S as Show
    U->>B: holdSeats(user, show, [A1, A2])
    B->>K: tryLock([A1, A2], booking, 8 min)
    K-->>B: true
    B-->>U: booking, 500.00, PENDING_PAYMENT
    U->>B: confirm(booking)
    B->>P: charge(booking id, user, 500.00)
    P-->>B: success
    B->>K: tryLock again: still ours?
    K-->>B: true
    B->>S: tryCommitSeats([A1, A2])
    S-->>B: true
    B->>K: unlock([A1, A2])
    B-->>U: CONFIRMED
```

If the card is declined, the hold stays. The user can try another card until the eight minutes are over.

<a id="5-when-two-users-act-at-once"></a>
## 5. <a name="h-05-when-two-users-act-at-once"><img src="images/icons/heading/README/05-when-two-users-act-at-once.svg" height="36" align="middle" alt="When two users act at once"></a>

- **Two users click the same seat.** Each seat is locked in one atomic step (`ConcurrentHashMap.compute`). One gets it, the other reads that the seat is held.
- **One wants A1 and A2, the other A2 and A3.** Seats are locked in sorted order, so both would meet at A2. The one who comes second gives back what they already had. A3 doesn't stay blocked.
- **The user clicks "Pay" twice.** The first click moves the booking to `PAYMENT_IN_PROGRESS` with a compare-and-set. The second one can't do that and doesn't charge.
- **A seat is sold just as another user looks at it.** `confirm` first enters the seat as sold and only then ends the hold. `holdSeats` first locks and then looks once more whether the seat is sold. So there is no gap between the two.

`BookingServiceTest` lets 100 users fight for one seat, and 100 users for overlapping pairs. Each seat is sold once, and all others can still be booked.

<a id="6-what-changes-at-scale"></a>
## 6. <a name="h-06-what-changes-at-scale"><img src="images/icons/heading/README/06-what-changes-at-scale.svg" height="36" align="middle" alt="What changes at scale"></a>

- **Holds go to Redis:** `SET seat:{show}:{seat} {booking} NX PX 480000`. Redis deletes the key by itself after eight minutes. Several seats go into one script, so it is all or none. Whoever ends a hold early first checks that it still carries their booking id.
- **Sold seats go to the database,** with the primary key `(show_id, seat_id)`. This is the last word. Even if Redis loses its data, no seat is sold twice.
- **Bookings and open refunds** are rows too. A job looks for payments that never finished, and asks the provider.
- **Seat plans** may be one or two seconds old. Whoever clicks a seat that is gone is told so by `holdSeats`.
- **A big premiere:** users wait in a virtual queue and are let in group by group. Without it, everyone would hit the same few rows.

<a id="7-run-it"></a>
## 7. <a name="h-07-run-it"><img src="images/icons/heading/README/07-run-it.svg" height="36" align="middle" alt="Run it"></a>

From the repository root:

```bash
mvn -pl movie-ticket-booking-system verify                      # build and test
mvn -q -pl movie-ticket-booking-system compile exec:java        # demo: 20 users want the same two seats
```

To read the code, start with `BookingService.holdSeats` and `confirm`, then `InMemorySeatLockProvider.tryLock` and `Show.tryCommitSeats`.

In an interview, write these four methods. The price, the refund rule and the timetable can stay interfaces.
