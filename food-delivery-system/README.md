# Food Delivery System

> Design the backend of a food delivery app: customers browse nearby restaurants and order, restaurants cook, delivery partners pick up and deliver, and everybody gets paid correctly.

A delivery app is three marketplaces sharing one order: customer and restaurant (menu, price, cooking), order and partner (dispatch), and the money (quote, hold, capture, refund). The interesting parts are **where the price is decided** (a locked quote), **how a partner is found** (spatial index, one offer at a time, compare-and-set so no partner gets two orders), and **when money moves** (authorise at placement, capture only on delivery, partial capture for cancellation fees).

---

## Table of Contents

1. [Problem Statement](#1-problem-statement)
2. [Clarifying Questions](#2-clarifying-questions)
3. [Requirements](#3-requirements)
4. [Use Case Diagram](#4-use-case-diagram)
5. [Core Entities](#5-core-entities)
6. [Class Diagram](#6-class-diagram)
7. [Sequence Diagram: Checkout and Placement](#7-sequence-diagram-checkout-and-placement)
8. [Sequence Diagram: Finding a Partner](#8-sequence-diagram-finding-a-partner)
9. [State Machine Diagrams](#9-state-machine-diagrams)
10. [Activity Diagram: Finding a Partner](#10-activity-diagram-finding-a-partner)
11. [Pricing, Dispatch and Payments in Detail](#11-pricing-dispatch-and-payments-in-detail)
12. [Design Patterns, Principles and Best Practices](#12-design-patterns-principles-and-best-practices)
13. [Concurrency and Thread Safety](#13-concurrency-and-thread-safety)
14. [Edge Cases and Cross-Questions](#14-edge-cases-and-cross-questions)
15. [Scaling to Production](#15-scaling-to-production)
16. [Design Decisions and Trade-offs](#16-design-decisions-and-trade-offs)
17. [Interview Q&A](#17-interview-qa)
    - [Q1. Why a quote instead of computing the price at placement?](#q1-why-a-quote-instead-of-computing-the-price-at-placement)
    - [Q2. Why authorise and capture instead of charging immediately?](#q2-why-authorise-and-capture-instead-of-charging-immediately)
    - [Q3. What if capture fails at delivery?](#q3-what-if-capture-fails-at-delivery)
    - [Q4. How do you apply a coupon and tax together?](#q4-how-do-you-apply-a-coupon-and-tax-together)
    - [Q5. How do you stop a 1,000-use coupon from being used 1,003 times?](#q5-how-do-you-stop-a-1000-use-coupon-from-being-used-1003-times)
    - [Q6. How is surge computed and why stepped?](#q6-how-is-surge-computed-and-why-stepped)
    - [Q7. How do you make Place order idempotent?](#q7-how-do-you-make-place-order-idempotent)
    - [Q8. Two customers order the last portion. Who gets it?](#q8-two-customers-order-the-last-portion-who-gets-it)
    - [Q9. The customer cancels exactly as the restaurant accepts. What happens?](#q9-the-customer-cancels-exactly-as-the-restaurant-accepts-what-happens)
    - [Q10. Why hold the order lock during payment calls?](#q10-why-hold-the-order-lock-during-payment-calls)
    - [Q11. How do you find nearby partners quickly?](#q11-how-do-you-find-nearby-partners-quickly)
    - [Q12. How do you guarantee a partner never gets two orders?](#q12-how-do-you-guarantee-a-partner-never-gets-two-orders)
    - [Q13. Why offer to one partner at a time instead of broadcasting?](#q13-why-offer-to-one-partner-at-a-time-instead-of-broadcasting)
    - [Q14. Is the nearest partner the best choice?](#q14-is-the-nearest-partner-the-best-choice)
    - [Q15. What happens when nobody accepts?](#q15-what-happens-when-nobody-accepts)
    - [Q16. How would you add batching (one partner, two orders)?](#q16-how-would-you-add-batching-one-partner-two-orders)
    - [Q17. How is the ETA computed?](#q17-how-is-the-eta-computed)
    - [Q18. Why can't a partner go offline while busy?](#q18-why-cant-a-partner-go-offline-while-busy)
    - [Q19. Events are published after the lock. Can apps see them out of order?](#q19-events-are-published-after-the-lock-can-apps-see-them-out-of-order)
    - [Q20. How would you scale to millions of orders a day?](#q20-how-would-you-scale-to-millions-of-orders-a-day)
18. [Complexity](#18-complexity)
19. [Interview Plan (60-90 min)](#19-interview-plan-60-90-min)
20. [Project Structure and How to Run](#20-project-structure-and-how-to-run)

---

## 1. Problem Statement

Customers search restaurants that deliver to their address, fill a cart, see an itemised price and place an order. The restaurant accepts (or rejects) and cooks. The platform finds a nearby delivery partner, who picks the food up and delivers it. Customers can track the order, cancel it (with a fee once cooking started), rate it and report missing items. The system must be correct under concurrency: double taps, two orders competing for one partner, a customer cancelling while the restaurant accepts, the last portion of a dish, a limited coupon.

## 2. Clarifying Questions

| Question | Assumption |
|---|---|
| One restaurant per order? | Yes. A cart holds dishes from one restaurant; switching asks to start a new cart. |
| How is the price decided? | At checkout: a quote with every component, locked for 5 minutes, single use. |
| When is the card charged? | Authorised (held) at placement, captured on delivery. Cancellation fees are a partial capture. |
| Who picks the partner? | The platform offers the order to one partner at a time, 30 seconds to accept. |
| Delivery fee? | Base fee for 2 km, then per started km, times a surge multiplier from local demand and supply. |
| Cancellation? | Free before the restaurant accepts, 50% of food while cooking, 100% when ready, impossible after pickup. |
| Restaurant does not respond? | Auto-rejected after 5 minutes; the customer pays nothing. |
| Coupons? | Percent off with cap, flat off, free delivery; minimum order, validity window, restaurant-only, first order, per-customer and global limits. |
| Out of scope | Scheduled orders, batching two orders per partner, partner payouts, multi-currency. Discussed in the Q&A. |

## 3. Requirements

**Functional**
- Restaurants with menu, opening hours (may span midnight, in their own zone), prep time, delivery radius, pause switch.
- Search restaurants that are open and deliver to an address, by cuisine, sorted by estimated delivery time.
- Cart (one restaurant, quantity limits), checkout quote (subtotal, coupon, tax, delivery fee with surge, small-order fee, tip), placement.
- Limited daily stock for dishes ("only 20 today"); availability switch; price changes.
- Restaurant accept (with prep time) / reject / mark ready; auto-reject on silence.
- Partner online/offline, location updates, offers with accept/decline/timeout, hand back before pickup, pickup, deliver.
- Tracking with live ETA; cancellation with fee confirmation; ratings; refunds for missing items.

**Non-functional**
- Placing an order is idempotent: a retried request never creates a second order or a second card hold.
- No partner ever holds two offers or two orders; no dish is oversold; no coupon exceeds its limit.
- The price charged is the price shown.
- A payment outage never blocks a delivery that physically happened.
- Search and dispatch cost depends on nearby density, not on the size of the city.

## 4. Use Case Diagram

```mermaid
flowchart LR
    customer(["Customer"])
    restaurant(["Restaurant"])
    partner(["Delivery partner"])
    scheduler(["Scheduler"])
    gateway(["Payment gateway"])
    subgraph system ["Food Delivery System"]
        search(["Search restaurants"])
        cart(["Fill cart, check out"])
        place(["Place order"])
        track(["Track, cancel, rate, report missing items"])
        cook(["Accept / reject / mark ready"])
        shift(["Go online, share location"])
        offer(["Accept / decline offer, hand back"])
        deliver(["Pick up and deliver"])
        timeouts(["Auto-reject, expire offers, retry captures"])
    end
    customer --> search
    customer --> cart
    customer --> place
    customer --> track
    restaurant --> cook
    partner --> shift
    partner --> offer
    partner --> deliver
    scheduler --> timeouts
    place --> gateway
    deliver --> gateway
```

## 5. Core Entities

| Entity | Responsibility |
|---|---|
| `FoodDeliveryService` | Facade: cart, checkout, placement, restaurant and partner actions, cancellation, tracking, refunds, timeouts. |
| `RestaurantCatalog` | Restaurants and dishes, spatial index, search. |
| `Restaurant`, `MenuItem`, `OpeningHours` | Menu, hours in the restaurant's zone, prep time, radius; dish price, availability, daily stock (CAS). |
| `Cart`, `CartSnapshot` | One restaurant per cart; a version number so placement only clears the cart it priced. |
| `Quote` | Locked price for a cart snapshot, with expiry. |
| `PriceCalculator`, `DeliveryFeePolicy`, `SurgePolicy` | Order of operations for discounts, tax and fees; distance fee; stepped surge. |
| `CouponService`, `Coupon`, `DiscountRule` (sealed) | Eligibility rules, atomic usage limits, idempotent redeem and release. |
| `Order`, `OrderStatus`, `StatusChange`, `OrderEvent` | Lifecycle with an explicit transition table, audit trail, versioned events, per-order lock. |
| `CancellationPolicy` | Fee by status. |
| `DispatchService` | Partner states, offers, timeouts, exclusions, waiting orders, demand/supply. |
| `DeliveryPartner`, `PartnerState` | Immutable state swapped by compare-and-set. |
| `AssignmentStrategy` | `NearestPartnerStrategy`, `BalancedAssignmentStrategy` (food readiness and fairness). |
| `GridIndex`, `GeoPoint`, `TravelEstimator` | Spatial index (cells, ring search, antimeridian), haversine distance, road distance and riding time. |
| `PaymentGateway`, `SimulatedPaymentGateway` | Authorise, capture (idempotent), void, refund. |

## 6. Class Diagram

```mermaid
classDiagram
    direction LR
    class FoodDeliveryService {
        +search(at, cuisine) List
        +addToCart(customer, item, qty)
        +checkout(customer, dropoff, coupon, tip) Quote
        +placeOrder(customer, quoteId, idempotencyKey) Order
        +acceptOrder(restaurant, order, prepTime)
        +acceptOffer(partner, order)
        +deliver(partner, order)
        +cancel(customer, order, acceptedFee) Money
        +track(customer, order) OrderTracking
        +processTimeouts()
    }
    class RestaurantCatalog {
        +search(at, cuisine, now, travel) List
    }
    class Restaurant {
        GeoPoint location
        Duration prepTime
        double deliveryRadiusKm
        +acceptsOrdersAt(now) boolean
    }
    class MenuItem {
        Money price
        boolean available
        +tryReserve(qty) boolean
    }
    class Quote {
        <<record>>
        PriceBreakdown price
        Instant expiresAt
    }
    class Order {
        OrderStatus status
        String partnerId
        ReentrantLock lock
        +moveTo(next, at, by, note)
    }
    class DispatchService {
        +request(request, excluded) Optional
        +accept(partner, order)
        +decline(partner, order)
        +expireOffers() int
        +demandSupply(point, radius) DemandSupply
    }
    class DeliveryPartner {
        AtomicReference state
    }
    class AssignmentStrategy {
        <<interface>>
        +rank(request, candidates, now) List
    }
    class GridIndex {
        +put(id, point)
        +within(center, radiusKm) List
    }
    class CouponService {
        +evaluate(...) Discount
        +redeem(code, customer, order)
        +release(code, order)
    }
    class PaymentGateway {
        <<interface>>
        +authorize(key, customer, amount) Authorization
        +capture(id, amount)
        +voidAuthorization(id)
        +refund(id, amount)
    }
    class DiscountRule {
        <<sealed>>
    }
    FoodDeliveryService --> RestaurantCatalog
    FoodDeliveryService --> DispatchService
    FoodDeliveryService --> CouponService
    FoodDeliveryService --> PaymentGateway
    FoodDeliveryService "1" *-- "*" Order
    FoodDeliveryService ..> Quote
    RestaurantCatalog "1" *-- "*" Restaurant
    Restaurant "1" *-- "*" MenuItem
    RestaurantCatalog --> GridIndex
    DispatchService --> GridIndex
    DispatchService --> AssignmentStrategy
    DispatchService "1" *-- "*" DeliveryPartner
    AssignmentStrategy <|.. NearestPartnerStrategy
    AssignmentStrategy <|.. BalancedAssignmentStrategy
    CouponService ..> DiscountRule
```

## 7. Sequence Diagram: Checkout and Placement

```mermaid
sequenceDiagram
    participant C as Customer app
    participant S as FoodDeliveryService
    participant D as DispatchService
    participant K as CouponService
    participant P as PaymentGateway
    C->>S: checkout(address, coupon, tip)
    S->>S: cart snapshot, restaurant open? delivers here? dishes available?
    S->>D: demandSupply(restaurant, 3 km)
    D-->>S: waiting orders, free partners -> surge %
    S->>K: evaluate(coupon, subtotal, delivery fee)
    S-->>C: Quote q7 (itemised, valid 5 min)
    C->>S: placeOrder(q7, key "tap-1")
    C->>S: placeOrder(q7, key "tap-1") (double tap)
    Note over S: second call finds the key and waits for the first result
    S->>S: claim quote (remove), check expiry, reserve stock (CAS)
    S->>K: redeem(coupon, order o9) (atomic limits)
    S->>P: authorize(key, total)
    P-->>S: approved, auth-3
    S-->>C: Order o9 PLACED (both calls)
    Note over S: on any failure: stock, coupon and quote are given back
```

## 8. Sequence Diagram: Finding a Partner

```mermaid
sequenceDiagram
    participant R as Restaurant
    participant S as FoodDeliveryService
    participant D as DispatchService
    participant A as Partner A
    participant B as Partner B
    participant X as Scheduler
    R->>S: acceptOrder(o9, prep 15 min)
    S->>S: lock o9: PLACED -> ACCEPTED, readyAt
    S->>D: request(o9, pickup, readyAt)
    D->>D: grid search 3 km, rank, CAS A: AVAILABLE -> OFFERED
    D-->>A: offer (expires in 30 s)
    A->>S: declineOffer(o9)
    D->>D: exclude A, A back to AVAILABLE, CAS B -> OFFERED
    D-->>B: offer
    Note over B: B does not answer
    X->>S: processTimeouts() after 30 s
    D->>D: B expired and excluded, next partner or wait
    Note over D: when any partner frees up, waiting orders are offered oldest first
```

## 9. State Machine Diagrams

**Order** (the transition table lives in `OrderStatus`, so an illegal jump fails loudly):

```mermaid
stateDiagram-v2
    [*] --> PLACED : quote placed, card held
    PLACED --> ACCEPTED : restaurant accepts
    PLACED --> REJECTED : restaurant rejects or 5 min silence
    PLACED --> CANCELLED : customer, free
    ACCEPTED --> READY : food ready
    ACCEPTED --> REJECTED : restaurant cannot make it
    ACCEPTED --> CANCELLED : customer, 50% of food
    READY --> PICKED_UP : assigned partner
    READY --> CANCELLED : customer, 100% of food
    PICKED_UP --> DELIVERED : capture full amount
    DELIVERED --> [*]
    CANCELLED --> [*]
    REJECTED --> [*]
```

**Partner** (immutable `PartnerState`, compare-and-set):

```mermaid
stateDiagram-v2
    [*] --> OFFLINE
    OFFLINE --> AVAILABLE : goes online
    AVAILABLE --> OFFERED : dispatch reserves (CAS)
    OFFERED --> AVAILABLE : declines, offer expires, order cancelled
    OFFERED --> BUSY : accepts
    BUSY --> AVAILABLE : delivered, handed back, order cancelled
    AVAILABLE --> OFFLINE : goes offline
    OFFERED --> OFFLINE : goes offline (offer passed on)
```

**Card hold:**

```mermaid
stateDiagram-v2
    [*] --> AUTHORIZED : order placed
    AUTHORIZED --> VOIDED : rejected or free cancellation
    AUTHORIZED --> CAPTURED : delivered (full) or cancelled with fee (partial)
    CAPTURED --> CAPTURED : refund for missing items (never above captured)
```

## 10. Activity Diagram: Finding a Partner

```mermaid
flowchart TD
    start(["Order accepted: pickup, dropoff, food ready at"]) --> radius["Next search radius: 3, 6, then 10 km"]
    radius --> find["Grid search: AVAILABLE partners, not excluded for this order"]
    find --> rank["Rank with the strategy (nearest, or balanced)"]
    rank --> cas{"CAS best candidate AVAILABLE -> OFFERED?"}
    cas -- "lost race" --> next{"More candidates?"}
    next -- yes --> cas
    next -- no --> more{"Larger radius left?"}
    more -- yes --> radius
    more -- no --> wait(["Order waits; retried when a partner frees up or on the next tick"])
    cas -- won --> offer["Push offer, 30 s to answer"]
    offer --> answer{"Answer?"}
    answer -- accept --> busy(["Partner BUSY, order assigned"])
    answer -- "decline or timeout" --> exclude["Exclude partner for this order, partner back to AVAILABLE"]
    exclude --> radius
```

## 11. Pricing, Dispatch and Payments in Detail

**Data flow from location pings to the price** (only the inputs that matter for dispatch and pricing):

```mermaid
flowchart LR
    pings["Partner apps: location every few seconds"] --> grid[("Grid index: partner cells")]
    accepted["Accepted orders without a partner"] --> demand[("Dispatch requests")]
    grid --> ds["Demand and supply around the restaurant"]
    demand --> ds
    ds --> surge["Surge policy: stepped, capped"]
    surge --> fee["Delivery fee policy: base + per started km"]
    menu[("Menu prices")] --> calc["Price calculator"]
    fee --> calc
    coupons[("Coupon rules and usage")] --> calc
    calc --> quote[("Quote, locked 5 min")]
    quote --> order["Order: charged exactly the quote"]
```

**Price, in this order.** Subtotal of the dishes; the coupon comes off the food (percent with cap, or flat, never more than the food); tax (5%) on the discounted food, rounded half-up to the cent; delivery fee (base 2.00 for 2 road km, 0.50 per started extra km, times the surge percentage; a free-delivery coupon waives it); small-order fee (1.50 under 10.00); tip. Money is whole cents with exact integer arithmetic. Example from the tests: 21.50 food, 2.5 km away (3.25 road km), 2.00 tip: 21.50 + 1.08 tax + 3.00 delivery + 2.00 = 27.58.

**Quote = price lock.** The quote stores the lines with their unit prices, the full breakdown, the cart version and an expiry. Placing the order charges exactly the quote, even if the menu price changes a second later (tested). A quote is claimed by removing it from the map, so it is single use; if placement fails (sold out, card declined) it is put back so the customer can retry until it expires.

**Idempotent placement.** The client sends an idempotency key per checkout attempt. `placements.putIfAbsent(customer:key, future)` lets exactly one request do the work; concurrent duplicates wait on the same future and get the same order; a failure removes the entry so a retry can run. The card authorisation uses the same key, so even a crash after the gateway approved but before the order was stored cannot produce a second hold.

**Stock and coupons are reserved atomically.** `MenuItem.tryReserve` is a compare-and-set loop on the remaining portions, all-or-nothing across lines. `CouponService.redeem` checks and increments the global and per-customer counters inside the coupon's monitor, keyed by order id so a retry is a no-op. Both are released if placement fails or the order ends without a charge.

**Dispatch.** Partners live in a uniform grid of about 1.1 km cells. A request searches 3 km, then 6, then 10, keeps AVAILABLE partners not excluded for this order, ranks them with the strategy and reserves the best one by compare-and-set (`AVAILABLE -> OFFERED`). Two orders racing for the same partner: one CAS wins, the other moves to its next candidate. The partner has 30 seconds; a decline or timeout excludes them for this order and the order moves on. Orders nobody can take wait and are retried oldest-first whenever a partner becomes free and on every scheduler tick.

**Strategies.** `NearestPartnerStrategy` minimises pickup distance. `BalancedAssignmentStrategy` minimises wasted minutes: food waiting for the partner counts double (it goes cold), the partner waiting at the counter counts once, and idle partners get a small bonus so work is shared. In the demo it offers the order to a partner 2.7 km away who arrives a few minutes before the food is ready, instead of one 0.4 km away who would wait 13 minutes at the counter.

**Authorise, then capture.** Placing an order only holds the money. Delivery captures the full total; a cancellation with a fee captures just the fee and releases the rest; rejection and free cancellation void the hold; missing items are refunded from the capture, never more than was captured. Delivery is a physical fact, so it is recorded first, together with a "capture owed" mark under the same lock; a failed capture is retried by the scheduler (capture is idempotent) and refunds wait until the money is taken, so a missing-item claim can never be swallowed by a refund of zero.

**Cancellation fee confirmation.** The customer passes the fee they were shown (`acceptedFee`). If the restaurant accepted in the meantime and the fee went up, nothing happens and the app shows the new fee. Without this, a customer who saw "free" could be charged 50% by a race they never saw (tested with 30 concurrent accept/cancel races).

## 12. Design Patterns, Principles and Best Practices

### Design patterns

| Pattern | Where | Why it fits here |
|---|---|---|
| **Facade** | `FoodDeliveryService` | One API for three apps (customer, restaurant, partner); catalog, carts, coupons, dispatch and payments stay internal. |
| **Strategy** | `AssignmentStrategy` (`NearestPartnerStrategy`, `BalancedAssignmentStrategy`) | Cities tune dispatch differently; a new rule is a new class, dispatch is untouched. |
| **State (explicit transition table)** | `OrderStatus.canMoveTo`, `PartnerState` | Every legal move is listed once; illegal jumps (deliver before pickup) fail with a clear message. |
| **Observer** | `OrderListener`, `OfferListener` | Apps, notifications and analytics react to events without the core knowing them. |
| **Builder** | `Coupon.builder(...)` | Coupons have many optional rules; a builder keeps creation readable. |
| **Algebraic data type (sealed interface)** | `DiscountRule` | Pricing must handle every discount kind; the compiler checks the `switch`. |
| **Value object** | `Money`, `GeoPoint`, `Quote`, `PriceBreakdown`, `PartnerState`, `Offer`, `OrderEvent` | Immutable values are safe to share between threads and to put in maps. |
| **Idempotent receiver** | `placeOrder` (placement key), `CouponService.redeem` (order id), `capture` | Retries from flaky networks and schedulers are harmless. |
| **Optimistic concurrency (compare-and-set)** | Partner reservation, dish stock | No locks held while ranking candidates; losers just try the next option. |
| **Adapter / port** | `PaymentGateway`, `TravelEstimator` | Real gateway or routing engine plugs in without touching the domain. |

### Principles

| Principle | How it shows up | Why |
|---|---|---|
| **Single responsibility** | Catalog searches, cart holds dishes, calculator prices, coupon service counts uses, dispatch matches partners, facade orchestrates. | Each piece is testable alone (the component tests do exactly that). |
| **Open/closed** | New discount type, assignment strategy, surge curve or cancellation policy without editing the flow. | Pricing and dispatch rules change weekly in real products. |
| **Liskov substitution** | Any `PaymentGateway`, `AssignmentStrategy` or listener works in place of another. | Tests use the simulated gateway; production uses a real one. |
| **Interface segregation** | `OfferListener` and `OrderListener` each have one method. | Easy to implement, easy to fake. |
| **Dependency inversion** | Clock, gateway, strategy and settings are injected. | Deterministic tests for timeouts, quotes and ETAs. |
| **Aggregate as consistency boundary** | One lock per order guards its status, partner and money. | All actors on one order are serialised; different orders never contend. |
| **Fail fast** | Closed kitchen, far address, sold-out dish, used quote, expired coupon: rejected before any side effect. | No half-placed orders. |
| **Least surprise for money** | Quote lock, fee confirmation, capture only on delivery, refunds capped at the capture. | Customers are charged what they were shown and nothing else. |

### Best practices

| Practice | Where | Why |
|---|---|---|
| Money in whole cents, explicit half-up rounding | `Money` | No floating-point drift; every rounding is a visible business rule. |
| Snapshot prices into the order | `OrderLine.unitPrice`, `Quote` | Later menu changes never rewrite past orders or open quotes. |
| Compensate on failure | `place` gives back stock, coupon and quote in `finally` | A declined card leaves no trace except the failed attempt. |
| Side effects after the state change, events after unlock | `publish`, dispatch calls | Listeners cannot block or deadlock the order. |
| Never block a physical fact on a remote call | `deliver` then `capture` with retry | A gateway outage does not strand a partner at the door. |
| Versioned events | `OrderEvent.version` | Apps discard stale events that arrive late. |
| Scheduler as a plain method | `processTimeouts` | Production runs it every few seconds; tests call it after moving the clock. |
| Deterministic, adversarial tests | `MutableClock`, 20 concurrent placements, 20 orders racing for 10 partners, 30 accept/cancel races | The concurrency guarantees are demonstrated, not assumed. |

## 13. Concurrency and Thread Safety

| Shared state | Protection | Guarantee |
|---|---|---|
| Order status, partner, money | `ReentrantLock` per order; mutators check the lock is held | Customer, restaurant, partner and scheduler serialise per order; exactly one wins each race. |
| Placement per idempotency key | `ConcurrentHashMap.putIfAbsent` of a `CompletableFuture` | One placement runs; duplicates wait and get the same order. |
| Quote use | `quotes.remove(id)` claims it | A quote places at most one order. |
| Dish stock | CAS loop on `AtomicInteger` | Never oversold, no lock. |
| Coupon usage | Monitor per coupon, map keyed by order id | Global and per-customer limits hold; redeem and release are idempotent. |
| Partner state | `AtomicReference<PartnerState>` with compare-and-set | A partner is offered or assigned at most one order. |
| One order's dispatch | Monitor of its `DispatchRequest` | Offer, accept, decline, expiry and cancel for one order never interleave. |
| Spatial index | `ConcurrentHashMap.compute` per id and per cell | Concurrent moves never lose a partner. |
| Card holds | Monitor per hold in the gateway | Capture at most once, refunds at most the capture. |

**Lock ordering.** Nesting always goes from an order lock inward: to a dispatch request monitor (in `acceptOffer`) or to the payment gateway's per-hold monitor. Nothing ever takes an order lock while holding one of those. Dispatch never calls back into the facade, and offers are pushed after every monitor is released, so a partner app that accepts synchronously cannot deadlock.

**Accept vs cancel.** Both take the order lock. If the customer wins, the order is cancelled for free and the restaurant's accept fails. If the restaurant wins, the cancel sees a fee higher than the one the customer confirmed and does nothing. A dispatch request created just after a cancellation is withdrawn by the re-check in `findPartner`.

## 14. Edge Cases and Cross-Questions

| # | Interviewer asks | Answer | Test |
|---|---|---|---|
| 1 | Restaurant closed, paused, too far, or wrong cuisine? | Search filters by hours (own zone, past midnight), pause, radius and cuisine; sorts by ETA. | `searchListsOnlyOpenRestaurantsThatDeliverHereFastestFirst` |
| 2 | Dishes from two restaurants? | Rejected with both names; `startNewCart` replaces the cart. | `cartHoldsDishesFromOneRestaurantAndEnforcesQuantityRules` |
| 3 | Price changes between checkout and payment? | The quote locks it; expired quotes must be re-priced. | `checkoutQuoteItemisesThePriceAndLocksItUntilItExpires` |
| 4 | Empty cart, far address, unknown coupon, disabled dish, closed kitchen? | Each rejected with a clear message before side effects. | `checkoutRefusesAnEmptyCartAFarAddressAnUnknownCouponADisabledDishAndAClosedKitchen` |
| 5 | Full lifecycle and when the card is charged? | Hold at placement, capture on delivery; history and events in order. | `orderGoesFromPlacementToDeliveryAndTheCardIsChargedOnlyOnDelivery` |
| 6 | Double tap / retry storm on Place order? | One order, one authorisation, stock reserved once. | `retriedPlacementCreatesOneOrderAndOneCardAuthorisation` |
| 7 | Card declined? | Coupon, stock and quote given back; same checkout retried. | `declinedPaymentGivesBackTheCouponAndTheStockAndTheSameCheckoutCanBeRetried` |
| 8 | Two people order the last portion? | First placement wins (CAS); rejection returns it. | `theLastPortionGoesToTheFirstOrderPlacedAndComesBackIfThatOrderIsRejected` |
| 9 | Restaurant never answers? | Auto-rejected after 5 min, hold voided, coupon returned. | `aRestaurantThatDoesNotRespondInTimeIsAutoRejectedAndTheCustomerPaysNothing` |
| 10 | Cancellation fee? | 0 / 50% / 100% of food by status; fee must be confirmed; impossible after pickup. | `cancellingIsFreeBeforeTheRestaurantAcceptsThenCostsHalfAndFinallyAllOfTheFood` |
| 11 | Partner declines or ignores the offer? | Next partner; never re-asked for that order; waits if nobody is left. | `declinedAndUnansweredOffersMoveToTheNextPartnerAndNeverComeBackToTheSameOne` |
| 12 | No partner nearby? | Order waits, surge rises, oldest order goes first when a partner appears. | `ordersWaitWhenNoPartnerIsNearSurgeRisesAndTheOldestOrderGoesToTheFirstPartnerOnline` |
| 13 | Two orders, one partner, same instant? | CAS on partner state: 20 orders, 10 partners, 10 distinct offers. | `ordersAcceptedAtTheSameMomentNeverGetTheSamePartner` |
| 14 | Partner's bike breaks after accepting? | Hand back before pickup; reassigned excluding them. | `aPartnerWhoCannotMakeItHandsTheOrderBackBeforePickupAndSomeoneElseGetsIt` |
| 15 | Partner goes offline with an open offer? | Offer passed to the next partner; offline while busy is refused. | `aPartnerGoingOfflineWithAnOpenOfferPassesItToTheNextPartner` |
| 16 | Wrong partner, food not ready, wrong restaurant? | Each action checks the actor and the state. | `onlyTheAssignedPartnerCanPickUpOnlyOnceTheFoodIsReadyAndOnlyTheRightRestaurantUpdatesIt` |
| 17 | Order cancelled while a partner is offered or assigned? | Offer withdrawn, partner freed, late accept refused. | `cancellingOrRejectingAnOrderWithdrawsItsOfferAndFreesItsPartner` |
| 18 | How is ETA computed? | Max(food ready, partner arrival) + ride; after pickup, partner position to door. | `trackingShowsWhereThePartnerIsAndAnArrivalTimeThatImprovesAsTheyRide` |
| 19 | Rating before delivery or twice? | Refused; averages updated once. | `ratingsAreAcceptedOncePerDeliveredOrderAndUpdateBothAverages` |
| 20 | Missing item refund with a coupon? | Refund what was paid (discount share + tax), once per unit, within 2 h. | `missingDishesAreRefundedAtWhatWasPaidForThemOnceAndOnlySoonAfterDelivery` |
| 21 | Customer adds a dish after checkout? | Not part of the order; the cart is only cleared if unchanged. | `dishesAddedAfterCheckoutAreNotOrderedAndStayInTheCart` |
| 22 | Cancel and accept at the same moment? | Exactly one wins; money and dispatch match the winner. | `whenTheCustomerCancelsAsTheRestaurantAcceptsExactlyOneWinsAndTheMoneyMatches` |
| 23 | Gateway down at delivery? | Delivered anyway; capture retried; refunds wait for the capture. | `aPaymentOutageNeverBlocksADeliveryTheCaptureIsRetriedUntilItSucceeds` |
| 24 | Distances near the antimeridian? | Longitude wraps in the grid. | `gridIndexFindsNeighboursOnBothSidesOfTheAntimeridian` |
| 25 | Opening hours past midnight, in which zone? | Restaurant's own zone; windows may wrap. | `openingHoursCanSpanMidnightInTheRestaurantsTimeZone` |
| 26 | 50 people redeem a 10-use coupon at once? | Exactly 10 succeed. | `aLimitedCouponIsNeverRedeemedMoreOftenThanItsLimitEvenUnderConcurrency` |
| 27 | Nearest partner always best? | No: balanced strategy times arrival to food readiness and shares work. | `nearestStrategyPicksTheClosestPartnerBalancedPicksTheOneWhoArrivesAsTheFoodIsReady` |
| 28 | Missing-item claim at the very moment of delivery? | "Capture owed" is set under the delivery lock, so the claim is refused until the money is captured, then refunded in full. | `aMissingItemClaimRacingTheDeliveryIsEitherRefusedOrRefundedInFullNeverSwallowed` |

## 15. Scaling to Production

**API**

```
GET  /restaurants?lat=..&lng=..&cuisine=..             search (cached per geohash cell, short TTL)
PUT  /carts/me/items/{itemId}       {quantity, startNewCart}
POST /checkout                      {dropoff, coupon, tip}               -> quote (id, breakdown, expiresAt)
POST /orders                        Idempotency-Key header, {quoteId}    -> order
POST /orders/{id}/cancel            {acceptedFee}
GET  /orders/{id}/tracking                                             (or a WebSocket / SSE stream)
POST /restaurant/orders/{id}/accept {prepMinutes}    /reject {reason}   /ready
POST /partner/location              {lat, lng}       (every 4-5 s while online)
POST /partner/offers/{orderId}/accept | /decline
POST /partner/orders/{id}/pickup | /deliver | /hand-back
```

**Shape**
- **Order service** on a relational database (orders, lines, status history, payments) with optimistic version columns; status changes and an outbox row in one transaction, so events and payment captures are published reliably.
- **Location service**: partner pings go to Redis GEO (or H3/S2 cells in memory) with a TTL so silent partners drop out; the spatial index here is the same idea.
- **Dispatch service** partitioned by city zone; each zone runs a matching loop every second or two over all waiting orders and free partners (batch assignment, Hungarian or greedy with scores) instead of one order at a time. Offers go out via push notifications.
- **Pricing service** keeps demand/supply counters per cell (sliding windows) and publishes surge per cell every minute, smoothed and capped.
- **Payments** through a provider with idempotency keys; capture retries and reconciliation jobs read the outbox.
- **Search** reads a denormalised restaurant index (Elasticsearch with geo queries) refreshed from the catalog; menus are cached.
- **Events** (Kafka) feed customer and restaurant apps, ETAs, analytics and ML models for prep time and travel time.

## 16. Design Decisions and Trade-offs

No design is best in every setting. Each row records what this solution chose, what else was considered, why the choice fits these requirements, and what it costs or when the alternative wins.

### Pricing and money

| Decision | Chosen | Alternatives | Why | Cost / when the alternative wins |
|---|---|---|---|---|
| Price authority | Quote locked for 5 min, single use | Re-price at placement and show a diff | Charged price equals shown price; simple story for customers | A surge spike inside the window is absorbed by the platform |
| Money type | `long` cents, half-up at named points | `BigDecimal` everywhere; `double` | Exact, fast, rounding is explicit | One currency per amount; multi-currency needs a currency field |
| Discount base | Coupon before tax, tax on discounted food | Tax before discount | Matches common tax rules; customer pays tax on what they pay | Some jurisdictions differ: make it a policy |
| Payment timing | Authorise at placement, capture on delivery | Charge at placement and refund on failure | Cancellations and rejections cost nothing to reverse; partial capture handles fees | Holds can expire on very late deliveries; unsupported payment methods need charge-and-refund |
| Capture failure | Record delivery, retry capture | Block delivery until captured | A physical handover must not depend on a gateway | Briefly delivered-but-uncaptured orders need reconciliation |
| Surge | Stepped from waiting orders per free partner, capped at 2x | Continuous curve; ML forecast | Stable, explainable, cheap | Reacts late to spikes; forecasting smooths better |

### Ordering and dispatch

| Decision | Chosen | Alternatives | Why | Cost / when the alternative wins |
|---|---|---|---|---|
| Idempotency | Client key + in-flight future per key | Dedupe by cart content and time | Exact; concurrent duplicates share one result | Keys must be stored with a TTL |
| Stock | CAS on remaining portions at placement | Reserve at checkout; no stock | No phantom reservations from abandoned checkouts | A customer can lose the last portion between quote and placement (clear message) |
| Offer model | One partner at a time, 30 s timeout | Broadcast to several, first to accept wins | No wasted taps, fair, simple accounting | Slower when many decline; broadcast fills faster in busy zones |
| Dispatch trigger | When the restaurant accepts | At placement; just in time (prep minus travel) | Simple; partner is ready when the food is | Partner may wait for long preps; just-in-time needs good prep estimates |
| Ranking | Strategy: nearest or balanced | Global batch optimisation | Easy to explain and test | Greedy per order is not globally optimal; batch matching wins at scale |
| Spatial index | Uniform grid with ring search | Geohash strings, quadtree, H3/S2, R-tree | Tiny, O(nearby) queries, easy wrap handling | Uniform cells are wasteful in very uneven density; H3 has equal-area cells |
| Partner reservation | CAS on immutable state | Lock per partner | No lock held while ranking; losers move on | Retry loops under heavy contention |
| Waiting orders | Retried oldest first when partners free up | Priority by value or lateness | Fair and predictable | High-value or late orders may deserve priority |

### Lifecycle and policies

| Decision | Chosen | Alternatives | Why | Cost / when the alternative wins |
|---|---|---|---|---|
| Concurrency unit | Lock per order | Global lock; optimistic versions only | Contention only among actors of one order | Distributed deployment needs DB row locks or versions |
| Payment calls under the order lock | Yes, for void and fee capture | Outbox, async | Status and money never disagree; only one order waits | A slow gateway delays that order's actions |
| Restaurant silence | Auto-reject after 5 min | Call the restaurant; reassign to a similar restaurant | Customer is not left waiting | Some orders could have been saved by a phone call |
| Cancellation | Fee by status with confirmation | Free until pickup; flat fee | Fair to restaurants that cooked; no surprise fees | Policy text must be clear in the app |
| Missing items | Refund paid share + tax, once per unit, 2 h window | Free text claims reviewed by agents | Instant and abuse-limited | Fraud still possible; production adds per-customer limits |
| Events | Versioned, after unlock, listeners isolated | Synchronous callbacks under the lock | No deadlocks, slow listeners cannot block | Consumers must handle out-of-order delivery |

## 17. Interview Q&A

Follow-up questions an interviewer typically asks once the design is on the board. Try answering before reading the answer.

### Pricing and payments

#### Q1. Why a quote instead of computing the price at placement?

Prices move: menu edits, surge, coupon limits. If placement re-priced, the customer could pay something other than what they saw. The quote freezes every component for 5 minutes and is consumed on use. After it expires the app re-prices and shows the new total.

#### Q2. Why authorise and capture instead of charging immediately?

Most orders end in one of several amounts: full total on delivery, a fee on cancellation, zero on rejection. A hold lets each end state be one call (capture all, capture part, void) instead of charge-then-refund, which costs fees and takes days to reach the customer.

#### Q3. What if capture fails at delivery?

The food has been handed over, so the order is marked delivered anyway. In the same locked step the order is marked "capture owed", and the scheduler retries owed captures. Capture is idempotent, so a retry after a lost response is safe. The authorisation keeps the money held for days. Refund requests wait until the capture succeeds.

#### Q4. How do you apply a coupon and tax together?

Coupon first on the food, then 5% tax on the discounted food, then fees and tip. Each step rounds half-up to the cent once. A free-delivery coupon only touches the delivery fee. The order matters for refunds too: a missing dish refunds its share of the discounted food plus the tax on it.

#### Q5. How do you stop a 1,000-use coupon from being used 1,003 times?

Checking eligibility at checkout is advisory. The binding step is `redeem` at placement, which checks and increments the counters atomically under the coupon's monitor (a conditional `UPDATE ... WHERE used < limit` in SQL). It is keyed by order id so retries do not count twice, and released if the order fails or is cancelled free.

#### Q6. How is surge computed and why stepped?

Orders without a partner near the restaurant divided by free partners there: up to 0.5 is normal, then 1.25x, 1.5x and 2x, capped. Steps avoid a fee that changes on every refresh and are easy to explain. Production uses per-cell counters over sliding windows and smooths changes.

### Ordering and concurrency

#### Q7. How do you make Place order idempotent?

The app generates an idempotency key per checkout attempt. The server stores key -> in-flight future with `putIfAbsent`; the first request does the work, duplicates wait and return the same order. The card authorisation reuses the key, so even a crash between authorising and saving cannot double-charge. Failures remove the key so the customer can retry.

#### Q8. Two customers order the last portion. Who gets it?

Stock is decremented by compare-and-set at placement, so the first placement wins and the second gets "has sold out". Reserving at checkout would let abandoned carts hide stock; the cost is that a customer can lose a dish between seeing the price and paying, with a clear message.

#### Q9. The customer cancels exactly as the restaurant accepts. What happens?

Both take the order's lock. If cancel goes first, it is free and the accept fails. If accept goes first, the cancel computes a 50% fee, sees it is above the fee the customer confirmed (zero) and does nothing; the app shows the new fee. The test runs 30 such races and checks money and dispatch match the winner every time.

#### Q10. Why hold the order lock during payment calls?

So money and status never disagree: the void or fee capture and the status change happen together or not at all. Only that one order waits on a slow gateway. The alternative is an outbox: change status, then process payment asynchronously with retries; it scales better and is what delivery capture uses here.

### Dispatch

#### Q11. How do you find nearby partners quickly?

A uniform grid of about 1.1 km cells. A query reads only the cells overlapping the search circle's bounding box, then filters by exact haversine distance. Cost depends on how many partners are nearby, not on the city. Longitude wraps so a query near 180 degrees sees both sides. Production uses Redis GEO, geohash or H3 for the same purpose.

#### Q12. How do you guarantee a partner never gets two orders?

Partner state is an immutable record in an `AtomicReference`. Dispatch reserves a partner with `compareAndSet(AVAILABLE, OFFERED)`; a second order racing for the same partner loses the CAS and moves to its next candidate. Accepting is `OFFERED(order) -> BUSY(order)`, again by CAS. The test accepts 20 orders at once with 10 partners and gets 10 distinct offers.

#### Q13. Why offer to one partner at a time instead of broadcasting?

Broadcasting wastes taps (only one can win), encourages cherry-picking and makes accounting harder. One-at-a-time with a 30-second timeout is fair and simple. In very busy zones a short broadcast to the top 2-3 can fill faster; the strategy interface makes that a contained change.

#### Q14. Is the nearest partner the best choice?

Not always. If the food is ready in 15 minutes, a partner 2 minutes away waits 13 minutes at the counter while one 15 minutes away arrives on time. The balanced strategy scores wasted minutes (food waiting counts double) and adds a fairness bonus for idle partners. At scale, zones run batch matching over all waiting orders and free partners every couple of seconds.

#### Q15. What happens when nobody accepts?

Each decline or timeout excludes that partner for this order and the search widens from 3 to 6 to 10 km. If nobody is left, the order waits; it is retried oldest-first whenever a partner becomes free or comes online, and surge rises in that area to attract supply. Production adds escalation: higher partner pay, then customer communication.

#### Q16. How would you add batching (one partner, two orders)?

Allow `BUSY` partners with spare capacity as candidates when the new order is from the same restaurant (or on the way) and the detour keeps the first order within its promised time. Partner state becomes a list of orders with a capacity, still swapped by CAS. ETAs and the balanced score must include the detour.

### Lifecycle, ETA and scale

#### Q17. How is the ETA computed?

Before pickup: the later of food ready and partner arrival at the restaurant, plus the ride to the customer. After pickup: ride time from the partner's live position. Riding time is road distance (straight line times 1.3) at 20 km/h; production uses a routing engine and ML on historical prep and travel times.

#### Q18. Why can't a partner go offline while busy?

They are holding someone's food or are committed to collecting it. Before pickup they can hand the order back (it is reassigned, excluding them); after pickup they must deliver. Operations can force a reassignment for emergencies.

#### Q19. Events are published after the lock. Can apps see them out of order?

Yes, two threads can publish in a different order than the changes happened. Each event carries the order's version; apps keep the highest version and ignore older ones. In production the outbox publishes in commit order per order key (Kafka partition by order id).

#### Q20. How would you scale to millions of orders a day?

Split by responsibility and geography: order service on a relational database with an outbox; location service in Redis GEO with TTLs; dispatch partitioned by city zone running batch matching; pricing computing per-cell surge; search on a geo-enabled index with caching; Kafka for events. Each zone is independent, so capacity grows by adding zones.

## 18. Complexity

| Operation | Time |
|---|---|
| `search` | O(restaurants in nearby cells + results log results) |
| `checkout` | O(lines) + demand/supply count around the restaurant |
| `placeOrder` | O(lines); duplicates O(1) wait |
| Partner search per radius | O(partners in nearby cells x log of that) for ranking |
| `accept`, `decline` | O(1) plus one re-offer search |
| `expireOffers` | O(open offers) |
| `processTimeouts` (auto-reject scan) | O(orders); production uses a delay queue |
| `updateLocation` | O(1) |
| Memory | O(orders + partners + restaurants + menu items) |

## 19. Interview Plan (60-90 min)

| Minutes | Focus |
|---|---|
| 0-8 | Clarify: one restaurant per order, payment timing, cancellation rules, dispatch model, scale. |
| 8-20 | Entities and class diagram; order state machine. |
| 20-35 | Checkout and placement: quote, idempotency key, stock CAS, coupon redemption, authorisation, compensation. |
| 35-55 | Dispatch: grid index, candidate ranking, CAS reservation, offers, timeouts, exclusions, waiting orders, surge. |
| 55-68 | Lifecycle: accept, ready, pickup, deliver, capture; cancellation fees with confirmation; refunds; ETA. |
| 68-80 | Concurrency walk-through: double tap, last portion, accept vs cancel, two orders one partner. |
| 80-90 | Scale: services, Redis GEO, zone batch matching, outbox, Kafka, ML for prep and travel times. |

## 20. Project Structure and How to Run

```
food-delivery-system/
├── src/main/java/com/lld/fooddelivery/
│   ├── FoodDeliveryDemo.java, FoodDeliveryException.java
│   ├── cart/      Cart, CartSnapshot, CartService
│   ├── catalog/   RestaurantCatalog, RestaurantResult
│   ├── dispatch/  DispatchService, DeliveryPartner, PartnerState, PartnerStatus, DispatchRequest, Offer,
│   │              OfferListener, Candidate, AssignmentStrategy, NearestPartnerStrategy, BalancedAssignmentStrategy
│   ├── geo/       GeoPoint, GridIndex, TravelEstimator
│   ├── model/     Money, Restaurant, MenuItem, OpeningHours, OrderLine, Customer, Rating
│   ├── order/     Order, OrderStatus, StatusChange, OrderEvent, OrderListener, OrderTracking, Quote, CancellationPolicy
│   ├── payment/   PaymentGateway, Authorization, SimulatedPaymentGateway
│   ├── pricing/   PriceCalculator, PriceBreakdown, DeliveryFeePolicy, SurgePolicy, Coupon, DiscountRule, Discount, CouponService
│   └── service/   FoodDeliveryService, DeliverySettings
└── src/test/java/com/lld/fooddelivery/
    ├── support/MutableClock.java
    ├── ComponentsTest.java          (geo, grid, hours, fees, surge, tax, coupons, strategies)
    └── FoodDeliveryServiceTest.java (end-to-end flows, races, failures)
```

```bash
mvn -pl food-delivery-system test
mvn -q -pl food-delivery-system compile exec:java
```
