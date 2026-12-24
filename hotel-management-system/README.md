# <span style="color:hsl(201,80%,58%)">Hotel Management System</span>

Design the software of a hotel: guests search and book rooms, arrive, stay and pay, and the hotel sells as many nights as it can without promising a room it doesn't have.

**The design in one breath:** guests book a *type* of room, such as a Double, and the actual room is chosen when they arrive. For each type and night the system counts how many rooms are sold. A booking takes one on every night of the stay under one lock, or none. The room is held for ten minutes while the guest pays. Every night at about two o'clock the *night audit* closes the day: it charges the nights, deals with guests who didn't come and moves the hotel's date on.

This page is the explanation you can give aloud. The questions that usually come next are in [FOLLOW-UPS.md](FOLLOW-UPS.md).

---

<a id="table-of-contents"></a>
## <a name="h-00-table-of-contents"><img src="images/icons/heading/README/00-table-of-contents.svg" height="36" align="middle" alt="Table of contents"></a>

1. [Requirements](#1-requirements)
2. [The main objects](#2-the-main-objects)
3. [The decisions that matter](#3-the-decisions-that-matter)
4. [How a stay flows](#4-how-a-stay-flows)
5. [When two users act at once](#5-when-two-users-act-at-once)
6. [What changes at scale](#6-what-changes-at-scale)
7. [Run it](#7-run-it)

---

<a id="1-requirements"></a>
## 1. <a name="h-01-requirements"><img src="images/icons/heading/README/01-requirements.svg" height="36" align="middle" alt="Requirements"></a>

- **Search** room types for some dates and a number of guests, with prices.
- **Book** one room or a whole group: hold, pay, confirm. Change the dates or cancel by the rules of the rate.
- **Arrive.** Give the guest a clean room of the right type, or find a way out if there is none.
- **Stay and leave.** Collect extras on the bill, settle it, and send the room to housekeeping.
- **Run the hotel.** Cleaning, repairs and the nightly closing of the books.

The system must guarantee:

- no night is sold more often than the hotel allows, however many people book at the same moment;
- a guest pays the price they saw, once;
- two desks never hand out the same room.

Assumptions to agree on first:

- A stay from the 5th to the 7th is two nights, the 5th and the 6th. Another guest can arrive on the 7th.
- There are two rates. *Flexible* is paid when leaving and can be cancelled for free until 48 hours before arrival; after that it costs the first night. *Non-refundable* is 12% cheaper and paid at once.
- A type may be oversold by a few percent, because some guests never come.
- Booking sites, loyalty points, and promising one particular room in advance are out of scope.

<a id="2-the-main-objects"></a>
## 2. <a name="h-02-the-main-objects"><img src="images/icons/heading/README/02-the-main-objects.svg" height="36" align="middle" alt="The main objects"></a>

```mermaid
classDiagram
    direction LR
    class HotelService {
        +search(stay, guests, roomsWanted) List~Offer~
        +hold(request) Booking
        +confirm(bookingId, cardToken) Booking
        +cancel(bookingId) Cancellation
        +checkIn(bookingId) CheckInResult
        +checkOut(bookingId) Receipt
        +runNightAudit() AuditReport
    }
    class Booking {
        lock
        status
        quote
        roomNumber
    }
    class Folio {
        +balance() Money
        +entries() List~Entry~
    }
    class RoomInventory {
        lock
        sold
        outOfOrder
        +tryReserve(stay) boolean
        +release(stay)
        +move(from, to) boolean
    }
    class Room {
        state
        +occupy(bookingId) boolean
        +vacate(bookingId) boolean
    }
    class PricingEngine {
        +price(type, stay, plan, occupancy) Quote
    }
    class PricingRule {
        <<interface>>
        +apply(night, rate) Money
    }
    class PaymentGateway {
        <<interface>>
        +authorize(idempotencyKey, cardToken, amount) String
        +capture(authorizationId, amount)
        +charge(idempotencyKey, cardToken, amount) String
        +refund(idempotencyKey, paymentId, amount)
    }
    HotelService "1" o-- "*" Booking
    Booking "1" *-- "1" Folio
    HotelService "1" o-- "*" RoomInventory
    HotelService "1" o-- "*" Room
    HotelService --> PricingEngine
    PricingEngine --> PricingRule
    HotelService --> PaymentGateway
```

- `HotelService` is the front desk: every request goes through it.
- `Booking` is one room for one stay. It keeps the `Quote`, the price of each night that the guest agreed to.
- `Folio` is the guest's bill. Entries are only added, never changed, so every cent can be explained.
- `RoomInventory` counts for one room type how many rooms are sold on each night.
- `Room` is a real room with a number. It matters only from arrival to departure.
- `PricingEngine` runs the base rate through a list of `PricingRule`s, night by night.
- `Housekeeping` is the list of rooms to clean.

<a id="3-the-decisions-that-matter"></a>
## 3. <a name="h-03-the-decisions-that-matter"><img src="images/icons/heading/README/03-the-decisions-that-matter.svg" height="36" align="middle" alt="The decisions that matter"></a>

### Sell types, not rooms

Suppose bookings named a room. A guest wants three nights, and each night some Double is free, but never the same one. The booking would be refused although there is space. So guests book a type, and `RoomInventory` keeps one number per night. With three Doubles:

| Night | Sold | A stay from the 5th to the 8th? |
|---|---|---|
| 5th | 1 | room |
| 6th | 3 | full, so nothing is taken on any night |
| 7th | 2 | room |

`tryReserve` checks all the nights and only then adds one to each, under the lock of that type.

Overbooking becomes simple too. With 10 rooms and an allowance of 10%, the limit is 11 instead of 10.

### Hold, then pay

Typing in a card takes a minute. Without a hold, two guests could pay for the last room. So `hold` takes the nights and fixes the price for ten minutes, and `confirm` pays. A job, `expireHolds`, puts forgotten holds back on sale every minute.

```mermaid
stateDiagram-v2
    [*] --> HELD : hold
    HELD --> CONFIRMED : confirm
    HELD --> EXPIRED : 10 minutes over
    HELD --> CANCELLED : cancel
    CONFIRMED --> CHECKED_IN : checkIn
    CONFIRMED --> CANCELLED : cancel
    CONFIRMED --> NO_SHOW : night audit
    CONFIRMED --> RELOCATED : no room left
    CHECKED_IN --> CHECKED_OUT : checkOut
    EXPIRED --> [*]
    CANCELLED --> [*]
    NO_SHOW --> [*]
    RELOCATED --> [*]
    CHECKED_OUT --> [*]
```

With the flexible rate nothing is paid yet. The card is only *authorised* for the first night, which is the most that a late cancellation or a guest who doesn't come can cost.

### If the card provider doesn't answer

Then nobody knows whether the money moved. There are two cases:

- **The guest is waiting,** in `confirm` or `checkOut`. The attempt fails, and the guest can try again, even with another card. Later, `retryPayments` sends the old request again with its old key. If the money was taken, the provider only says so again. If the request never arrived, it is taken now. Either way the hotel then knows the payment and gives the money back.
- **The decision is already made,** such as a cancellation with a fee or a refund. It stands, and the request is sent again until the provider confirms it. The key makes sure that it takes effect only once.

The report of the night audit says how many payments are still open, so nobody has to find them in a log.

### No clean room at arrival

`checkIn` tries four things in this order:

1. A clean room of the booked type. If several are clean, the one that fits the guest's wishes best.
2. A free upgrade to a better type, if that type has a room to spare on every night of the stay.
3. A place in the queue, if a room of the type will be free tonight. Housekeeping cleans that type first, and the first guest in the queue gets the room at once.
4. Another hotel nearby. This hotel pays for it and gives the money back.

<a id="4-how-a-stay-flows"></a>
## 4. <a name="h-04-how-a-stay-flows"><img src="images/icons/heading/README/04-how-a-stay-flows.svg" height="36" align="middle" alt="How a stay flows"></a>

Mira books a Double with the flexible rate for 242.00:

```mermaid
sequenceDiagram
    actor G as Guest
    participant H as HotelService
    participant I as RoomInventory
    participant P as PaymentGateway
    G->>H: hold(key, DBL, 5th to 7th, FLEXIBLE)
    H->>I: tryReserve(5th to 7th)
    I-->>H: true
    H-->>G: B1001 HELD, 242.00, 10 minutes
    G->>H: confirm(B1001, card)
    H->>P: authorize("B1001/payment-1", card, 110.00)
    H-->>G: CONFIRMED
    G->>H: checkIn(B1001)
    Note over H: a clean Double is occupied: room 102
    H-->>G: CheckedIn(102)
    Note over H: runNightAudit posts each night to the folio
    G->>H: checkOut(B1001)
    H->>P: charge("B1001/payment-2", card, 242.00)
    Note over H: release the card hold, room 102 needs cleaning
    H-->>G: Receipt
```

- **If the hold has expired,** `confirm` refuses, even if the job hasn't run yet.
- **If the card is declined at check-out,** nothing has changed. The guest is still checked in and can use another card.
- **If the guest leaves early,** the unused nights go back on sale. With the flexible rate they cost nothing.

### Why the hotel has its own date

A guest who arrives at 1:30 at night comes for the night that began yesterday. So the hotel doesn't look at the clock. It has a *business date*, and only `runNightAudit` moves it on. Before that, the audit

- charges every guest in the house for the night, once;
- charges guests who didn't come and sells their other nights again;
- moves guests who are still waiting for a room to the other hotel;
- lets holds expire and extends repairs that are late.

Each step first checks whether it was already done. If the audit breaks off halfway, it can simply run again.

<a id="5-when-two-users-act-at-once"></a>
## 5. <a name="h-05-when-two-users-act-at-once"><img src="images/icons/heading/README/05-when-two-users-act-at-once.svg" height="36" align="middle" alt="When two users act at once"></a>

There is one lock per booking and one per room type. The order is always booking first, then type, so two threads can't wait for each other forever.

- **Fifty guests want the last three Doubles.** They take turns at the lock of the type. Three get one, and the others are refused without touching any night.
- **Someone clicks "book" twice.** Each request has a key. The second one waits for the first and gets the same booking.
- **A guest cancels while the payment is running.** Both need the booking's lock. The cancellation comes second and finds a confirmed booking.
- **Two desks check in two guests.** `Room.occupy` is a compare-and-set from `VACANT_CLEAN` to `OCCUPIED`. One desk gets the room, the other tries the next one.
- **A guest arrives while the night audit runs.** The booking's lock decides: checked in and charged, or a guest who didn't come, never both.
- **A guest moves to other dates.** `RoomInventory.move` frees the old nights and takes the new ones under one lock. If the new ones are full, the old ones are still there.

`HotelServiceTest` starts these races with virtual threads. One test runs 300 threads that book, pay, change and cancel at random, and then compares the counts with the bookings.

<a id="6-what-changes-at-scale"></a>
## 6. <a name="h-06-what-changes-at-scale"><img src="images/icons/heading/README/06-what-changes-at-scale.svg" height="36" align="middle" alt="What changes at scale"></a>

- **The counts become rows,** one per type and night. A booking adds one to each night with an `UPDATE` that only touches nights with `sold < capacity`. If fewer rows changed than there are nights, the transaction rolls back.
- **Each hotel is independent,** so a chain splits its data by hotel. The audit runs in each hotel's own night.
- **Booking sites** get the free rooms from a *channel manager*. They book through the same `hold`, so everybody sells from the same counts.
- **Search** reads a cache. The answer may be a little old, but `hold` checks again.
- **Payments and messages** are written to an outbox in the same transaction as the booking, and a worker sends them. Here a queue in memory does that.
- **Card holds** run out after about a week. For bookings made months ahead, the card is stored and authorised again shortly before arrival.

<a id="7-run-it"></a>
## 7. <a name="h-07-run-it"><img src="images/icons/heading/README/07-run-it.svg" height="36" align="middle" alt="Run it"></a>

From the repository root:

```bash
mvn -pl hotel-management-system verify                      # build and test
mvn -q -pl hotel-management-system compile exec:java        # demo: two days at one hotel, from search to check-out
```

To read the code, start with `RoomInventory`, then `HotelService.hold` and `confirm`, then `checkIn`.

In an interview, write `RoomInventory.tryReserve`, `hold` and `confirm`. Housekeeping, repairs and the audit are there to talk about.
