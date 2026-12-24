# <span style="color:hsl(201,80%,58%)">Ride-Sharing System</span>

Design the core of a ride-hailing app: a rider sees a price, asks for a ride, and gets one nearby driver.

**The design in one breath:** every free driver is stored under a geohash, a short text where nearby places share the same beginning, so "who is near?" is a small range search. The ride is offered to one driver at a time. An atomic step reserves that driver, so two rides never get the same one. The price is fixed in a quote and held on the card when the ride is requested. How a ride ends is decided first, and the payment follows, even if the payment provider is down at that moment.

This page is the explanation you can give aloud. The questions that usually come next are in [FOLLOW-UPS.md](FOLLOW-UPS.md).

---

<a id="table-of-contents"></a>
## <a name="h-00-table-of-contents"><img src="images/icons/heading/README/00-table-of-contents.svg" height="36" align="middle" alt="Table of contents"></a>

1. [Requirements](#1-requirements)
2. [The main objects](#2-the-main-objects)
3. [The decisions that matter](#3-the-decisions-that-matter)
4. [How a ride flows](#4-how-a-ride-flows)
5. [When two things happen at once](#5-when-two-things-happen-at-once)
6. [What changes at scale](#6-what-changes-at-scale)
7. [Run it](#7-run-it)

---

<a id="1-requirements"></a>
## 1. <a name="h-01-requirements"><img src="images/icons/heading/README/01-requirements.svg" height="36" align="middle" alt="Requirements"></a>

- **Quote:** the rider sees a price per ride type before booking. It is valid for 5 minutes, even if demand rises.
- **Match:** the ride is offered to the best free driver nearby. If that driver declines or stays silent, the next one is asked.
- **Ride:** the driver arrives, starts the trip with the rider's PIN and completes it. The rider pays the quoted price.
- **Cancel:** both sides can cancel before the trip starts. A late cancellation costs the rider a fee.
- **Never** give one driver to two rides, or one ride to two drivers, and **never** charge twice.

Assumptions to agree on first:

- A driver has 15 seconds to answer an offer. The search starts within 3 km and widens to 6 km. After 3 minutes without a driver the ride is closed, and nothing is charged.
- The quoted price holds if the trip ends within 0.5 km of the quoted drop-off. If it ends elsewhere, it is priced again from the distance driven.
- Cancelling is free while the app is still looking, for 2 minutes after a driver accepts, and when the driver is more than 5 minutes late.
- Shared rides, scheduled rides and tips are out of scope.

<a id="2-the-main-objects"></a>
## 2. <a name="h-02-the-main-objects"><img src="images/icons/heading/README/02-the-main-objects.svg" height="36" align="middle" alt="The main objects"></a>

```mermaid
classDiagram
    class RideService {
        +quote(riderId, pickup, dropoff, type) Quote
        +requestRide(request) Ride
        +acceptOffer(driverId, rideId) Ride
        +completeTrip(driverId, rideId) Receipt
        +cancelRide(riderId, rideId) Cancellation
        +processTimeouts()
    }
    class Ride {
        status
        quote
        pendingOffer
        receipt
    }
    class Driver {
        -AtomicReference~State~ state
        +reserve(rideId) boolean
        +accept(rideId) boolean
        +release(rideId) boolean
    }
    class DriverMatcher {
        +candidates(pickup, type, radiusKm, excluded, now) List~Candidate~
    }
    class DriverIndex {
        +update(driverId, point)
        +near(point, radiusKm) Set~String~
    }
    class PaymentGateway {
        <<interface>>
        +authorize(key, card, amount) String
        +capture(authorizationId, amount)
        +voidAuthorization(authorizationId)
        +charge(key, card, amount) String
    }
    RideService *-- Ride
    RideService *-- Driver
    RideService --> DriverMatcher
    RideService --> PaymentGateway
    DriverMatcher --> DriverIndex
    Ride --> Driver
```

- `RideService` is the only object the apps and the timer talk to.
- `Ride` is one ride from request to end. It holds its `Quote`, the open `Offer` and later the `Receipt`.
- `Driver` is a driver with a car, a position and a state. The state is one value: the status together with the ride it belongs to.
- `DriverMatcher` answers "who could take this ride?" with the help of `DriverIndex`, and `DriverRanker` puts the answers in order.
- `FareCard` and `SurgePricing` make the price.

<a id="3-the-decisions-that-matter"></a>
## 3. <a name="h-03-the-decisions-that-matter"><img src="images/icons/heading/README/03-the-decisions-that-matter.svg" height="36" align="middle" alt="The decisions that matter"></a>

### Finding drivers near a point

Checking the distance to every driver in the city for every ride is too slow. So the map is cut into cells. A **geohash** gives each cell a short text, and each extra character is a smaller cell inside the last one. That means a big cell is simply a beginning: all drivers in `ezjmg` have a geohash that starts with `ezjmg`. `DriverIndex` keeps the drivers in a sorted map, where "starts with" is a quick range search.

There is one trap. Two drivers can stand a metre apart on both sides of a cell border and have completely different texts. So the search always takes the pickup's cell **and its 8 neighbours**, with cells at least as large as the radius. After that, the real distance is checked for the few drivers found.

The nearest driver is the one who arrives first, not the one with the shortest line on the map. So `DriverRanker` sorts by time to the pickup, then by rating.

### One offer at a time

The app could send the ride to five drivers and take the first answer. That's fast, but four drivers tapped for nothing. Here an offer **reserves** the driver for this ride, so a driver who accepts in time gets the ride, unless the rider has just cancelled. The price is time: each driver who ignores the offer costs 15 seconds.

### A ride is a state machine

```mermaid
stateDiagram-v2
    [*] --> MATCHING : requestRide
    MATCHING --> ACCEPTED : acceptOffer
    ACCEPTED --> ARRIVED : driverArrived
    ARRIVED --> IN_PROGRESS : startTrip with the PIN
    IN_PROGRESS --> COMPLETED : completeTrip
    ACCEPTED --> MATCHING : driver gone
    ARRIVED --> MATCHING : driver gone
    MATCHING --> UNMATCHED : 3 minutes, no driver
    COMPLETED --> [*]
    UNMATCHED --> [*]
```

"Driver gone" means that the driver cancelled, or that the phone went silent on the way. The rider keeps the price and the search starts again. From `MATCHING`, `ACCEPTED` and `ARRIVED` a ride can also become `CANCELLED`. The allowed moves are listed in one place, `RideStatus.canMoveTo`. Everything else is refused, for example starting a trip nobody accepted.

### Decide first, the payment follows

The quoted price is **held** on the card at the request. Nothing is taken yet, but the money is sure to be there. At the end the hold is used up to the real price, and the rest is released.

What if the payment provider doesn't answer at that moment? A ride must not hang half finished, with a driver who can't take the next one. So `RideService` first decides how the ride ends and what it costs, and frees the driver. The payment is sent after that. If there is no answer, it goes into a queue, and the timer sends **the same payment again**. Sending it twice is safe, because the provider recognises it: a hold can be used only once, and a charge carries a key such as `T1001/extra`.

<a id="4-how-a-ride-flows"></a>
## 4. <a name="h-04-how-a-ride-flows"><img src="images/icons/heading/README/04-how-a-ride-flows.svg" height="36" align="middle" alt="How a ride flows"></a>

```mermaid
sequenceDiagram
    actor R as Rider
    participant S as RideService
    participant P as PaymentGateway
    actor A as Driver Ayo
    actor B as Driver Bea
    R->>S: requestRide(quote Q1, 11.40)
    S->>P: authorize(11.40)
    Note over S: reserve Ayo, 15 seconds
    S->>A: new ride?
    A->>S: declineOffer
    S->>B: new ride?
    B->>S: acceptOffer
    S-->>R: Bea is on the way, your PIN is 4236
    B->>S: driverArrived
    B->>S: startTrip(4236)
    Note over S: GPS points add up the distance
    B->>S: completeTrip
    Note over S: ended where quoted: 11.40
    S->>P: capture(11.40)
    S-->>B: receipt, you earn 7.80
```

The 11.40 is 6 km and 12 minutes: 2.00 base + 6.00 for the distance + 2.40 for the time + 1.00 booking fee. The driver gets 75% of everything except the booking fee.

If the ride had gone 2 km further, the 11.40 would come from the hold, and the difference would be a second charge. If the card declines it, the rider owes that amount and has to pay it before the next ride. The driver is paid in full either way.

<a id="5-when-two-things-happen-at-once"></a>
## 5. <a name="h-05-when-two-things-happen-at-once"><img src="images/icons/heading/README/05-when-two-things-happen-at-once.svg" height="36" align="middle" alt="When two things happen at once"></a>

A **ride** has a lock, because its status, offer and driver change together. A **driver** has no lock. All the rides compete for drivers, so the state changes by compare-and-set: "from free to reserved for T1001, but only if still free".

- **Two rides want the same driver.** One compare-and-set succeeds. The other ride goes on to its next candidate at once. With 20 riders and 5 drivers, there are 5 offers to 5 different drivers (`manyRidersFewDriversNeverShareADriver`).
- **The driver accepts just as the time runs out.** Both need the ride's lock, so one comes first. The offer moves on exactly once, and a late yes is refused (`acceptingRacesTheOfferTimeout`).
- **The driver accepts just as the rider cancels.** In both orders the ride ends cancelled, the driver is free, and the hold is released (`acceptingRacesTheRiderCancelling`).
- **An old ride lets go of a driver who already has a new one.** The state contains the ride's id, so `release("T1001")` does nothing to a driver on T1002.
- **The app sends the request twice.** Each request has a key. The second call waits for the first and returns the same ride (`retriedRequestsAreIdempotent`).
- **The provider is down when a ride ends.** The ride is over, and the money is taken later, once (`aTripEndsWhenTheProviderDoesNotAnswer`).

`driversAndRidesAgreeUnderConcurrency` does all of this at random and then checks that rides, drivers and card holds agree.

<a id="6-what-changes-at-scale"></a>
## 6. <a name="h-06-what-changes-at-scale"><img src="images/icons/heading/README/06-what-changes-at-scale.svg" height="36" align="middle" alt="What changes at scale"></a>

- **Split by region.** A ride in one city never needs a driver from another. Each region has its own index in memory. A search near a border also asks the neighbour.
- **Positions** are most of the traffic: a million drivers who report every 4 seconds are 250,000 updates a second. Only the newest one matters for matching, so they go through a stream into memory, not into the database.
- **Reserving a driver** becomes a conditional update: `UPDATE drivers SET status = 'OFFERED', ride_id = ? WHERE id = ? AND status = 'AVAILABLE'`. One row changed means you have the driver.
- **The queue of unanswered payments** lives in memory here. It must be a table, written together with the ride's new status, or a restart loses it.
- **Busy areas** collect requests for a second or two and match them together, which shortens the total waiting time.

<a id="7-run-it"></a>
## 7. <a name="h-07-run-it"><img src="images/icons/heading/README/07-run-it.svg" height="36" align="middle" alt="Run it"></a>

From the repository root:

```bash
mvn -pl ride-sharing-system verify                      # build and test
mvn -q -pl ride-sharing-system compile exec:java        # demo: a ride, a concert, 12 riders for 4 drivers
```

Start reading at `RideService.requestRide()`, then `dispatch()` and `Driver.reserve()`, then `completeTrip()`. In an interview, write the ride's states, the driver's compare-and-set and `dispatch` first. A plain loop over all drivers is enough for the search; explain the geohash with a drawing.
