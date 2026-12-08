# Ride-Sharing System

> Design the core of a ride-hailing platform: nearby-driver search with a geohash index, one-at-a-time driver offers, surge pricing per zone, upfront prices locked in a quote, a pickup PIN, cancellation and no-show fees, GPS-measured fares, and card payments that always add up.

A ride-hailing app looks like "find the nearest car", but the hard parts are elsewhere. A million drivers move every few seconds, so "nearest" must be answered from an index without scanning them all. Each ride must go to exactly one driver while each driver sees only one offer at a time, even when twenty riders press the button at the same moment. Prices react to demand but must never change while a rider is deciding. And phones misbehave: pings arrive late and out of order, GPS jumps across the city, clocks are wrong, batteries die halfway to a pickup. This module models these the way production systems do: a geohash index, a driver state machine changed by compare-and-set, sequential offers with timeouts, surge from requests per free driver, upfront quotes, idempotent requests, and a card hold captured at the end.

---

## Table of Contents

1. [Problem Statement](#1-problem-statement)
2. [Clarifying Questions](#2-clarifying-questions)
3. [Requirements](#3-requirements)
4. [Use Case Diagram](#4-use-case-diagram)
5. [Core Entities](#5-core-entities)
6. [Class Diagram](#6-class-diagram)
7. [Sequence Diagram: Request, Retry and One Offer at a Time](#7-sequence-diagram-request-retry-and-one-offer-at-a-time)
8. [Sequence Diagram: Pickup, Trip and Payment](#8-sequence-diagram-pickup-trip-and-payment)
9. [State Machine Diagrams](#9-state-machine-diagrams)
10. [Activity Diagram: Dispatching a Ride](#10-activity-diagram-dispatching-a-ride)
11. [Geo Index, Prices and Money in Detail](#11-geo-index-prices-and-money-in-detail)
12. [Data Flow Diagram: Locations, Prices and Money](#12-data-flow-diagram-locations-prices-and-money)
13. [Design Patterns, Principles and Best Practices](#13-design-patterns-principles-and-best-practices)
14. [Concurrency and Thread Safety](#14-concurrency-and-thread-safety)
15. [Edge Cases and Cross-Questions](#15-edge-cases-and-cross-questions)
16. [Scaling to Production](#16-scaling-to-production)
17. [Design Decisions and Trade-offs](#17-design-decisions-and-trade-offs)
18. [Interview Q&A](#18-interview-qa)
    - [Q1. How do you find drivers near a rider without scanning all of them?](#q1-how-do-you-find-drivers-near-a-rider-without-scanning-all-of-them)
    - [Q2. What is the geohash edge problem, and how do you handle it?](#q2-what-is-the-geohash-edge-problem-and-how-do-you-handle-it)
    - [Q3. Geohash, quadtree, H3 or S2: which would you use?](#q3-geohash-quadtree-h3-or-s2-which-would-you-use)
    - [Q4. Why offer a ride to one driver at a time instead of several?](#q4-why-offer-a-ride-to-one-driver-at-a-time-instead-of-several)
    - [Q5. Why rank drivers by time to the pickup rather than distance?](#q5-why-rank-drivers-by-time-to-the-pickup-rather-than-distance)
    - [Q6. What happens when no driver is free nearby?](#q6-what-happens-when-no-driver-is-free-nearby)
    - [Q7. Two rides want the same driver at the same moment. What happens?](#q7-two-rides-want-the-same-driver-at-the-same-moment-what-happens)
    - [Q8. A driver accepts exactly when the offer expires. Who wins?](#q8-a-driver-accepts-exactly-when-the-offer-expires-who-wins)
    - [Q9. The rider cancels just as the driver accepts. What happens?](#q9-the-rider-cancels-just-as-the-driver-accepts-what-happens)
    - [Q10. Why compare-and-set for drivers but a lock for rides?](#q10-why-compare-and-set-for-drivers-but-a-lock-for-rides)
    - [Q11. How do you stop a retried request from booking two rides or charging twice?](#q11-how-do-you-stop-a-retried-request-from-booking-two-rides-or-charging-twice)
    - [Q12. Pings arrive late, out of order or with a wrong clock. How do you cope?](#q12-pings-arrive-late-out-of-order-or-with-a-wrong-clock-how-do-you-cope)
    - [Q13. A driver's phone dies on the way to the pickup. Then what?](#q13-a-drivers-phone-dies-on-the-way-to-the-pickup-then-what)
    - [Q14. How do you measure the trip distance when the GPS jumps?](#q14-how-do-you-measure-the-trip-distance-when-the-gps-jumps)
    - [Q15. How does surge pricing work here?](#q15-how-does-surge-pricing-work-here)
    - [Q16. Surge goes up while the rider is deciding. Which price do they pay?](#q16-surge-goes-up-while-the-rider-is-deciding-which-price-do-they-pay)
    - [Q17. When can the final price differ from the upfront price?](#q17-when-can-the-final-price-differ-from-the-upfront-price)
    - [Q18. Why hold the card at request instead of charging at the end?](#q18-why-hold-the-card-at-request-instead-of-charging-at-the-end)
    - [Q19. The card declines the extra after a longer trip. Now what?](#q19-the-card-declines-the-extra-after-a-longer-trip-now-what)
    - [Q20. How are cancellation fees decided, and why these rules?](#q20-how-are-cancellation-fees-decided-and-why-these-rules)
    - [Q21. How do you make sure the rider gets into the right car?](#q21-how-do-you-make-sure-the-rider-gets-into-the-right-car)
    - [Q22. How does this scale to millions of drivers?](#q22-how-does-this-scale-to-millions-of-drivers)
    - [Q23. Would you match greedily or in batches?](#q23-would-you-match-greedily-or-in-batches)
    - [Q24. How would you add shared (pooled) rides?](#q24-how-would-you-add-shared-pooled-rides)
    - [Q25. How would you add scheduled rides?](#q25-how-would-you-add-scheduled-rides)
19. [Complexity](#19-complexity)
20. [Interview Plan (60-90 min)](#20-interview-plan-60-90-min)
21. [Project Structure and How to Run](#21-project-structure-and-how-to-run)

---

## 1. Problem Statement

Riders compare upfront prices for each ride type, request a ride, and are matched with a nearby driver. Each offer goes to one driver at a time, who has 15 seconds to accept. The driver drives to the pickup, the rider gives a PIN, and the trip starts. During the trip the phone reports GPS points. At the end the rider pays the upfront price, or a metered price if the trip ended somewhere else. Riders and drivers can cancel under clear rules, drivers can report no-shows, and both sides rate each other. Prices surge where requests outnumber free drivers.

## 2. Clarifying Questions

| Question | Assumption |
|---|---|
| Which ride types? | Economy, XL (6 seats) and Premium. An XL car can also take Economy riders; Premium is its own service. |
| How does the rider see the price? | An upfront price per ride type, valid for 5 minutes, including surge. Requesting within that time charges exactly that price, unless the drop-off changes. |
| How are drivers chosen? | Nearest by time to the pickup, then the better-rated one. Offers go to one driver at a time, 15 seconds each. The search starts within 3 km and widens to 6 km. After 3 minutes without a driver, the ride closes. |
| How does surge work? | Per zone (a precision-5 geohash cell, about 4 km x 5 km at mid latitudes) and ride type: requests in the last 10 minutes divided by free drivers in the zone. 1.5 per driver gives 1.3x, 2 gives 1.6x, 3 or more gives 2.0x (the cap). |
| Payments? | Card tokens only. The upfront price is held on the card at request time and captured at the end; anything more is charged separately; a declined extra becomes a balance the rider pays before the next ride. |
| Cancellations? | Free while looking for a driver, for 2 minutes after one accepts, and whenever the driver is more than 5 minutes later than promised. Otherwise a fee per ride type. A driver who waited 5 minutes at the pickup can report a no-show. |
| Safety? | The driver can mark arrival only within 250 m of the pickup, and starts the trip only with the rider's 4-digit PIN. |
| Locations? | Phones ping every few seconds with their own timestamp. Late, repeated or future-stamped pings are ignored. A free driver silent for 30 seconds goes offline; a driver on the way silent for 2 minutes is replaced. |
| Out of scope | Pooling, scheduled rides, airport queues, tips, a routing service, multi-stop trips. Discussed in the Q&A. |

## 3. Requirements

**Functional**
- Quotes per ride type: upfront price, trip distance and time, surge, time for the nearest suitable driver to arrive.
- Request with a client idempotency key; one active ride per rider; a quote is used once.
- Dispatch: one offer at a time, nearest first, 15-second timeout, decline or miss moves on, the search widens, rides wait for drivers until a 3-minute deadline.
- Pickup: arrival near the pickup, PIN to start, waiting beyond 2 minutes charged per minute.
- Trip: GPS distance with jump filtering; completion charges the upfront price or a metered price for a different drop-off.
- Cancellations by the rider (free or fee), by the driver (rider re-matched at the same price), no-shows; ratings both ways, once per ride.
- Driver availability: online, offline, location pings, stale drivers taken offline.

**Non-functional**
- A driver is never offered or given two rides at once; a ride never has two drivers, under any concurrency.
- Retries never create a second ride, take a second card hold or charge twice; driver-app retries return the first result.
- The quoted price is the price charged; every receipt splits exactly between driver earnings and the platform; money taken from cards equals receipts, fees and settled balances.
- Different rides proceed in parallel; nothing can deadlock.
- Every timer step can run again safely, so the dispatch timer can run on any schedule.

## 4. Use Case Diagram

```mermaid
flowchart LR
    rider(["Rider"])
    driver(["Driver"])
    timer(["Dispatch timer (every second)"])
    gateway(["Payment gateway"])
    subgraph platform ["Ride-Sharing System"]
        prices(["Compare upfront prices"])
        request(["Request a ride"])
        cancel(["Cancel a ride"])
        rate(["Rate the other side"])
        settle(["Pay an unpaid balance"])
        online(["Go online or offline, share location"])
        answer(["Accept or decline an offer"])
        pickup(["Arrive, start with the PIN"])
        finish(["Complete the trip"])
        noshow(["Report a no-show, cancel before pickup"])
        timeouts(["Expire offers, retry or close matching, replace silent drivers"])
    end
    rider --> prices
    rider --> request
    rider --> cancel
    rider --> rate
    rider --> settle
    driver --> online
    driver --> answer
    driver --> pickup
    driver --> finish
    driver --> noshow
    driver --> rate
    timer --> timeouts
    request --> gateway
    cancel --> gateway
    finish --> gateway
    noshow --> gateway
    settle --> gateway
```

## 5. Core Entities

| Entity | Responsibility |
|---|---|
| `RideService` | Facade for riders, drivers and the dispatch timer; owns quotes, rides, idempotency keys and active rides. |
| `Driver`, `DriverStatus` | A driver, their car and rating; status and ride swapped together by compare-and-set; location changed under the driver's location lock. |
| `Ride`, `RideStatus` | One ride from request to completion: quote, PIN, open offer, drivers passed over, times, GPS distance, receipt; one lock per ride. |
| `Offer` | An open offer to one driver, with its deadline and the promised pickup time. |
| `Geohash`, `DriverIndex` | Geohash encoding, cells and neighbours; a sorted map from geohash to drivers, searched by prefix. |
| `DriverMatcher`, `DriverRanker`, `Candidate` | Exact filters (free, fresh, right car, within the radius) and the ranking strategy. |
| `TravelEstimator`, `GeoPoint` | Distances, road distance and travel time. |
| `FareCard`, `SurgePricing`, `Quote` | Prices per ride type, surge per zone and type, an upfront price valid for 5 minutes. |
| `Rider`, `Vehicle`, `Rating` | Rider with card token and unpaid balance; car category; running average of stars. |
| `PaymentGateway` | Authorise, capture, void, charge, refund, all idempotent; `SimulatedPaymentGateway` for tests and the demo. |
| `RideRequest`, `Receipt`, `Cancellation`, `RideSettings`, `Notifier` | Requests, results, rules and push messages. |

## 6. Class Diagram

```mermaid
classDiagram
    direction LR
    class RideService {
        -Map~String,Ride~ rides
        -Map~String,Quote~ quotes
        -Map~String,String~ activeRideOf
        -Set~String~ matching
        +quote(rider, pickup, dropoff, type) Quote
        +requestRide(RideRequest) Ride
        +acceptOffer(driverId, rideId) Ride
        +declineOffer(driverId, rideId)
        +updateLocation(driverId, point, sentAt) boolean
        +driverArrived(driverId, rideId)
        +startTrip(driverId, rideId, pin)
        +completeTrip(driverId, rideId) Receipt
        +cancelRide(riderId, rideId) Cancellation
        +cancelByDriver(driverId, rideId)
        +reportNoShow(driverId, rideId) Cancellation
        +processTimeouts()
    }
    class DriverMatcher {
        +candidates(pickup, type, radiusKm, excluded, now) List~Candidate~
        +freeDriversIn(zone, type, now) int
    }
    class DriverIndex {
        -NavigableMap~String,Set~ cells
        +update(driverId, point)
        +near(point, radiusKm) Set~String~
        +inCell(prefix) Set~String~
    }
    class DriverRanker {
        <<interface>>
        +rank(candidates) List~Candidate~
    }
    class Driver {
        -AtomicReference~State~ state
        -GeoPoint location
        +reserve(rideId) boolean
        +release(rideId) boolean
        +accept(rideId) boolean
        +startTrip(rideId) boolean
        +finishTrip(rideId) boolean
        +leaveRide(rideId) boolean
    }
    class Ride {
        -RideStatus status
        -Offer offer
        -Set~String~ passedOver
        -ReentrantLock lock
        +pickupPin() String
        +kmDriven() double
    }
    class Quote {
        +fare Money
        +surge double
        +expiresAt Instant
    }
    class FareCard {
        +price(km, time, surge) Money
        +waiting(waited, free) Money
    }
    class SurgePricing {
        +recordRequest(zone, type, at)
        +recentRequests(zone, type, now) int
        +multiplier(demand, freeDrivers) double
    }
    class PaymentGateway {
        <<interface>>
        +authorize(key, card, amount) String
        +capture(authorization, amount)
        +voidAuthorization(authorization)
        +charge(key, card, amount) String
    }
    class Notifier {
        <<interface>>
        +toRider(rider, message)
        +toDriver(driver, message)
    }
    RideService --> DriverMatcher
    RideService --> SurgePricing
    RideService --> FareCard
    RideService --> PaymentGateway
    RideService --> Notifier
    RideService --> Ride
    RideService --> Driver
    DriverMatcher --> DriverIndex
    DriverMatcher --> DriverRanker
    Ride --> Quote
    Ride --> Offer
    Ride --> Driver
    Ride --> Receipt
```

## 7. Sequence Diagram: Request, Retry and One Offer at a Time

```mermaid
sequenceDiagram
    autonumber
    actor R as Rider app
    participant S as RideService
    participant M as DriverMatcher
    participant P as PaymentGateway
    actor A as Ayo (nearest)
    actor B as Bea
    actor C as Cy
    participant T as Dispatch timer
    R->>S: quote(station to old town, Economy)
    S-->>R: 14.61, valid 5 minutes, driver 3 min away
    R->>S: requestRide(key "mira-app-request-1")
    S->>S: claim the key, one active ride per rider
    S->>P: authorize("T1001/authorize", 14.61)
    S->>M: candidates within 3 km: free, fresh, right car, ranked
    M-->>S: Ayo, Bea, Cy
    S->>A: reserve Ayo by compare-and-set, offer for 15 s
    Note over R,S: the app times out and retries with the same key
    R->>S: requestRide(same key)
    S-->>R: T1001 again: no second ride, no second hold
    A->>S: declineOffer
    S->>B: Ayo passed over, offer to Bea
    T->>S: processTimeouts at +15 s
    S->>C: Bea missed it, offer to Cy
    C->>S: acceptOffer
    S-->>R: Cy is on the way, about 5 min away, PIN 4236
```

## 8. Sequence Diagram: Pickup, Trip and Payment

```mermaid
sequenceDiagram
    autonumber
    actor C as Cy (driver app)
    participant S as RideService
    participant Ride as Ride T1001
    participant P as PaymentGateway
    actor R as Rider app
    C->>S: driverArrived
    S->>S: is Cy within 250 m of the pickup?
    S-->>R: Cy has arrived
    C->>S: startTrip(PIN from the rider)
    S->>S: PIN matches (constant-time check): the trip starts, waiting = start minus arrival
    loop every few seconds
        C->>S: updateLocation(point, phone time)
        S->>Ride: track: add the distance unless it is a GPS jump
    end
    C->>S: completeTrip
    S->>S: drop-off = last good GPS point, within 0.5 km of the quoted one?
    S->>S: yes: the upfront price, plus waiting beyond 2 free minutes
    S->>P: capture(hold, up to the held amount)
    S->>P: charge("T1001/extra", the rest) if any
    S-->>C: receipt: driver earns 75% after the booking fee
    S-->>R: Total 14.61
```

## 9. State Machine Diagrams

### Ride

```mermaid
stateDiagram-v2
    [*] --> MATCHING : requested, upfront price held on the card
    MATCHING --> ACCEPTED : a driver accepts the offer
    MATCHING --> CANCELLED : rider cancels (free)
    MATCHING --> UNMATCHED : 3 minutes without a driver, hold released
    ACCEPTED --> ARRIVED : driver within 250 m of the pickup
    ACCEPTED --> MATCHING : driver cancels or goes silent, same price
    ACCEPTED --> CANCELLED : rider cancels (free or fee)
    ARRIVED --> IN_PROGRESS : rider's PIN
    ARRIVED --> MATCHING : driver cancels
    ARRIVED --> CANCELLED : rider cancels (fee unless the driver came late) or no-show after 5 minutes
    IN_PROGRESS --> COMPLETED : charged, receipt
    COMPLETED --> [*]
    CANCELLED --> [*]
    UNMATCHED --> [*]
```

### Driver

```mermaid
stateDiagram-v2
    [*] --> OFFLINE
    OFFLINE --> AVAILABLE : goOnline
    AVAILABLE --> OFFLINE : goOffline, or silent for 30 seconds
    AVAILABLE --> OFFERED : reserved for one ride's offer (compare-and-set)
    OFFERED --> AVAILABLE : declined, missed, or the rider cancelled
    OFFERED --> EN_ROUTE : accepts
    EN_ROUTE --> ON_TRIP : starts the trip with the PIN
    EN_ROUTE --> AVAILABLE : cancelled, no-show, or replaced after going silent
    ON_TRIP --> AVAILABLE : completes the trip
```

Status and ride id are one value swapped by compare-and-set, so every move names the ride it belongs to: a late `release("T1001")` cannot free a driver who is already on ride T1002.

## 10. Activity Diagram: Dispatching a Ride

```mermaid
flowchart TD
    start([Request, decline, missed offer, driver cancelled, or timer tick]) --> open{Ride MATCHING with no open offer?}
    open -- no --> stop([Nothing to do])
    open -- yes --> deadline{Past the 3-minute matching deadline?}
    deadline -- yes --> close[UNMATCHED: void the card hold, tell the rider] --> stop
    deadline -- no --> radius[Next search radius: 3 km, then 6 km]
    radius --> cells[Geohash cell around the pickup plus its 8 neighbours]
    cells --> filter[Keep drivers who are free, heard from in 30 s, with a suitable car, not passed over, within the radius]
    filter --> rank[Rank by time to the pickup, then rating, then id]
    rank --> next{Next candidate?}
    next -- yes --> reserve{Compare-and-set AVAILABLE to OFFERED for this ride}
    reserve -- won --> offer([Send the offer, 15 seconds to answer])
    reserve -- lost to another ride --> next
    next -- no --> more{Wider radius left?}
    more -- yes --> radius
    more -- no --> wait([Keep waiting: the next tick tries again])
```

## 11. Geo Index, Prices and Money in Detail

### Finding nearby drivers: geohash cells

A geohash interleaves longitude and latitude bits and writes them in base 32. Each extra character is a smaller cell inside the previous one, so a cell is a prefix:

| Precision | Cell at the equator (width x height) | At Madrid's latitude (40°) | Used for |
|---|---|---|---|
| 4 | 39 km x 19.5 km | 30 km x 19.5 km | Searching within 6 km |
| 5 | 4.9 km x 4.9 km | 3.7 km x 4.9 km | Searching within 3 km; surge zones |
| 6 | 1.2 km x 0.6 km | 0.9 km x 0.6 km | |
| 7 | 153 m x 153 m | 116 m x 153 m | Where each driver is stored |

- **The index** is a sorted map from each driver's precision-7 geohash to the drivers in that cell (`ConcurrentSkipListMap`). Any coarser cell is a prefix, so "drivers in cell `ezjmg`" is the range scan `subMap("ezjmg", "ezjmg~")`. A B-tree index on a geohash column answers the same query the same way in a database.
- **The edge problem.** Two points a metre apart on either side of a cell edge can share no prefix at all: `s00000` and `7zzzzz` touch where the equator meets the prime meridian. So a search never looks at one cell. It takes the cell around the pickup plus its 8 neighbours, at the finest precision whose cells are at least as tall and as wide as the radius. Every point within the radius of the pickup is then inside those 9 cells.
- **Exact filtering.** The 9 cells cover more than the circle, so each driver found is checked exactly: great-circle distance within the radius, free, heard from in the last 30 seconds, a car that serves the ride type, and not already passed over by this ride.
- **Moving drivers.** A ping that crosses into a new cell adds the driver to the new cell before removing them from the old one. A search running at that moment may see the driver twice (results are a set) but never misses them.
- **Ranking.** Candidates are ordered by time to the pickup, not distance (a river or a one-way system makes them differ), then by rating, then by id so the order is stable. `TravelEstimator` stands in for a routing service: straight-line distance times a road factor, at an average city speed.

### Prices

```
price = max(minimum, (base + per km x km + per minute x minutes) x surge) + booking fee
```

Economy for 6 km and 12 minutes: 2.00 + 6.00 + 2.40 = 10.40, plus the 1.00 booking fee = **11.40**. At 2.0x surge: 10.40 x 2 = 20.80 + 1.00 = **21.80**. The booking fee is never surged and is not shared with the driver.

**Surge** is measured per zone (a precision-5 cell) and ride type: requests in the last 10 minutes divided by the free drivers in the zone now (at least 1). The highest step reached sets the multiplier. In the test, 4 Economy requests with no free driver give 4 per driver, so 2.0x, while XL in the same zone and Economy in the next zone stay at 1.0x.

**A quote** fixes the price, including its surge, for 5 minutes. It belongs to one rider and is used once.

### Trip distance and the final price

- **Odometer.** While the trip is on, each accepted ping adds the distance from the previous good point. A segment that implies more than 150 km/h is a GPS jump: it is skipped and the last good point is kept, so the next real ping measures from there.
- **Drop-off.** The trip ends at the last good point, so a jump just before the driver presses "complete" does not move the drop-off.
- **Same drop-off** (within 0.5 km of the quoted one): the upfront price, whatever the route or traffic.
- **Different drop-off**: priced again from the odometer distance and the real trip time, at the quote's surge. If the odometer is shorter than the straight line (the GPS dropped out), the route estimate is used instead.
- **Waiting**: each whole minute between arrival and start beyond 2 free minutes, at the per-minute rate (not surged).

| Economy trip quoted at 11.40 for 6 km | Distance and time | Fare | On the card |
|---|---|---|---|
| Ends at the quoted drop-off; a 20 km GPS jump at the very end | 6 km, 6.5 min | 11.40 | 11.40 captured |
| Rider kept the driver waiting 5.5 minutes | 6 km | 11.40 + 0.60 waiting | 11.40 captured, 0.60 charged |
| Goes 2 km further, with a GPS jump on the way | 8 km, 8.5 min | 12.70 | 11.40 captured, 1.30 charged |
| Ends after 3 km | 3 km, 3 min | 6.60 | 6.60 captured, 4.80 released |
| Goes 2 km further and the card declines the extra | 8 km, 8 min | 12.60 | 11.40 captured, 1.20 owed |

### Money flow

The upfront price is held on the card when the ride is requested, so a ride never starts without a way to pay for it.

- **End of the trip.** Up to the held amount is captured (the rest of the hold is released). Anything above it is charged separately with the key `T1001/extra`. A declined extra becomes a balance the rider must pay before the next request; `settleBalance` charges it with a fresh key per settlement.
- **Cancellation or no-show.** The fee is captured from the hold and the rest released; a free cancellation voids the hold.
- **No driver found.** The hold is voided.
- **Driver cancels.** The hold stays, for the next driver at the same price.
- **Driver earnings** are (total - booking fee) x 75%; the platform keeps the rest. The driver is paid on the total even when part of it is unpaid, so the platform, not the driver, carries the rider's credit risk.

The demo ends with a reconciliation: money taken from all cards equals the receipts, fees and settled balances, and no card hold is left open.

```
T1022 with Bea, Economy, 11.10 km in 11 min
  Fare (new drop-off, metered)    18.96
  Total                           18.96
  Unpaid (card declined)           4.35
  Driver earns                    13.10 | platform 5.86
```

## 12. Data Flow Diagram: Locations, Prices and Money

```mermaid
flowchart LR
    phone(["Driver phone"]) -- "ping: point, phone time" --> accept["Accept ping: newer than the last, not from the future"]
    accept -- "point, time heard by the server" --> drivers[("Driver state and location")]
    accept -- "precision-7 cell" --> index[("Geohash index")]
    accept -- "point, while on a trip" --> odometer["Odometer: skip jumps over 150 km/h"]
    odometer -- "km driven, last good point" --> rides[("Rides")]
    riderapp(["Rider app"]) -- "pickup, drop-off, ride type" --> quote["Quote"]
    index -- "free drivers in the zone" --> quote
    demand[("Requests per zone and type, last 10 min")] -- "recent requests" --> quote
    quote -- "price with surge, valid 5 min" --> quotes[("Quotes")]
    riderapp -- "request: key, quote id" --> request["Request"]
    quotes -- "price, used once" --> request
    balances[("Unpaid balances")] -- "must be zero" --> request
    request -- "zone, type, time" --> demand
    request -- "hold the upfront price" --> gateway(["Payment gateway"])
    request -- "new ride" --> rides
    index -- "drivers in the 9 cells" --> dispatch["Dispatch"]
    drivers -- "free, fresh, right car" --> dispatch
    dispatch -- "offer, driver reserved by compare-and-set" --> drivers
    dispatch -- "open offer, passed over" --> rides
    rides -- "km, drop-off, times, quote" --> complete["Complete the trip"]
    complete -- "capture up to the hold, charge the extra" --> gateway
    complete -- "declined extra" --> balances
    complete -- "receipt, driver share, platform fee" --> rides
```

## 13. Design Patterns, Principles and Best Practices

### Design patterns

| Pattern | Where | Why it fits here |
|---|---|---|
| **Facade** | `RideService` | Rider apps, driver apps and the dispatch timer see one small API; the index, matcher, pricing and payments stay hidden. |
| **State machine** | `RideStatus.canMoveTo`; `Driver` moves (`reserve`, `accept`, `startTrip`, ...) | Every move is checked in one place: "start a trip nobody accepted" or "offer a ride to a driver on a trip" cannot happen. |
| **Optimistic concurrency (compare-and-set)** | `Driver.state`, an `AtomicReference` of (status, ride id) | Many rides reach for the same few drivers; a lock-free swap means exactly one wins and the others move to the next candidate without waiting. |
| **Reservation (hold, then confirm)** | A driver `OFFERED` to one ride; a card authorised, then captured | Holding the scarce thing while the slow step happens (a driver deciding, a trip being driven) prevents double booking and unpaid rides. |
| **Strategy** | `DriverRanker`, `TravelEstimator`, `PaymentGateway`, `Notifier` | Ranking rules, routing, payment providers and push channels change without touching dispatch. |
| **Spatial index** | `Geohash`, `DriverIndex` | "Who is near this point" without scanning every driver; the same idea as a geohash column with a B-tree index. |
| **Idempotent receiver** | `RideService.once` keyed by the client's request key; payment keys `T1001/authorize`, `T1001/extra`; driver actions that already happened return the first result | Phones retry over bad networks; retries must not create rides, holds or charges. |
| **Timeouts: lazy check plus sweeper** | Offers, quotes, matching deadlines, silent drivers | An offer is refused the moment it is late, even if the timer has not run yet; the timer cleans up everything nobody touched. |
| **Value objects** | `Money`, `GeoPoint`, `Quote`, `Offer`, `Candidate`, `Receipt`, `Cancellation`, `RideRequest` | Immutable, safe to share across threads, easy to assert on. |
| **Observer (notifications)** | `Notifier` | Ride logic does not know whether messages go by push, text or a test recorder. |

### Principles

| Principle | How it shows up | Why |
|---|---|---|
| **Single responsibility** | The index finds cells; the matcher filters; the ranker orders; the fare card prices; surge measures demand; the ride records one trip; the facade coordinates. | Each part is tested alone (14 component tests) and together (34 service tests). |
| **Open/closed** | A new ranking rule, ride type with its fare card, or surge curve needs no change to dispatch. | The parts that change most often are plugged in. |
| **Dependency inversion** | Clock, random source, payment gateway, notifier and travel estimator are injected. | Offer timeouts, deadlines, PINs, declines and races are deterministic in tests. |
| **Tell, don't ask** | `driver.reserve(rideId)` either succeeds atomically or not; nobody checks "available?" and then sets "offered". | No check-then-act races. |
| **Make illegal states unrepresentable** | Driver status and ride id are one value, so "offered for no ride" or "freed by the wrong ride" cannot exist; ride mutators refuse to run without the ride's lock. | Mistakes fail fast at their source. |
| **Fail safe for the rider** | A declined card starts nothing; a quoted price is honoured; a driver cancelling keeps the rider's price; a late driver makes cancelling free. | The rider never pays for the platform's or the driver's problems. |
| **Least privilege** | Only the ride's driver can arrive, start, complete or cancel it; only its rider can cancel or rate it. | One driver's app cannot act on another driver's ride. |

### Best practices

| Practice | Where | Why |
|---|---|---|
| Money in exact cents, half-up rounding | `Money` | Receipts split to the cent; reconciliation matches. |
| Two clocks: the phone's orders pings, the server's decides freshness | `updateLocation`, `Driver.isFresh` | A wrong phone clock can neither revive a dead driver nor reorder another phone's pings. |
| One idempotency key per action, derived from the ride | `T1001/authorize`, `T1001/extra`, settlement keys | Safe retries; the gateway refuses a key reused for a different amount. |
| Constant-time PIN check; a secure random source in production | `MessageDigest.isEqual`, `RandomGenerator` | PINs cannot be guessed by timing; production uses `SecureRandom`. |
| Timers as repeatable sweeps | `processTimeouts` | Running it twice, late or concurrently with user actions is harmless. |
| All business rules in one settings record | `RideSettings` | Timeouts, radii and fees are visible in one place and changed per city. |
| Deterministic, adversarial tests | `MutableClock`, seeded `Random`, latch-started virtual threads, a random stress test | Races, timeouts and retries are shown, not assumed. |

## 14. Concurrency and Thread Safety

| Shared state | Protection | Guarantee (and test) |
|---|---|---|
| A driver's status and ride | `AtomicReference<State>` compare-and-set on the value (status, ride id) | Of 50 rides reaching for one driver exactly one reserves them; 20 riders and 5 drivers at once get 5 offers to 5 different drivers, and simultaneous accepts never double-book. |
| A ride's status, offer, driver, times and passed-over set | `ReentrantLock` per ride; mutators check it is held | An accept racing the offer timeout moves the offer on exactly once, 20 times out of 20; an accept racing the rider's cancel always ends cancelled, with the driver free and the hold released. |
| A driver's location, ping order and the trip odometer | The driver's location lock (`whileLocating`); the index update happens inside it | Late, repeated and future-stamped pings change nothing; going offline and a ping never interleave. |
| Geohash index | `ConcurrentSkipListMap` of concurrent sets; new cell added before the old is left | Searches run without locks and never miss a moving driver. |
| One active ride per rider | `ConcurrentHashMap.putIfAbsent(riderId, rideId)` | Two different requests sent at once by one rider: exactly one ride, 20 times out of 20. |
| Duplicate requests | `putIfAbsent` of a claim holding a `CompletableFuture` per key | Ten simultaneous retries get one ride, one hold and one offer. |
| Unpaid balance | The rider's monitor | A balance is charged once, then cleared. |
| Surge request windows | A monitor per zone and type | Counts and expiry never interleave. |

**Lock order.** A ride's lock may be followed by driver compare-and-sets (no lock) and by the rider's monitor. A driver's location lock is never held together with a ride's lock: the odometer update inside a ping takes no ride lock. With no cycle there is no deadlock. Payment calls happen under the ride's lock; this serialises the accept, the timeout and the cancel of that one ride and blocks nothing else.

**What the stress test checks.** Eight threads do 300 random requests, accepts, declines, driver cancellations, rider cancellations and timer runs each. Afterwards every `OFFERED` driver is the open offer of the ride they name, every `EN_ROUTE` driver is that ride's driver, every hold is open exactly when its ride is active, and no rider has two active rides.

## 15. Edge Cases and Cross-Questions

| # | Interviewer asks | Answer | Test |
|---|---|---|---|
| 1 | A driver 30 m away, across a cell edge? | Found: the search covers the cell's 8 neighbours. | `neighboursCoverCellEdges`, `driverIndexFindsAndFollowsDrivers` |
| 2 | How big is the area searched? | The finest precision whose cells are at least the radius, so 9 cells always cover it. | `precisionGrowsCoarserForWiderSearches` |
| 3 | Nearest by distance or by time? | By time to the pickup, then rating, then id. | `rankingPrefersTheQuickestPickupThenRating`, `requestingHoldsTheUpfrontPriceAndOffersTheNearestDriver` |
| 4 | Which cars serve which ride types? | XL also takes Economy; Premium and Economy only their own. | `vehiclesServeTheirTypes`, `onlySuitableFreshDriversAreOffered` |
| 5 | What does the price screen show? | Per ride type: price, distance, time, and how soon the nearest suitable driver can come (or none). | `quotesListEveryRideTypeWithPickupTimes` |
| 6 | A quote used late, twice, or by someone else? Pickup equals drop-off? | Refused. | `aQuoteLocksThePriceForFiveMinutes` |
| 7 | The app retries the request (10 at once)? | One ride, one hold, one offer; the key reused for another quote is refused. | `retriedRequestsAreIdempotent` |
| 8 | Two different requests from one rider at once? | One ride; the other is told a ride is in progress. | `aRiderHasOneRideAtATime` |
| 9 | Card declined at request? | No search, no hold, no offer; the same request works with another card. | `aDeclinedCardStartsNoSearch` |
| 10 | Driver declines, or declines twice? | The next driver is asked; a second decline does nothing; declined drivers are not asked again. | `offersGoToOneDriverAtATimeInOrderOfPickupTime` |
| 11 | Driver does not answer? | 15 seconds, then the next driver; a late accept is refused even before the timer runs. | `unansweredOffersExpireAndMoveOn` |
| 12 | Nobody within 3 km? | The search widens to 6 km; drivers further away are never asked. | `theSearchWidensWhenNobodyIsClose` |
| 13 | The closest driver's phone has been silent for 31 seconds? | Skipped. | `onlySuitableFreshDriversAreOffered` |
| 14 | No driver free at all? | The ride waits and is retried every tick; after 3 minutes it closes and the hold is voided. | `ridesWaitForDriversUntilTheMatchingDeadline` |
| 15 | Two rides want the only driver? | One holds the offer; the other gets the driver only after it ends. | `aDriverIsNeverOfferedTwoRidesAtOnce` |
| 16 | 20 riders and 5 drivers at once? | 5 offers to 5 different drivers; simultaneous accepts never double-book. | `manyRidersFewDriversNeverShareADriver` |
| 17 | 50 rides grab one driver? | Exactly one reserves them. | `driversChangeStateByCompareAndSet` |
| 18 | Accept at the instant the offer lapses? | One outcome; the offer moves on exactly once. | `acceptingRacesTheOfferTimeout` |
| 19 | Accept while the rider cancels? | Always cancelled, free, driver free, hold released. | `acceptingRacesTheRiderCancelling` |
| 20 | Arrival marked from 500 m away, or on someone else's ride? | Refused. | `arrivalNeedsTheDriverAtThePickup` |
| 21 | The wrong rider gets in? | The trip starts only after arrival and with the ride's PIN. | `theTripStartsOnlyWithTheRidersPin` |
| 22 | Trip ends where quoted, with a GPS jump at the end? | Exactly the upfront price; 75% after the booking fee to the driver. | `completingChargesTheUpfrontPriceAndSplitsIt` |
| 23 | Rider keeps the driver waiting? | Per minute after 2 free minutes, charged beyond the hold. | `waitingTimeIsChargedAfterTwoFreeMinutes` |
| 24 | Rider goes further than quoted; the GPS jumps 20 km? | Priced again from the GPS distance at the quoted surge; the jump is ignored; the extra is charged separately. | `aLongerTripIsRepricedFromTheGpsDistance` |
| 25 | Rider gets out early? | Metered price; only that part of the hold is captured. | `endingEarlyCostsLessAndReleasesTheRestOfTheHold` |
| 26 | The card declines the extra? | The rider owes it and must pay before the next ride; paying twice charges once. | `aDeclinedExtraChargeBecomesABalanceToSettle` |
| 27 | When does cancelling cost a fee? | Free while matching and for 2 minutes after acceptance; fee later and after arrival; cancelling twice charges once. | `riderCancellationsAreFreeAtFirstThenCostAFee` |
| 28 | The driver is very late? | Cancelling becomes free. | `cancellationIsFreeWhenTheDriverIsLate` |
| 29 | The rider never comes out? | After 5 minutes the driver reports a no-show; the rider pays the fee. | `driversCanReportANoShowAfterWaiting` |
| 30 | The driver cancels? | The rider keeps the price and the hold; the next driver is asked; the cancelling driver is not asked again. | `aDriverCancellingFindsTheRiderAnotherDriver` |
| 31 | The driver's phone dies on the way? | After 2 minutes of silence the ride goes to another driver at the same price. | `aDriverWhoGoesSilentOnTheWayIsReplaced` |
| 32 | The driver app repeats accept, arrive, start or complete? | The first result is returned; nothing is charged twice. | `driverRetriesAreIdempotent` |
| 33 | Surge during a concert? | Per zone and ride type, from requests per free driver; a quote already given keeps its price. | `surgeRisesWithDemandInTheZoneAndIsLockedInTheQuote`, `surgeFollowsDemandOverSupply` |
| 34 | Late, repeated or future-stamped pings? | Ignored; a free driver silent for 30 seconds goes offline. | `outOfOrderAndStalePingsAreIgnored` |
| 35 | Driver goes offline mid-ride? | Refused until the offer is answered and the ride is over. | `driversCannotGoOfflineMidRide` |
| 36 | Rating before the end, twice, 6 stars, someone else's ride? | Refused. | `ratingsAreOncePerRideAndOnlyAfterIt`, `ratingsAverage` |
| 37 | Another driver or rider acts on the ride? | "This is not your ride". | `onlyTheRidesDriverCanActOnIt` |
| 38 | Everything at once, at random? | Drivers and rides always agree; holds match ride status; one active ride per rider. | `driversAndRidesAgreeUnderConcurrency` |
| 39 | A payment call retried? | Same key, same result; capture never exceeds the hold. | `paymentsAreIdempotent` |
| 40 | Rounding in fares and shares? | Exact cents, half up. | `moneyIsExact`, `faresAddUpFromTheFareCard` |

## 16. Scaling to Production

**Locations**
- Drivers ping every few seconds: a million online drivers is around 250,000 pings a second. Pings go through a stream partitioned by driver id, which keeps each phone's order, into an in-memory index per region. Redis GEO is the same idea as here: geohashes stored in a sorted set. Only the latest position is needed for dispatch; the trail goes to cheap storage for trip distance and disputes.
- Drivers far from any demand can ping less often; drivers with an offer or a rider ping more often.

**Dispatch**
- One dispatcher per region shard owns that region's drivers, so reservations stay local. A search near a shard edge also asks the neighbouring shard.
- Across machines the driver compare-and-set becomes a conditional write: `UPDATE drivers SET status = 'OFFERED', ride_id = ? WHERE id = ? AND status = 'AVAILABLE'`, or a Redis `SET NX` with an expiry equal to the offer timeout, so a crashed dispatcher cannot hold a driver forever.
- Timers become a delay queue or a timer wheel per shard (offer deadlines, matching deadlines), and silent drivers a sorted set by last-heard time, instead of a scan every second.
- In dense areas, batch matching every second or two (see the Q&A) replaces greedy one-ride-at-a-time dispatch.

**Storage**
- `rides(id, rider_id, driver_id, status, quote, pin_hash, times, version)`, changed by conditional updates such as `UPDATE rides SET status = 'ACCEPTED', driver_id = ? WHERE id = ? AND status = 'MATCHING'`, which is the same rule as the state machine here. An append-only event log per ride supports audits and disputes.
- Quotes and idempotency keys in Redis with an expiry (5 minutes, and a day for keys).
- Notifications, receipts and driver payouts go through an outbox written in the ride's transaction, so nothing is sent for a change that rolled back.

**Pricing and payments**
- Surge is computed by a streaming job per zone every minute or so, smoothed over time and across neighbouring zones, and capped. Zones are H3 hexagons, which have equal neighbours and no price cliff along long straight edges.
- ETAs come from a routing engine with live traffic, cached per pair of cells.
- Holds, captures and extras go to the payment provider with idempotency keys. Declined balances go to a collections queue. Driver payouts come from a double-entry ledger: rider to platform, platform to driver.

## 17. Design Decisions and Trade-offs

No design is best in every setting. Each row records what this solution chose, what else was considered, why the choice fits these requirements, and what it costs or when the alternative wins.

### Finding and choosing drivers

| Decision | Chosen | Alternatives | Why | Cost / when the alternative wins |
|---|---|---|---|---|
| Spatial index | Geohash strings in a sorted map | Quadtree; H3 hexagons; S2 cells; PostGIS R-tree | A prefix is a range scan in any sorted store (B-tree, skip list, Redis sorted set); zones and searches use one idea | Rectangles shrink with latitude and each level is 32 times smaller, so a 6 km search scans nine 30 x 20 km cells. H3 gives even rings of hexagons, S2 tight coverings, a quadtree adapts to density |
| Search shape | Cell plus 8 neighbours at the precision for the radius | Fine cells and k rings of neighbours; an exact radius query | Always correct (no edge misses) with 9 range scans | Over-fetches at coarse levels; dense cities want fine cells with more rings |
| Ranking | Time to pickup, then rating, then id | Distance only; a weighted score with acceptance rate and driver idle time; a learned model | What the rider feels; deterministic and testable | Ignores fairness to drivers who have waited longest; real systems weigh several signals |
| Offers | One driver at a time, 15 seconds each | Broadcast to several, first accept wins; batch assignment | A driver sees one offer at a time and an accept always succeeds; no "ride already taken" | Slow when drivers decline (up to 15 s each); broadcasting is faster, batching is better in dense areas |
| Driver while offered | Reserved for that ride (`OFFERED`) | Several offers per driver | No double booking at accept time | A driver who ignores offers holds up one ride for 15 s at a time |
| Nobody free | 3 km, then 6 km; retried every tick until a 3-minute deadline | One big radius; ask the rider whether to wait | Close drivers first; far ones only when needed | A 9-minute pickup can be worse than none; apps let the rider choose |
| Drivers who declined | Not asked again for that ride | Ask again after everyone else | Respects the decline and avoids loops | In a small market a driver who declined might accept a minute later |
| Silent drivers | Offline after 30 s when free; replaced after 2 min on the way | Keep them and ask "are you there?" | Riders are not sent to drivers who have gone | Tunnels and dead zones can cause a false replacement |

### Prices

| Decision | Chosen | Alternatives | Why | Cost / when the alternative wins |
|---|---|---|---|---|
| Price model | Upfront price, metered only for a different drop-off | Metered always | The rider knows the price; detours do not cost the rider | The platform carries traffic risk and needs good ETAs |
| Price lock | Quote valid 5 minutes, for one rider, used once | Price again at request | The price seen is the price paid | A rise in surge during those minutes is lost |
| Surge | Requests in 10 minutes per free driver now, in steps, per zone and ride type | A smooth curve; forecasts; smoothing across zones | Simple, explainable, testable | Can flap at a step boundary and jump at zone edges; production smooths in time and space |
| When to price again | Drop-off more than 0.5 km from the quoted one | Any change; detecting route changes | GPS noise at the end does not change the price | A rider can ride 0.4 km further for free |
| Booking fee | Never surged, not shared with the driver | Surge the whole fare | Covers fixed costs; predictable | Less driver income at peak than a fully surged fare |

### Trips and money

| Decision | Chosen | Alternatives | Why | Cost / when the alternative wins |
|---|---|---|---|---|
| Card | Hold the upfront price at request, capture at the end | Charge at the end; prepay | No ride starts unpayable; nothing taken if no driver is found | A hold ties up the rider's credit; extras above it can decline |
| Extra above the hold | Separate charge; a decline becomes a balance that blocks the next request | Incremental authorisation; stop the trip | Simple, and the rider still gets home | The platform carries the debt until it is paid |
| Driver pay | Share of the total, including any unpaid part | Share of what was collected | Drivers are not punished for a rider's card | The platform absorbs bad debt |
| Trip distance | Odometer from pings, skipping jumps over 150 km/h | Map matching to roads; the routing engine's distance | Simple and robust to single bad fixes | Straight lines between sparse pings cut corners; map matching is more accurate |
| Cancellation fees | Free while matching, for 2 min after acceptance, and when the driver is 5 min late; otherwise a fee | Always a fee; never a fee | Riders can fix mistakes; drivers are paid for wasted trips | Edge cases can be gamed; real policies also weigh distance driven |
| Safety | Arrival within 250 m, 4-digit PIN to start | No check; QR code | Stops wrong-car pickups at almost no cost | One more step at every pickup |

### Concurrency and reliability

| Decision | Chosen | Alternatives | Why | Cost / when the alternative wins |
|---|---|---|---|---|
| Driver state | Compare-and-set on (status, ride id) | A lock per driver; one dispatcher lock | Hottest object, no locks; a late release by an old ride cannot free a driver on a new one | A small object allocated per change |
| Ride state | One lock per ride | Compare-and-set on the ride; an actor per ride | Several fields change together and the gateway is called | A slow gateway delays other actions on that one ride |
| Timers | A repeatable sweep every second, plus lazy checks when touched | A scheduled task per offer; a delay queue | Simple, safe to run twice, testable with a fake clock | Scans all matching rides and drivers each tick; a timer wheel scales better |
| Idempotency | Client keys with single-flight futures; payment keys per action; driver actions by state | Deduplicate by rider and time | Exact; simultaneous duplicates wait for the first | Keys are kept forever here; production expires them |

## 18. Interview Q&A

Follow-up questions an interviewer typically asks once the design is on the board. Try answering before reading the answer.

### Finding and choosing drivers

#### Q1. How do you find drivers near a rider without scanning all of them?

Every driver is stored under the geohash of their position (precision 7, about 150 m) in a sorted map. A bigger cell is a prefix, so all drivers in it are one range scan. For a pickup and a radius, take the finest precision whose cells are at least as big as the radius, then the pickup's cell and its 8 neighbours, and collect the drivers in those 9 ranges. Then filter exactly (distance, free, fresh, right car) and rank. The work depends on the drivers nearby, not on the size of the fleet. In a database the same search is a B-tree range scan on a geohash column; Redis GEO does it with a sorted set.

#### Q2. What is the geohash edge problem, and how do you handle it?

Geohash cells follow a Z-shaped curve, so two points a metre apart on either side of a cell edge can have completely different geohashes: `s00000` and `7zzzzz` touch where the equator meets the prime meridian but share no prefix. Searching only the pickup's cell would miss a driver 30 m away. So a search always includes the 8 neighbouring cells, at a precision where a cell is at least as big as the radius; `neighboursCoverCellEdges` checks points across such an edge.

#### Q3. Geohash, quadtree, H3 or S2: which would you use?

Geohash here: a plain string that any sorted store can index, easy to explain, and one idea for both searches and surge zones. Its weaknesses are rectangles that narrow towards the poles, neighbours at unequal distances, and levels 32 times apart, so a radius between two levels over-fetches (a 6 km search here scans nine 30 x 20 km cells). H3 was built for ride-hailing: hexagons have six equidistant neighbours, rings of cells approximate circles, and each level is 7 times smaller. S2 covers any region tightly with cells of mixed levels along a Hilbert curve. A quadtree adapts to density (small cells downtown) but is a tree to rebalance under constant moves. At scale I would choose H3 for dispatch and surge zones.

#### Q4. Why offer a ride to one driver at a time instead of several?

With a broadcast, the first driver to tap wins and the rest see "ride taken": it wastes their attention, teaches blind tapping, and a driver could hold several offers at once. Here an offer reserves the driver for that ride, so a driver sees one offer at a time and an accept always succeeds. The cost is speed when drivers decline: each miss can take 15 seconds. Short timeouts, ranking by likelihood to accept, and batch matching in busy areas reduce that.

#### Q5. Why rank drivers by time to the pickup rather than distance?

The rider waits for time, and in a city time and distance disagree: a driver 500 m away across a river may be 10 minutes away by road. `TravelEstimator` approximates the road trip here; production asks a routing engine with live traffic and caches the answers by pairs of cells. Ties go to the better rating and then the lower id, so the order is deterministic.

#### Q6. What happens when no driver is free nearby?

The search tries 3 km, then 6 km. If nobody is free the ride stays `MATCHING` with no offer, and every timer tick tries again, since drivers come free all the time. After 3 minutes the ride closes as `UNMATCHED`, the card hold is voided and the rider is told they were not charged. Meanwhile surge rises in that zone, which draws drivers in and cools demand.

### Concurrency

#### Q7. Two rides want the same driver at the same moment. What happens?

Both dispatches find the driver and call `driver.reserve(rideId)`, a compare-and-set from (`AVAILABLE`, no ride) to (`OFFERED`, that ride). Exactly one swap succeeds. The other ride gets false and moves on to its next candidate in the same loop, without waiting. In the tests, 50 rides reaching for one driver produce exactly one reservation, and 20 riders with 5 drivers get 5 offers to 5 different drivers.

#### Q8. A driver accepts exactly when the offer expires. Who wins?

Both the accept and the timer take the ride's lock, so one runs after the other. If the timer runs first, it ends the offer, frees the driver and offers the ride to the next driver; the accept then finds no offer for this driver ("This ride is no longer available"). If the accept runs first, it sees the deadline has passed, ends the offer and moves on itself ("This offer has expired"). Either way the offer moves on exactly once; the test releases both at the same instant 20 times. Because accept checks the deadline itself, a late accept is refused even if the timer has not run yet.

#### Q9. The rider cancels just as the driver accepts. What happens?

The ride's lock orders them. Cancel first: the offer is withdrawn, the driver freed, the hold voided, and the accept fails with "The rider cancelled this ride". Accept first: the driver is assigned, and the cancel that follows falls in the 2-minute free window, so it is free and the driver is freed. Both orders end with a cancelled ride, a free driver, no fee and no hold.

#### Q10. Why compare-and-set for drivers but a lock for rides?

A driver's state is one small value (status and ride id) that many rides compete for: compare-and-set lets exactly one win, and the losers move on at once. Keeping the ride id in the value makes every move specific, so a late `release("T1001")` cannot free a driver who is now on T1002. A ride changes several things together (status, offer, driver, times, the passed-over set) and calls the payment gateway, so it needs a lock; contention is tiny because only its rider, its driver and the timer touch it. Ride lock outside, driver swap inside, and no lock taken while holding a driver: no deadlock.

#### Q11. How do you stop a retried request from booking two rides or charging twice?

The app sends an idempotency key with each request. The first call stores a claim (the request plus a `CompletableFuture`) with `putIfAbsent`; duplicates arriving meanwhile find the claim and wait for its result, so ten retries at once get one ride, one hold and one offer. The same key with a different quote is refused. Refusals are not remembered, so a request refused for a declined card can be retried once the card is changed. Payment calls carry keys derived from the ride (`T1001/authorize`, `T1001/extra`), and driver actions are idempotent by state: completing a completed ride returns the same receipt.

### Locations

#### Q12. Pings arrive late, out of order or with a wrong clock. How do you cope?

Each ping carries the phone's timestamp and is applied only if it is newer than the last one from that phone, so a late packet cannot move a driver backwards. Freshness uses the server's clock, the time the ping was heard, so a phone clock running an hour fast cannot keep a dead driver alive. Pings stamped more than 10 seconds in the server's future are ignored, otherwise one bad timestamp would block every later ping. A free driver not heard from for 30 seconds gets no offers and is taken offline.

#### Q13. A driver's phone dies on the way to the pickup. Then what?

If the server hears nothing from a driver on the way for 2 minutes, the timer puts the ride back to `MATCHING` with the same price and hold, tells the rider, and offers it to the next driver; the silent driver is passed over and goes offline. Two minutes is a trade-off: tunnels and dead zones cause short gaps, and replacing too eagerly would throw away good matches.

#### Q14. How do you measure the trip distance when the GPS jumps?

Add up the distances between consecutive accepted pings during the trip. A segment that implies more than 150 km/h is a jump (reflections between tall buildings, a bad fix): skip it and keep the last good point, so the next real ping measures from there and the jump adds nothing. The trip ends at the last good point. If the total comes out shorter than the straight line, the GPS was lost for a while, so use the route estimate. Production also snaps the trace to roads (map matching).

### Prices

#### Q15. How does surge pricing work here?

Per zone (a precision-5 geohash cell) and ride type: requests in the last 10 minutes divided by the free drivers in the zone now. The highest step reached sets the multiplier: 1.5 requests per driver gives 1.3x, 2 gives 1.6x, 3 or more gives 2.0x. Ride types are separate because XL supply is not Economy supply. The multiplier applies to the trip part of the fare, never to the booking fee. Production smooths it over time and across neighbouring zones so the price does not jump at a zone edge.

#### Q16. Surge goes up while the rider is deciding. Which price do they pay?

The one in their quote. A quote stores the price and the surge it included and is valid for 5 minutes; a request within that time is charged exactly that price. In the concert test, an early quote at 1.0x is honoured while new fans are quoted 2.0x. If the trip is priced again for a different drop-off, the quote's surge is used, not the current one.

#### Q17. When can the final price differ from the upfront price?

Three cases: the trip ends more than 0.5 km from the quoted drop-off and is priced again from distance and time; the rider kept the driver waiting beyond 2 free minutes; or a cancellation or no-show fee replaces the trip. Traffic and detours never change an upfront price: the platform carries that risk.

### Payments, cancellations and safety

#### Q18. Why hold the card at request instead of charging at the end?

A hold proves the card works before a driver sets off, and reserves the money without taking it. At the end, up to the held amount is captured and the rest released; a cancellation captures only the fee; if no driver is found, the hold is voided and the rider pays nothing. Charging only at the end would mean finding out the card is dead after the trip.

#### Q19. The card declines the extra after a longer trip. Now what?

The upfront part was already captured from the hold. The extra is a separate charge; when it declines, the receipt shows it as unpaid, the rider owes it, and the next request is refused until `settleBalance` charges it on an updated card. The driver is still paid on the full total; the platform carries the debt. Where card networks support it, raising the hold during the trip (incremental authorisation) avoids most of these cases.

#### Q20. How are cancellation fees decided, and why these rules?

Free while looking for a driver, since nobody's time was wasted. Free for 2 minutes after a driver accepts, so riders can fix a mistake. Free whenever the driver is more than 5 minutes later than the pickup time promised in the offer. Otherwise, and after the driver has arrived, the ride type's cancellation fee (never more than the upfront price) is captured from the hold. A driver who waited 5 minutes at the pickup can report a no-show for the same fee. When the driver cancels, the rider pays nothing, keeps the price, and the driver's cancellation is counted.

#### Q21. How do you make sure the rider gets into the right car?

The driver can mark arrival only within 250 m of the pickup, and the trip starts only when the rider gives the driver the ride's 4-digit PIN. The PIN is compared in constant time, and production generates it with `SecureRandom`. The rider's "on the way" message also names the driver, the car and the plate.

### Scale and extensions

#### Q22. How does this scale to millions of drivers?

Split by geography. Pings go through a stream partitioned by driver id into an in-memory index per region; dispatch needs only the latest position. One dispatcher per region shard owns its drivers, so reservations stay local, and searches near a shard edge also ask the neighbour. Across machines, the driver compare-and-set becomes a conditional write with an expiry, ride changes become conditional updates on the status, timers move to a delay queue, and notifications go through an outbox.

#### Q23. Would you match greedily or in batches?

This design is greedy: each ride takes the best free driver when it is dispatched. In busy areas that can be poor overall: ride A takes the only good driver for ride B when A had other options. Batch matching gathers requests and free drivers in an area for a second or two and solves an assignment problem (the Hungarian algorithm or min-cost flow) to minimise total pickup time. It adds a small delay and more computation; the ranking and dispatch loop would become a batch step per area.

#### Q24. How would you add shared (pooled) rides?

A driver on a trip could be offered a second rider whose route fits. The driver's state would become a list of stops instead of one ride id, matching would check the detour each existing rider suffers (capped, for example at 10 minutes), and pooled prices would be discounted upfront for the uncertainty. The odometer would split the distance per rider for receipts.

#### Q25. How would you add scheduled rides?

Store the ride with its pickup time and a locked price, and start matching it some minutes ahead, based on predicted pickup times in that area, possibly with a driver who accepts in advance. The card hold is taken close to the pickup time, because holds expire after a few days.

## 19. Complexity

| Operation | Time |
|---|---|
| Location ping | O(log c) to move the driver between cells (c = occupied cells) |
| Nearby search | 9 range scans, O(9 log c + k), plus O(k log k) to rank the k drivers found |
| Quote | One nearby search at the widest radius, plus surge: trimming the request window (amortised O(1)) and counting free drivers in the zone |
| Dispatch | One search per radius, one compare-and-set per candidate tried |
| Accept, arrive, start, complete, cancel | O(1) under the ride's lock, plus payment calls |
| Timer tick | O(matching rides x search + active rides + drivers) |
| Memory | O(drivers + rides + quotes + idempotency keys) |

## 20. Interview Plan (60-90 min)

| Minutes | Focus |
|---|---|
| 0-8 | Clarify: ride types, upfront or metered, how drivers are chosen, surge, payments, cancellations, scale. |
| 8-18 | Entities and class diagram; ride and driver state machines. |
| 18-32 | Finding drivers: geohash index, the edge problem, widening the search, ranking by time to pickup. |
| 32-45 | Dispatch: one offer at a time, reserving drivers by compare-and-set, timeouts, accept versus timeout and versus cancel, idempotent requests. |
| 45-57 | Prices: fare formula, surge per zone and type, the quote lock, pricing again from GPS distance. |
| 57-70 | Trip and money: PIN, waiting fee, card hold and capture, declined extras, cancellation and no-show fees. |
| 70-90 | Concurrency summary, pings and clocks, scaling: location service, sharding, batch matching, H3. |

## 21. Project Structure and How to Run

```
ride-sharing-system/
├── src/main/java/com/lld/ridesharing/
│   ├── RideSharingDemo.java, RideSharingException.java
│   ├── ride/       RideService, Ride, RideStatus, Offer, RideRequest, Cancellation, Receipt, RideSettings, Notifier
│   ├── driver/     Driver, DriverStatus
│   ├── geo/        GeoPoint, Geohash, DriverIndex, TravelEstimator
│   ├── matching/   DriverMatcher, DriverRanker, Candidate
│   ├── pricing/    FareCard, SurgePricing, Quote
│   ├── payment/    PaymentGateway, SimulatedPaymentGateway, PaymentDeclinedException
│   └── model/      Money, RideType, Vehicle, Rider, Rating
└── src/test/java/com/lld/ridesharing/
    ├── support/MutableClock.java, support/RecordingNotifier.java
    ├── ComponentsTest.java   (geohash, index, distances, fares, surge, driver compare-and-set, ranking, payments, money)
    └── RideServiceTest.java  (quotes, requests, dispatch, races, pickup, trips, pricing again, payments, cancellations, pings)
```

```bash
mvn -pl ride-sharing-system test
mvn -q -pl ride-sharing-system compile exec:java
```
