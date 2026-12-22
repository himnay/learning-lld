# E-commerce Website

> Design the order side of an e-commerce website. Shoppers check out carts that may ship from several warehouses. Stock is held while the card is authorized and is never sold twice, however many people buy the last unit at once. Checkout survives retries, card-provider timeouts and server crashes without a second order or a second charge. Flash sales let thousands of buyers rush a few hundred units without overselling. Orders are packed, shipped and charged parcel by parcel, cancelled, returned and refunded, and every other system hears about each change once, in order.

Selling one item sounds like `stock--`. The hard parts are elsewhere:
- **Contention.** Sixteen people buy the last headset at the same moment. One gets it, and the other fifteen hold nothing.
- **Several warehouses.** The nearest warehouse for each item can mean three parcels for one order. The fewest parcels is set cover, which is NP-hard.
- **Two systems, no shared transaction.** Stock lives in the shop, money at a card provider. Nothing commits both at once, so checkout is a saga: steps that are each undone if a later one fails.
- **Uncertainty.** A timed-out call to the card provider does not say whether the card was authorized. Guessing "no" can charge a customer who has no order; guessing "yes" can ship goods nobody paid for.
- **Crashes.** The server can die between any two steps, and the shopper may never come back. Something must finish or undo every checkout.
- **Flash sales.** Two thousand requests for a hundred units. One lock per product queues them all; a plain counter can oversell; abandoned claims must come back.
- **Events.** Payments, emails and analytics must hear about each change once and in order, although the message bus goes down and relays crash.
- **Real warehouses.** Items go missing from the shelf, customers cancel as packing starts, card holds expire before the last parcel ships, and returns come back broken.

This module models all of it in memory:
- Inventory per product and warehouse, reservations with a time to live (lazy expiry plus a sweeper), product locks taken in one order, and two allocation strategies: nearest first, and fewest parcels with an exact set-cover search and a greedy fallback.
- A checkout saga (STARTED → RESERVED → AUTHORIZING → AUTHORIZED → CONFIRMED, or COMPENSATING → FAILED), idempotent per checkout key, with payments in doubt answered "pending", a recovery job, and compensation that voids card holds.
- Flash sales: units set aside as a pool, lock-free claims on a sharded counter, token-bucket rate limits, per-customer limits, claims that expire and come back.
- A transactional outbox with per-order versions, an at-least-once relay that never reorders one order's events, and inboxes that drop duplicates and refuse gaps.
- Fulfilment: a parcel per warehouse, capture when a parcel ships, cancellation before packing, missing items sent from elsewhere or cancelled, returns within 30 days, refunds, and failed captures recorded as owed.
- Scrubbers that recompute every invariant: stock against holds, parcels against reservations, money against parcels, sale pools against claims.

---

## Table of Contents

1. [Problem Statement](#1-problem-statement)
2. [Clarifying Questions](#2-clarifying-questions)
3. [Requirements](#3-requirements)
4. [Use Case Diagram](#4-use-case-diagram)
5. [Core Entities](#5-core-entities)
6. [Class Diagram](#6-class-diagram)
7. [Sequence Diagram: The Checkout Saga](#7-sequence-diagram-the-checkout-saga)
8. [Sequence Diagram: A Flash-Sale Claim, Then Checkout](#8-sequence-diagram-a-flash-sale-claim-then-checkout)
9. [Sequence Diagram: The Outbox, the Relay and an Inbox](#9-sequence-diagram-the-outbox-the-relay-and-an-inbox)
10. [State Machine Diagrams](#10-state-machine-diagrams)
11. [Activity Diagram: Choosing Warehouses](#11-activity-diagram-choosing-warehouses)
12. [Inventory and Allocation in Detail](#12-inventory-and-allocation-in-detail)
13. [Checkout, Payments and Recovery in Detail](#13-checkout-payments-and-recovery-in-detail)
14. [Flash Sales in Detail](#14-flash-sales-in-detail)
15. [Orders, Events and Money in Detail](#15-orders-events-and-money-in-detail)
16. [Data Flow Diagram: Stock, Checkout, Orders and Money](#16-data-flow-diagram-stock-checkout-orders-and-money)
17. [Design Patterns, Principles and Best Practices](#17-design-patterns-principles-and-best-practices)
18. [Concurrency and Thread Safety](#18-concurrency-and-thread-safety)
19. [Edge Cases and Cross-Questions](#19-edge-cases-and-cross-questions)
20. [Scaling to Production](#20-scaling-to-production)
21. [Design Decisions and Trade-offs](#21-design-decisions-and-trade-offs)
22. [Interview Q&A](#22-interview-qa)
    - [Q1. How do you stop two shoppers from buying the last unit?](#q1-how-do-you-stop-two-shoppers-from-buying-the-last-unit)
    - [Q2. When do you take the stock: add to cart, checkout or payment?](#q2-when-do-you-take-the-stock-add-to-cart-checkout-or-payment)
    - [Q3. How do holds expire, and why lazily?](#q3-how-do-holds-expire-and-why-lazily)
    - [Q4. A cart has three products. How do you hold all or nothing without deadlocks?](#q4-a-cart-has-three-products-how-do-you-hold-all-or-nothing-without-deadlocks)
    - [Q5. Which warehouse ships an order?](#q5-which-warehouse-ships-an-order)
    - [Q6. Isn't "fewest parcels" NP-hard?](#q6-isnt-fewest-parcels-np-hard)
    - [Q7. The picker cannot find an item. What happens?](#q7-the-picker-cannot-find-an-item-what-happens)
    - [Q8. Why a saga and not a database transaction?](#q8-why-a-saga-and-not-a-database-transaction)
    - [Q9. Walk through the saga, and what each failure undoes.](#q9-walk-through-the-saga-and-what-each-failure-undoes)
    - [Q10. The shopper double-clicks "Place order". Why is there only one order?](#q10-the-shopper-double-clicks-place-order-why-is-there-only-one-order)
    - [Q11. Why authorize at checkout but capture when the parcel ships?](#q11-why-authorize-at-checkout-but-capture-when-the-parcel-ships)
    - [Q12. The card provider times out. Was the card charged?](#q12-the-card-provider-times-out-was-the-card-charged)
    - [Q13. The server crashes halfway through a checkout. What happens?](#q13-the-server-crashes-halfway-through-a-checkout-what-happens)
    - [Q14. The provider is down for good. How do you release a hold whose id you never received?](#q14-the-provider-is-down-for-good-how-do-you-release-a-hold-whose-id-you-never-received)
    - [Q15. The price changed between the cart and the checkout.](#q15-the-price-changed-between-the-cart-and-the-checkout)
    - [Q16. A payment was in doubt so long that the hold expired and someone else bought the stock.](#q16-a-payment-was-in-doubt-so-long-that-the-hold-expired-and-someone-else-bought-the-stock)
    - [Q17. Two thousand requests for a hundred units. Why not just lock the product?](#q17-two-thousand-requests-for-a-hundred-units-why-not-just-lock-the-product)
    - [Q18. How does the sharded counter work, and why not one `AtomicInteger`?](#q18-how-does-the-sharded-counter-work-and-why-not-one-atomicinteger)
    - [Q19. How do you stop one customer, or a bot, from taking all the units?](#q19-how-do-you-stop-one-customer-or-a-bot-from-taking-all-the-units)
    - [Q20. Someone claims a unit and never pays.](#q20-someone-claims-a-unit-and-never-pays)
    - [Q21. The payment is slow, and the claim's five minutes run out.](#q21-the-payment-is-slow-and-the-claims-five-minutes-run-out)
    - [Q22. What happens when the sale ends?](#q22-what-happens-when-the-sale-ends)
    - [Q23. How would you run a flash sale at real scale?](#q23-how-would-you-run-a-flash-sale-at-real-scale)
    - [Q24. Why an outbox? Why not publish to Kafka after committing?](#q24-why-an-outbox-why-not-publish-to-kafka-after-committing)
    - [Q25. At-least-once means duplicates. How is a parcel never charged twice?](#q25-at-least-once-means-duplicates-how-is-a-parcel-never-charged-twice)
    - [Q26. Why must one order's events stay in order, and how?](#q26-why-must-one-orders-events-stay-in-order-and-how)
    - [Q27. The message bus is down for an hour.](#q27-the-message-bus-is-down-for-an-hour)
    - [Q28. How do you know the books balance?](#q28-how-do-you-know-the-books-balance)
    - [Q29. A customer cancels at the moment the warehouse starts packing.](#q29-a-customer-cancels-at-the-moment-the-warehouse-starts-packing)
    - [Q30. How is a split order charged?](#q30-how-is-a-split-order-charged)
    - [Q31. The card hold expires before the last parcel ships.](#q31-the-card-hold-expires-before-the-last-parcel-ships)
    - [Q32. How do returns and refunds work, and what about returning something that was never paid for?](#q32-how-do-returns-and-refunds-work-and-what-about-returning-something-that-was-never-paid-for)
    - [Q33. A customer cancels items, and the order drops below the free-shipping threshold.](#q33-a-customer-cancels-items-and-the-order-drops-below-the-free-shipping-threshold)
    - [Q34. How does this map to a real system at scale?](#q34-how-does-this-map-to-a-real-system-at-scale)
    - [Q35. What would you add next?](#q35-what-would-you-add-next)
23. [Complexity](#23-complexity)
24. [Interview Plan (60-90 min)](#24-interview-plan-60-90-min)
25. [Project Structure and How to Run](#25-project-structure-and-how-to-run)

---

## 1. Problem Statement

An online shop sells products stocked in several warehouses.
- **Catalog.** Products have a price that can change at any time.
- **Inventory.** Each warehouse has stock of each product. A unit is on the shelf, held for a checkout, or set aside for a flash sale.
- **Checkout.** A shopper checks out a cart: products, quantities, the prices they saw, and an address. The shop holds the stock, authorizes the card for the total, and places the order. It never sells a unit twice, never places two orders for one checkout, and never charges a card without an order.
- **Flash sales.** At a set time, a fixed number of units of one product go on sale at a low price, with a limit per customer. Thousands of buyers arrive at once.
- **Fulfilment.** An order ships as one parcel per warehouse. Parcels are packed, shipped and delivered, and the card is charged for each parcel when it ships.
- **Changes.** Customers cancel items before packing starts and return delivered items within 30 days. Warehouses sometimes cannot find an item.
- **Other systems.** Payments, notifications and the sales ledger react to what happens to orders.

## 2. Clarifying Questions

| Question | Assumption |
|---|---|
| Warehouses? | A few (three in the tests and demo), each with a location. Distances are great-circle kilometres. |
| Which warehouse ships what? | A strategy decides. The default sends the fewest parcels, then the shortest total distance. The other sends each item from the nearest warehouse that has it. One product may come from two warehouses when neither has enough. |
| How long is stock held during checkout? | 15 minutes, renewed before every attempt to authorize the card. A sweeper reclaims holds whose time has come; until then they still count (lazy expiry). |
| Prices? | Whole cents. The cart carries the price the shopper saw. If the price has gone up, checkout is refused with the new prices; if it went down, the lower price is charged. An order keeps its prices. |
| Quantities? | 1 to 10 of each product per order, each product once. |
| Shipping? | 5.99, free from 35.00 of goods. Decided at checkout and charged with the first parcel that ships. |
| Payment? | Authorize the total at checkout (a hold on the card). Capture each parcel's amount when it ships, release the rest when nothing more will ship, refund returns. The provider is idempotent per key and can time out. |
| A provider that times out? | Checkout answers "pending". The recovery job asks again with the same key, up to 3 attempts, then gives up, frees the stock and voids any hold. |
| Flash sale? | One product, a price, a start and an end, a number of units and a limit per customer. A claim keeps one unit for 5 minutes, and the buyer checks out with it. Each customer gets 3 attempts at once, then one a second. |
| Cancellation? | Items in parcels the warehouse has not started packing. |
| Returns? | Delivered items, within 30 days of their parcel's delivery. Resellable items go back on the shelf of the warehouse that sent them. The refund is the unit price; shipping is not refunded. |
| Events? | Every order change appends an event to an outbox in the same step. A relay publishes the events to a bus, where payments, notifications and a sales ledger each sit behind an inbox. |
| Out of scope | Search and browsing, carts and promotions (the [shopping-cart-system](../shopping-cart-system/) module covers carts, offers and coupons), tax, currencies, accounts and addresses, fraud checks, backorders and preorders, carriers, re-authorizing expired holds. Discussed in the Q&A. |

## 3. Requirements

**Functional**
- Inventory:
  - warehouses, receiving stock, and stock per warehouse (on hand, reserved, available);
  - reserve every line of a checkout or none, renew, commit, release;
  - ship, release or write off units of a placed order, and top it up from other warehouses;
  - expire holds; set units aside as a pool for a sale.
- Allocation: split lines over warehouses with a strategy (fewest parcels, nearest first).
- Checkout:
  - validate and price the cart, refusing rises and honouring drops;
  - hold the stock, authorize the card, place the order;
  - retry safely with a key; answer "pending" when the provider does not answer;
  - recover sagas nobody is driving; compensate failures.
- Flash sales: schedule (setting units aside), claim (rate limit, opening hours, limit per customer), check out with a claim at the sale price, expire unpaid claims, end the sale.
- Orders:
  - parcels per warehouse: pick, ship (and capture), deliver;
  - cancel items or the whole order before packing; report missing items while packing;
  - return within the window, receive returns, refund.
- Events: a transactional outbox, a relay, inboxes, and three consumers (payments, notifications, sales ledger).
- Reading: stock, reservations, sagas with their history, orders with lines, parcels and returns, sales and claims, and a consistency check.

**Non-functional**
- **Never oversell.** Units held never exceed units on hand, for any product in any warehouse, however many requests run at once. A flash sale never hands out more claims than units.
- **One order per checkout, one charge per parcel.** Retries, the recovery job and redelivered events never double anything.
- **Never guess a payment.** An unknown outcome stays pending until the provider answers.
- **Every checkout ends.** A crash at any step is finished or undone.
- **No lost or reordered events.** Each order's events reach every consumer once, in order, through bus outages and relay crashes.
- **No deadlocks.** Locks are taken in one order; the concurrent tests run under a timeout.
- **The books balance.** `Shop.check()` recomputes every invariant and finds nothing wrong.

## 4. Use Case Diagram

```mermaid
flowchart LR
    shopper(("Shopper"))
    fan(("Flash-sale fan"))
    staff(("Warehouse staff"))
    ops(("Operations"))
    jobs(("Background jobs"))
    provider(("Card provider"))

    subgraph shop["E-commerce website"]
        uc1["Check out a cart"]
        uc2["Retry a checkout"]
        uc3["Claim a flash-sale unit"]
        uc4["Check out with a claim"]
        uc5["Cancel items"]
        uc6["Return items"]
        uc7["Pick, pack and ship a parcel"]
        uc8["Report a missing item"]
        uc9["Receive a return"]
        uc10["Receive stock, schedule a sale"]
        uc11["Expire holds and claims, end sales"]
        uc12["Recover stuck checkouts"]
        uc13["Publish events to consumers"]
        uc14["Authorize, capture, void, refund"]
    end

    shopper --> uc1 & uc2 & uc5 & uc6
    fan --> uc3 & uc4
    staff --> uc7 & uc8 & uc9
    ops --> uc10
    jobs --> uc11 & uc12 & uc13
    uc1 & uc4 & uc12 -. "authorize or void" .-> uc14
    uc13 -. "capture, void, refund" .-> uc14
    uc14 --- provider
```

## 5. Core Entities

| Entity | What it is |
|---|---|
| `Product` | A sku, a title and a price, kept in the `Catalog`. |
| `Warehouse` | An id, a name and a location. |
| Stock level | One product in one warehouse: units on hand and units reserved. Available = on hand − reserved. |
| Reservation | Units held for one checkout, or for a sale's pool, at named warehouses. ACTIVE with an expiry, COMMITTED once the order is placed, RELEASED or EXPIRED. A checkout with a flash-sale claim also carries a pending take of one pool unit, which joins it on commit. |
| `AllocationStrategy` | Splits lines over warehouses: `FewestShipments` or `NearestFirst`. |
| Saga | One checkout: the request and its fingerprint, the state and its history, the priced lines, the total, the authorization id and the number of attempts. |
| `FlashSale` | A sale's terms. The service adds its pool id and a `ShardedCounter` of unclaimed units. |
| Claim | One unit kept for one customer for 5 minutes: ACTIVE, CHECKING_OUT (by one checkout), SPENT or EXPIRED. |
| Order | Lines (price, quantity, cancelled, returned), parcels, returns, money (captured, refunded, unpaid) and a version for its events. |
| Parcel | Items from one warehouse: PENDING, PICKING, SHIPPED, DELIVERED or CANCELLED, with its amount and its capture id or failure. |
| Return | Units of one product coming back from named parcels: REQUESTED, RECEIVED, REFUNDED, with the amount refunded and the amount forgiven. |
| `OutboxEvent` | An id, the aggregate (an order or a checkout), its version, the payload (a `DomainEvent`) and the time. |
| `Inbox` | The last version one consumer handled for each aggregate. |

## 6. Class Diagram

```mermaid
classDiagram
    class Shop {
        +catalog Catalog
        +inventory InventoryService
        +flashSales FlashSaleService
        +checkout CheckoutService
        +orders OrderService
        +outbox Outbox
        +relay OutboxRelay
        +ledger SalesLedger
        +tick()
        +check() List~String~
    }
    class InventoryService {
        +reserve(id, lines, shipTo, hold, pending) ReservationView
        +renew(id, hold) ReservationView
        +commit(id) ReservationView
        +release(id) boolean
        +ship(id, sku, warehouse, units)
        +releaseUnits(id, sku, warehouse, units)
        +writeOff(id, sku, warehouse, units)
        +topUp(id, sku, units, shipTo, excluded) List~Allocation~
        +reservePool(poolId, sku, units)
        +releaseFromPool(poolId, units)
        +expireReservations() int
    }
    class AllocationStrategy {
        <<interface>>
        +allocate(lines, stock, shipTo) Optional
    }
    class FewestShipments {
        -exactLimit int
    }
    class NearestFirst
    class CheckoutService {
        +checkout(request) CheckoutResult
        +recover() int
        +saga(checkoutId) SagaView
    }
    class Saga {
        state SagaState
        fingerprint String
        driving ReentrantLock
        attempts int
        authorizationId String
    }
    class FlashSaleService {
        +schedule(sale) SaleView
        +claim(saleId, customerId) ClaimView
        +beginCheckout(claimId, customerId, checkoutId) ClaimView
        +abortCheckout(claimId, checkoutId)
        +completeCheckout(claimId, checkoutId)
        +expireClaims() int
        +closeEndedSales() int
    }
    class ShardedCounter {
        +tryTake(startShard) int
        +giveBack(shard)
        +drain() int
    }
    class TokenBucket {
        +tryTake(now) boolean
    }
    class OrderService {
        +place(newOrder) OrderView
        +startPicking(parcelId) ShipmentView
        +ship(parcelId, tracking) ShipmentView
        +deliver(parcelId) ShipmentView
        +reportMissing(parcelId, sku, units) OrderView
        +cancel(orderId, sku, units) OrderView
        +cancelAll(orderId) OrderView
        +requestReturn(orderId, sku, units, reason) ReturnView
        +receiveReturn(returnId, resellable) ReturnView
        +recordCapture(orderId, parcelId, captureId)
        +recordCaptureFailure(orderId, parcelId, reason)
        +refundDue(orderId, returnId) Money
        +recordRefund(orderId, returnId)
    }
    class Outbox {
        +append(aggregateId, version, event) OutboxEvent
        +pending() List~OutboxEvent~
    }
    class OutboxRelay {
        +publishPending() int
    }
    class MessageBus {
        <<interface>>
        +publish(event)
    }
    class EventHandler {
        <<interface>>
        +handle(event)
    }
    class Inbox {
        -versions Map
        +handle(event)
    }
    class PaymentHandler
    class NotificationHandler
    class SalesLedger
    class PaymentGateway {
        <<interface>>
        +authorize(key, customerId, amount) Authorization
        +capture(key, authorizationId, amount) Capture
        +voidAuthorization(key, authorizationId)
        +refund(key, authorizationId, amount)
    }
    class DomainEvent {
        <<sealed interface>>
    }

    Shop *-- InventoryService
    Shop *-- FlashSaleService
    Shop *-- CheckoutService
    Shop *-- OrderService
    Shop *-- Outbox
    Shop *-- OutboxRelay
    InventoryService --> AllocationStrategy
    AllocationStrategy <|.. FewestShipments
    AllocationStrategy <|.. NearestFirst
    CheckoutService *-- Saga
    CheckoutService --> InventoryService
    CheckoutService --> FlashSaleService
    CheckoutService --> PaymentGateway
    CheckoutService --> OrderService
    FlashSaleService *-- ShardedCounter
    FlashSaleService *-- TokenBucket
    FlashSaleService --> InventoryService
    OrderService --> InventoryService
    OrderService --> Outbox
    Outbox o-- DomainEvent
    OutboxRelay --> Outbox
    OutboxRelay --> MessageBus
    MessageBus ..> Inbox : delivers to
    EventHandler <|.. Inbox
    Inbox --> EventHandler : wraps one consumer
    EventHandler <|.. PaymentHandler
    EventHandler <|.. NotificationHandler
    EventHandler <|.. SalesLedger
    PaymentHandler --> PaymentGateway
    PaymentHandler --> OrderService
```

## 7. Sequence Diagram: The Checkout Saga

```mermaid
sequenceDiagram
    autonumber
    actor S as Shopper
    participant C as CheckoutService
    participant I as InventoryService
    participant P as Card provider
    participant O as OrderService
    participant X as Outbox

    S->>C: checkout(key k-1, cart with seen prices)
    C->>C: putIfAbsent saga k-1, compare fingerprints, take its driving lock
    C->>C: price every line (refuse rises, honour drops)
    C->>I: reserve(k-1, lines, shipTo, 15 min)
    I->>I: lock the products in sku order, allocate, hold every line or none
    I-->>C: 2 LAMP from EAST, 1 MUG from EAST
    Note over C: RESERVED, then AUTHORIZING
    C->>I: renew(k-1), so the hold outlives the call
    C->>P: authorize(auth-k-1, 59.97)
    alt approved
        P-->>C: AUTH-1
        Note over C: AUTHORIZED, the pivot: from here the saga only moves forward
        C->>I: commit(k-1)
        C->>O: place(order for k-1)
        O->>X: OrderPlaced O-1001 v1, under the order lock
        Note over C: CONFIRMED
        C-->>S: CONFIRMED, order O-1001
    else declined
        P-->>C: declined (insufficient funds)
        C->>I: release(k-1)
        Note over C: COMPENSATING, then FAILED
        C-->>S: PaymentDeclinedException
    else no answer
        P--xC: timeout
        C-->>S: PENDING, we will email you
        Note over C: the recovery job asks again with auth-k-1 after a minute, at most 3 attempts in all
    end
```

## 8. Sequence Diagram: A Flash-Sale Claim, Then Checkout

```mermaid
sequenceDiagram
    autonumber
    actor F as Fan
    participant FS as FlashSaleService
    participant B as TokenBucket
    participant SC as ShardedCounter
    participant C as CheckoutService
    participant I as InventoryService

    Note over FS,I: schedule() calls reservePool(sale-drop, CONSOLE, 100): the units leave ordinary stock
    F->>FS: claim(drop, fan7)
    FS->>B: tryTake(now)
    B-->>FS: allowed (3 at once, then 1 a second)
    FS->>FS: sale open? sold out? limit per customer (atomic compute)
    FS->>SC: tryTake(random shard)
    SC-->>FS: shard 5 (compare-and-set, no lock)
    FS-->>F: claim C42, valid for 5 minutes
    F->>C: checkout(key, no other lines, claim C42)
    C->>FS: beginCheckout(C42, fan7, key)
    FS->>FS: ACTIVE to CHECKING_OUT by compare-and-set, so it can no longer expire
    C->>I: reserve(key, other lines, shipTo, pending take of 1 from sale-drop)
    C->>C: authorize 299.00
    C->>I: commit(key) moves the unit from the pool into the order
    C->>FS: completeCheckout(C42, key), now SPENT
    C-->>F: CONFIRMED
    Note over FS: an ACTIVE claim older than 5 minutes is EXPIRED by the sweeper, and its unit goes back to its shard
```

## 9. Sequence Diagram: The Outbox, the Relay and an Inbox

```mermaid
sequenceDiagram
    autonumber
    participant O as OrderService
    participant X as Outbox
    participant R as OutboxRelay
    participant B as Message bus
    participant IP as Inbox (payments)
    participant P as PaymentHandler
    participant G as Card provider

    O->>X: ship: ShipmentShipped O-1001 v3, under the same lock as the change
    O->>X: nothing left to ship: PaymentHoldReleased O-1001 v4
    R->>X: pending()
    R->>B: publish v3
    B->>IP: v3
    IP->>IP: last handled v2, so v3 is next
    IP->>P: ShipmentShipped
    P->>G: capture(capture-O-1001-S1, AUTH-1, 38.47)
    G-->>P: CAP-1
    P->>O: recordCapture, which appends PaymentCaptured v5
    R->>X: markPublished(v3)
    R->>B: publish v4
    B->>IP: v4
    IP->>P: PaymentHoldReleased
    P->>G: void(void-O-1001, AUTH-1)
    Note over R,B: if a publish fails, O-1001's later events wait while other orders carry on
    Note over R,IP: if the relay dies before markPublished, v3 goes out again and the inbox drops the copy
```

## 10. State Machine Diagrams

### A checkout saga

```mermaid
stateDiagram-v2
    [*] --> STARTED
    STARTED --> RESERVED: priced, stock held
    STARTED --> COMPENSATING: price rose, out of stock, bad claim, or recovered
    RESERVED --> AUTHORIZING: asking the provider
    RESERVED --> COMPENSATING: recovered (crashed before paying)
    AUTHORIZING --> AUTHORIZING: no answer (pending)
    AUTHORIZING --> AUTHORIZED: approved
    AUTHORIZING --> COMPENSATING: declined, 3 attempts unanswered, or stock gone
    AUTHORIZED --> CONFIRMED: stock committed, order placed
    AUTHORIZED --> COMPENSATING: stock gone while the payment was in doubt
    COMPENSATING --> COMPENSATING: provider silent, stock already back
    COMPENSATING --> FAILED: stock and claim back, any hold voided
    CONFIRMED --> [*]
    FAILED --> [*]
```

A request thread drives a saga as far as it can. A retry of the same request, or the recovery job, picks it up where it stopped. Both take the saga's `driving` lock, so only one of them moves it at a time.

### A reservation

```mermaid
stateDiagram-v2
    [*] --> ACTIVE: reserve, every line or none
    ACTIVE --> ACTIVE: renew
    ACTIVE --> COMMITTED: commit, pool units join
    ACTIVE --> RELEASED: release (compensation)
    ACTIVE --> EXPIRED: sweeper, at or after expiresAt
    EXPIRED --> ACTIVE: renew, if the stock is still there
    COMMITTED --> COMMITTED: ship, release, write off or top up units
    RELEASED --> [*]
```

### A flash-sale claim

```mermaid
stateDiagram-v2
    [*] --> ACTIVE: claim, one unit from a shard
    ACTIVE --> CHECKING_OUT: beginCheckout, stock reserved
    CHECKING_OUT --> ACTIVE: abortCheckout, declined or refused
    CHECKING_OUT --> SPENT: completeCheckout, order placed
    ACTIVE --> EXPIRED: sweeper after 5 minutes, unit back to the sale or, once it ended, to stock
    SPENT --> [*]
    EXPIRED --> [*]
```

### A parcel, and the order status derived from its parcels

```mermaid
stateDiagram-v2
    [*] --> PENDING: order placed
    PENDING --> PICKING: startPicking
    PENDING --> CANCELLED: every item cancelled
    PICKING --> CANCELLED: every item missing and not found elsewhere
    PICKING --> SHIPPED: ship, capture its amount
    SHIPPED --> DELIVERED: deliver, the return window opens
    DELIVERED --> [*]
    CANCELLED --> [*]
```

The order has no status of its own to keep in step. It is derived from its live (not cancelled) parcels: CANCELLED if there are none, DELIVERED if all are delivered, SHIPPED if all have left, PARTIALLY_SHIPPED if some have, otherwise CONFIRMED.

### A return

```mermaid
stateDiagram-v2
    [*] --> REQUESTED: requestReturn, delivered and within 30 days
    REQUESTED --> RECEIVED: receiveReturn, restocked if resellable
    RECEIVED --> REFUNDED: payment consumer refunds what was charged and forgives what was not
    REFUNDED --> [*]
```

## 11. Activity Diagram: Choosing Warehouses

```mermaid
flowchart TD
    a["Lines, and the free stock of every warehouse that has any of them"] --> b["Candidates: those warehouses, nearest first"]
    b --> c{"At most 12 candidates?"}
    c -- "yes" --> d["Try every subset and keep those that can fill every line in full"]
    d --> e["Choose the fewest warehouses, then the least total distance"]
    c -- "no" --> f["Greedy: keep adding the warehouse that covers the most units still missing"]
    e --> g{"Any cover?"}
    f --> g
    g -- "no" --> h["Out of stock: name every short line"]
    g -- "yes" --> i["Within the chosen set, fill each line nearest first"]
    i --> j["Allocations: units of each product from each warehouse"]
    j --> k["Hold them all, still under the product locks"]
```

## 12. Inventory and Allocation in Detail

### Stock levels and reservations

Each product has one lock and a level per warehouse: units on hand and units reserved. Every change to a product happens under its lock, and a change to several products takes their locks in sku order.

| Operation | What it does |
|---|---|
| `reserve(id, lines, shipTo, hold, pending)` | Allocates the lines with the strategy and holds every unit, or throws `OutOfStockException` naming every short line ("Not enough stock: HEADSET (2 wanted, 1 left), CHAIR (4 wanted, 3 left)"). Calling it again for a live reservation returns it unchanged, which makes the saga step repeatable. |
| `renew(id, hold)` | Extends an active hold. An expired one is allocated again if the stock is still there, or refused with `OutOfStockException`. |
| `commit(id)` | The order is placed: the hold stops expiring, and a pending pool unit moves in. Throws `ReservationExpiredException` if the sweeper got there first. |
| `release(id)` | Compensation: every unit goes back. |
| `ship`, `releaseUnits`, `writeOff` | Change a committed reservation: shipping and writing off take units off the shelf as well; releasing (a cancellation) only frees them. |
| `topUp(id, sku, units, shipTo, excluded)` | Adds units of a product from other warehouses to a placed order, for items the picker could not find. |
| `expireReservations()` | The sweeper: an active hold whose time has come (`now >= expiresAt`) gives its units back. |

### Lazy expiry

A hold whose time has passed still counts until the sweeper reclaims it. A checkout committing a second late still succeeds; one committing after the sweep is refused, and can `renew` to hold the units again if nobody has taken them. The sweeper and `commit` both work under the product locks, so whichever comes first wins and the other sees its result.

The alternative is to treat a hold as gone the moment its time passes, on every read. Then "available" depends on the clock as well as the data, every read must filter, and a commit can find its own units half-expired. A single writer that turns ACTIVE into EXPIRED keeps the data the only truth. The price is that stock comes back up to one sweep later. Production indexes holds by expiry so the sweeper only reads the ones that are due.

### Pools for flash sales

`reservePool` holds units under a reservation with no expiry, so ordinary checkouts cannot take them. `releaseFromPool` gives units back to ordinary stock. A flash-sale checkout reserves its other lines as usual and carries a `PoolTake`: one unit that moves from the pool into its reservation when it commits, so the unit is never in ordinary stock at any moment.

### Allocation strategies

| | `NearestFirst` | `FewestShipments` (default) |
|---|---|---|
| Rule | Each unit from the nearest warehouse that has it | The fewest warehouses that can fill every line, then the least total distance; within them, nearest first |
| Seattle: a lamp (Reno, Newark) and a cable (Newark) | Lamp from Reno, cable from Newark: two parcels | Both from Newark: one parcel |
| Cost | O(L × W log W) | Exact: O(2^W × L), for W ≤ 12 (4,096 subsets). Greedy beyond: O(W² × L) |

Choosing the fewest warehouses is **set cover**, which is NP-hard. With a dozen candidate warehouses, trying every subset is instant, so the default does that. Beyond twelve it uses the greedy rule: keep adding the warehouse that covers the most units still missing. Greedy is within a factor of ln(n) of the best, and can be worse than the best on simple cases. In the test (and demo), BIG has products A to D, LEFT has A, C and E, RIGHT has B, D and F, and the order wants A to F. Greedy takes BIG first, because it covers four, and still needs both others: three parcels. The exact search finds LEFT and RIGHT: two.

A line may split across warehouses: Austin orders three chairs; Dallas has two and Newark one, so the order ships as two parcels. If the warehouses together do not have enough, nothing is held.

## 13. Checkout, Payments and Recovery in Detail

### One saga per checkout key

The client creates a key for each checkout attempt (such as a UUID made when the checkout page opens) and sends it with every retry.
- `sagas.putIfAbsent(key, ...)` makes one saga per key.
- A fingerprint of the request (customer, address, products, quantities, seen prices, claim) must match. "Checkout k-same was already used for a different order" stops a buggy client from reusing a key for another cart.
- Duplicate requests wait for the saga's `driving` lock, then see the state the first one reached, and return the same result. The demo sends one checkout five times at once: one order, one card hold.
- Every step can be repeated: the reservation is keyed by checkout id, the provider by `auth-<checkout>`, the order by checkout id, the void by `void-<checkout>`. So a retry after a crash simply runs the saga again from where it stopped.

### Pricing

Each line carries the price the shopper saw. A higher current price stops the checkout with `PriceChangedException`, which carries the new prices for the client to show. A lower one is charged. The priced lines are frozen into the order, so later price changes never touch it.

### Authorize now, capture when it ships

Checkout only authorizes: the provider places a hold on the card for the total. Each parcel is captured when it ships, and the rest of the hold is released when nothing more will ship.
- The customer is charged for what was sent. Card networks in many places expect exactly that.
- Cancelling before shipping costs nothing: the hold is released, with no refund to process.
- A split order is charged parcel by parcel, and the shipping fee goes with the first parcel that ships.

### A payment in doubt

A timeout can mean the provider never got the request, or acted on it and the answer was lost. The saga never guesses:
1. Before each attempt, the reservation is renewed, so the stock outlives the call.
2. With no answer, checkout returns PENDING: "We are confirming your payment and will email you when the order is placed". The stock stays held.
3. A minute later the recovery job sends the same request with the same key. A provider that acted the first time returns its first answer, so there is still one hold. The demo shows "CONFIRMED after 2 attempts, 1 hold placed".
4. If the sweeper took the stock while the payment was in doubt, the renewal holds it again. If someone else bought it meanwhile, the checkout fails with "Sold out while your payment was being confirmed ..." and the hold is voided.
5. After three unanswered attempts, the saga gives up. The stock is released at once. The hold, if one exists, must still be voided, but its id was never received. So the saga sends the authorize request again, with the same key: the provider returns the hold's id (or, if it never saw the request, places a hold that is voided at once). While the provider stays silent, the saga waits in COMPENSATING with its stock already back, and the recovery job tries again.
6. A shopper who was told "pending" learns the outcome from an email: "Order O-1008 is placed", or a `CheckoutFailed` event's "Your checkout ... did not go through".

### The recovery job

`recover()` runs every few seconds. It takes over sagas that nobody has moved for a minute (`recoverAfter`) and that no thread is driving (`tryLock` on the `driving` lock).
- **STARTED or RESERVED: undo.** The request thread crashed before asking for money. The shopper saw an error, so charging them later would be a surprise. The stock and any claim go back, and the shopper is told.
- **AUTHORIZING: ask again** with the same key.
- **AUTHORIZED: finish.** The card is authorized; committing the stock and placing the order are local steps that can be repeated.
- **COMPENSATING: finish the undo** (void the hold once the provider answers).

### The pivot

Before the authorization, every failure is undone. After it, the saga moves forward: committing stock and placing an order cannot fail for business reasons, and can be retried until they succeed. The one way back is stock that vanished during a long doubt, and then the authorization is voided. Choosing the pivot this way keeps compensation cheap: nothing that needs a refund ever has to be undone.

## 14. Flash Sales in Detail

### Set aside, then claim, then check out

1. **Schedule.** `reservePool` sets the sale's units aside, so the sale can never sell more than exists and ordinary buyers cannot take them. A sale bigger than the free stock is refused.
2. **Claim.** A fan asks for one unit. Claims are cheap and lock-free, so they absorb the rush.
3. **Check out.** The fan checks out with the claim through the normal saga, at the sale price, with ordinary items alongside if they like. Only as many checkouts as units reach payment and the database.

### The claim, cheapest check first

| Check | Mechanism | Refusal |
|---|---|---|
| Rate limit | A `TokenBucket` per customer: 3 at once, then one a second | "Too many attempts; please wait a moment and try again" |
| Opening hours | start ≤ now < end | "The sale starts at 2026-12-01 10:00 UTC" / "The sale has ended" |
| Sold out, fast path | `ShardedCounter.isEmpty()`, no bookkeeping | "Sold out for now: unpaid claims expire after a few minutes, so units may come back" |
| Limit per customer | `ConcurrentHashMap.compute` on (sale, customer), atomic per key | "The limit is 1 per customer, and you already have 1" |
| Take a unit | Compare-and-set on a random shard, then the next ones | Sold out (and the per-customer count is given back) |

In the demo, Mo taps Buy ten times at once: the bucket lets three through, one claims a unit, two hit the limit, and seven are told to wait. Then 2,000 fans rush the remaining 99 units: exactly 99 claims.

### The sharded counter

`ShardedCounter` splits the unclaimed units over 8 slots of an `AtomicIntegerArray`. A claim starts at a random slot and takes a unit with compare-and-set, moving to the next slot when one is empty. A unit given back returns to the slot it came from.
- One lock would queue 2,000 threads behind each other.
- One `AtomicInteger` is correct, but every thread fights over one cache line, and compare-and-set retries grow with contention.
- Slots spread the fight. The count stays exact, because each unit is taken from exactly one slot by exactly one successful compare-and-set.
- `total()` adds the slots up without a snapshot, so it is only for display and for the scrubber when the shop is quiet.

### A claim's life

- A claim is ACTIVE for 5 minutes. Unpaid, it expires: the sweeper flips it to EXPIRED by compare-and-set, gives back the customer's count, and returns the unit to its slot. In the demo, 40 of 100 claimants walk away and 40 latecomers get their units.
- Checkout marks it CHECKING_OUT when it reserves stock, not when the card is charged. The sweeper only expires ACTIVE claims, so a slow payment never loses its unit.
- A failed checkout (a declined card, say) sets it back to ACTIVE: the fan can try another card before it expires.
- An order placed marks it SPENT. Spent claims still count towards the limit per customer.
- Status and owning checkout are one immutable `Holding(status, checkoutId)` in an `AtomicReference`, so they always change together and only the checkout using a claim can abort or complete it.

### The end of a sale

`closeEndedSales()` marks the sale ended and drains its slots under the sale's monitor, then gives those units back to ordinary stock. Claims still open keep their units. When one expires later, `giveBack` sees the sale has ended (under the same monitor) and returns its unit to ordinary stock instead of to a slot. The scrubber checks the invariant for every sale: **units in the pool = unclaimed units + units held by ACTIVE or CHECKING_OUT claims**.

## 15. Orders, Events and Money in Detail

### Parcels, shipping and capture

An order gets one parcel per warehouse in its reservation (O-1001-S1, O-1001-S2, ...).
- `startPicking`: PENDING → PICKING. From now on its items cannot be cancelled.
- `ship`: the parcel's units leave the shelf and the reservation. Its amount is its items, plus the shipping fee if it is the order's first parcel to ship. `ShipmentShipped` carries the amount and the authorization id.
- The payment consumer captures with the key `capture-<parcel>`. Success is recorded on the parcel (`PaymentCaptured`: "You were charged 38.47 for parcel ..."). Failure, such as an expired hold, is recorded as owed (`PaymentFailed`: "We could not charge 149.00 for parcel ... (the authorization expired); please update your card").
- When no parcel is waiting any more (all shipped or cancelled), the order appends `PaymentHoldReleased`, and the consumer voids what is left of the hold with the key `void-<order>`. Because the release comes after the captures in the order's event stream, it can never overtake them.

### Cancellation

Customers cancel units, or everything, in parcels that are still PENDING. Units come off the last parcel first, go back to the shelf, and the order's events say what was cancelled. Cancelling everything that is left releases the hold. `cancel` and `startPicking` both take the order's lock, so when a customer cancels at the moment packing starts, exactly one of them wins, every time (20 out of 20 in the demo).

### Missing items (short picks)

`reportMissing(parcel, sku, units)` is for a picker who cannot find units of a parcel being packed:
1. The units are written off: they were never really on the shelf.
2. The same number is looked for in the other warehouses, using the allocation strategy. Found units join a parcel there that has not been started, or a new parcel ("1 x LAMP could not be found in Newark; it now comes in parcel O-1097-S2").
3. Whatever cannot be found anywhere is cancelled by the shop: never charged, and the customer is told ("Sorry: we could not find 1 x HEADSET for order O-1004, so it was cancelled and you will not be charged for it"). Shipping promised free stays free.

### Returns and refunds

- `requestReturn` accepts delivered units within 30 days of their parcel's delivery, taken from the newest parcels first. Each parcel counts what is already being returned, so the same unit cannot be returned twice.
- `receiveReturn` puts resellable units back on the shelf of the warehouse that sent them; damaged ones are not restocked. Scanning a return twice changes nothing.
- The payment consumer settles the money. It refunds the units from parcels that were charged (key `refund-<return>`), and forgives the units from parcels whose charge failed: they come off what the customer owes, because refunding money that never arrived would be refused. Events of one order arrive in order, so by the time the return is handled, every parcel's capture has succeeded or failed. "Return O-1002-R1 is settled: 149.00 is taken off what you owe".

### The transactional outbox

Every change to an order appends its event to the outbox under the order's lock, with the order's next version. The change and its event are one step: there is no moment where the order changed and the event was lost, or the event went out for a change that did not happen. In production, the outbox is a table written in the same database transaction.

The relay publishes pending events in order.
- If the bus refuses an event, that order's later events wait for the next run, while other orders' events carry on. So one order's events are never reordered.
- It marks an event published only after the bus accepted it. A relay that dies in between publishes it again: delivery is **at least once**.

Each consumer sits behind an `Inbox` that remembers the last version it handled for each order.
- An old or repeated version is a duplicate and is ignored (the demo's relay crash: 3 consumers ignore the copy).
- The next version is handled, and then recorded.
- A version that skips ahead is refused, so the relay delivers it again later.

A consumer that crashes after acting but before recording sees the event again, which is why the effects themselves are idempotent too (payment keys) or harmless (an email at most twice).

## 16. Data Flow Diagram: Stock, Checkout, Orders and Money

```mermaid
flowchart LR
    shopper(["Shopper"]) -- "cart, key, seen prices" --> checkout["Checkout saga"]
    fan(["Fan"]) -- "claim" --> sales["Flash sales"]
    sales -- "claim id" --> fan
    catalog[("Catalog")] -- "current prices" --> checkout
    checkout -- "reserve, renew, commit, release" --> inventory[("Stock levels and reservations")]
    sales -- "set aside, give back" --> inventory
    checkout -- "begin, abort, complete a claim" --> sales
    checkout -- "authorize, void" --> provider(["Card provider"])
    checkout -- "new order" --> orders[("Orders, parcels, returns")]
    staff(["Warehouse"]) -- "pick, ship, deliver, missing, returns" --> orders
    orders -- "ship, release, write off, top up, restock" --> inventory
    orders -- "events with versions" --> outbox[("Outbox")]
    checkout -- "CheckoutFailed" --> outbox
    outbox --> relay["Relay"]
    relay --> bus{{"Message bus"}}
    bus --> inP["Inbox: payments"] --> pay["Payment handler"]
    bus --> inN["Inbox: notifications"] --> mail["Emails"]
    bus --> inL["Inbox: sales ledger"] --> ledger[("Net units sold")]
    pay -- "capture, void, refund" --> provider
    pay -- "captured, failed, refunded" --> orders
    jobs(["Background jobs"]) -- "sweep holds and claims, end sales, recover sagas, run the relay" --> checkout
```

## 17. Design Patterns, Principles and Best Practices

### Design patterns

| Pattern | Where | Why it fits here |
|---|---|---|
| **Facade** | `Shop` | One object wires the services and offers `tick()` (the background jobs) and `check()` (every scrubber). |
| **Builder** | `Shop.Builder` | Production defaults, with seams for tests: the allocation strategy, saga hooks, a bus wrapper, an after-publish hook. |
| **Strategy** | `AllocationStrategy`: `FewestShipments`, `NearestFirst` | The business can change how orders are split without touching reservations. |
| **Saga (orchestrated)** | `CheckoutService` | Stock and money live in different systems that share no transaction; one orchestrator shows the whole flow and its state. |
| **Compensating transaction** | `compensate()` | Releases the stock, gives back the claim and voids the hold, each safely repeatable. |
| **Idempotency key** | Checkout keys; provider keys `auth-`, `capture-`, `void-`, `refund-`; one order per checkout | Clients, relays and recovery all retry; nothing happens twice. |
| **Reserve, then confirm** | Reservations: ACTIVE, then COMMITTED | Stock is safe while the card is authorized, and abandoned checkouts give it back. |
| **Transactional outbox** | `Outbox`, appended under the order lock | A change and its event always go together. |
| **Inbox (idempotent consumer)** | `Inbox` | Turns at-least-once delivery into effectively-once handling, and catches gaps. |
| **State machine** | `SagaState`, `ReservationStatus`, `ClaimStatus`, `ShipmentStatus`, `ReturnStatus` | Each change checks the current state, so paying twice, cancelling a packed parcel or returning undelivered items is refused. |
| **Ordered locking** | Product locks in sku order; an order's lock before product locks | Changes across products are atomic, without deadlocks. |
| **Sharded counter (striping)** | `ShardedCounter` | A flash sale's hot counter spread over slots. |
| **Token bucket** | `TokenBucket` | Rate limiting with bursts. |
| **Compare-and-set state** | `Claim.holding`, an `AtomicReference<Holding>` | Status and owner change together, without locks. |
| **Sealed hierarchy with pattern matching** | `DomainEvent` and the handlers' `switch` | Each consumer states which events it cares about, by type. |
| **Scrubber (reconciliation)** | `check()` on every service | Recomputes every invariant from the data, as real shops reconcile stock and payments. |
| **Value objects** | `Money`, `Location`, `Allocation`, events and views | Immutable, so they cross threads safely. |

### Principles

| Principle | How it shows up | Why |
|---|---|---|
| **Single responsibility** | Inventory knows units, not orders; checkout knows the saga, not parcels; orders know parcels and owed money, not providers; the payment handler moves money; flash sales know claims. | Each part is tested alone (14 component tests) and together (45 service tests). |
| **Open/closed** | A new allocation rule is a new strategy; a new consumer is a new handler behind a new inbox. | Fulfilment policy and downstream systems change often. |
| **Dependency inversion** | `Clock`, `PaymentGateway`, `Notifier`, `MessageBus` are injected. | Timeouts, crashes, outages and expiry are deterministic in tests. |
| **Never hold a shared lock across I/O** | The provider is called holding only the one saga's lock (checkout) or no order or product lock at all (payment handler). | A slow provider cannot freeze a product or an order. |
| **Never guess** | Unknown payment outcomes stay pending and are asked again. | Both wrong guesses cost real money. |
| **Design for failure** | Every step is repeatable; every saga is finished or undone; every event is redelivered until handled. | Crashes and timeouts are normal at scale. |
| **Fail fast, with reasons** | Validation at the edge; messages such as "Only 1 CHAIR in order O-1002 can still be cancelled; the rest is being packed or has shipped". | Bad input stops early, with a sentence the app can show. |

### Best practices

| Practice | Where | Why |
|---|---|---|
| Money as whole cents | `Money`; `Money.of("1.005")` is refused | No floating-point drift; totals always add up. |
| Keys derived from business ids | `auth-<checkout>`, `capture-<parcel>`, `void-<order>`, `refund-<return>` | A retry after a crash rebuilds the same key, unlike a random one. |
| Versions per aggregate on every event | `Outbox.append(order, ++version, ...)` | Consumers detect duplicates and gaps with one number. |
| A scrubber after every scenario | `assertThat(t.shop.check()).isEmpty()` in every test | Every test also proves the books still balance. |
| Fault injection through seams | `SagaHooks.crashOnce`, `FlakyBus`, a provider that times out before or after acting, an after-publish crash | Crashes and outages are tested, not hoped about. |
| Deterministic concurrency tests | Threads released by a latch, a one-minute timeout, seeded random | A deadlock fails the test instead of hanging it. |
| Messages written for people | Every `CommerceException` and notification | The app shows them as they are. |

## 18. Concurrency and Thread Safety

| Shared state | Protection | Guarantee (and test) |
|---|---|---|
| Stock levels and reservations | One `ReentrantLock` per product; several products locked in sku order | 16 shoppers, 1 headset: one order, fifteen refusals, nothing else held (`oneShopperGetsTheLastUnit`); every line or none (`reservationsAreAllOrNothing`). |
| A checkout saga | `putIfAbsent` per key; a `driving` lock per saga (requests `lock`, recovery `tryLock`); `volatile` state | 8 identical checkouts at once: one order, one hold (`aRetryReturnsTheSameOrder`). |
| An order | One `ReentrantLock` per order; its events appended under it | A cancellation racing the start of packing: exactly one wins (`cancellationAndPackingRaceCleanly`). |
| A flash sale's unclaimed units | `AtomicIntegerArray`, compare-and-set per slot | 400 buyers, 50 units: exactly 50 claims (`aFlashSaleNeverOversells`, `aShardedCounterNeverOversells`). |
| Limits per customer | `ConcurrentHashMap.compute` on (sale, customer) | Ten taps at once: one claim (`oneCustomerGetsOneUnitHoweverOftenTheyTap`). |
| Rate limits | A `TokenBucket` per customer, `synchronized` | Three at once, then one a second (`aTokenBucketLimitsBursts`). |
| A claim | `AtomicReference<Holding>`, changed by compare-and-set | The sweeper cannot expire a claim being checked out (`aClaimInCheckoutCannotExpire`). |
| A sale's end | The sale's monitor around `ended`, draining, and giving back | No unit is lost between the end of a sale and a late expiry (`theEndOfTheSaleReturnsUnits`). |
| The outbox and the relay | A concurrent outbox; `publishPending` is `synchronized`, one run at a time | Per-order order and at-least-once delivery (`theRelayKeepsEachAggregateInOrder`, `aRelayCrashMeansAtLeastOnce`). |
| An inbox | `synchronized`; the version map is only touched inside | Each event handled once per consumer (`aRepublishedEventIsHandledOnce`). |

**Lock order.** A saga's `driving` lock, then an order's lock, then product locks in sku order; a sale's monitor, then product locks.
- Checkout holds its saga's lock; inventory calls take product locks briefly; placing the order takes the new order's lock.
- Order operations (ship, cancel, missing items, returns) take the order's lock, then the products they touch.
- The payment handler calls the provider holding no order or product lock, then takes the order's lock to record the outcome.
- The inventory never calls back into orders, checkout or sales, so no lock is ever requested against this order. There is no cycle, so no deadlock; the concurrent tests would time out if there were.

**Why a lock per product.** All-or-nothing across a cart is easy to see: lock the products, check them all, hold them all. Independent products sell in parallel. A hot product serialises its buyers, which is why flash sales bypass this path with claims. Optimistic versions per stock row would also work (and do in production, as conditional updates).

**Why `ReentrantLock`.** Locks are taken in loops and released in reverse, `tryLock` lets recovery skip busy sagas, and either choice is safe with virtual threads (since JDK 24, `synchronized` no longer pins them).

**What the stress test checks.** Eight threads each run 150 random steps: checkouts (some with declined cards), flash-sale claims and checkouts, picking, shipping, deliveries, missing items, cancellations, returns, and sweeps with the clock moving. More than 40 orders must be placed, so the run means something. Afterwards:
- no worker stopped on an unexpected exception, and none deadlocked;
- `check()` finds nothing;
- units on the shelves = units received − shipped − written off + restocked, for every product;
- the sales ledger matches the orders unit for unit;
- the provider's captures and refunds match the orders', and every open card hold belongs to an order with parcels still to ship.

## 19. Edge Cases and Cross-Questions

| # | Interviewer asks | Answer | Test |
|---|---|---|---|
| 1 | 0.10 + 0.20? A price of 1.005? | 0.30 exactly; refused. | `moneyIsExact` |
| 2 | Which warehouse is nearest? | Great-circle distance, the same both ways. | `distancesAreGreatCircles` |
| 3 | Nearest warehouse or fewest parcels? | A strategy: nearest gives two parcels, fewest gives one. | `nearestFirstSplitsByDistance`, `fewestShipmentsPrefersOneParcel` |
| 4 | Does greedy set cover find the fewest warehouses? | Not always; exact search for up to 12 candidates. | `theExactSearchBeatsGreedy` |
| 5 | More units than any warehouse has? More than all of them? | Split over warehouses; refused. | `linesSplitOnlyWhenTheyMust` |
| 6 | One line of three is short? | Nothing is held, and every short line is named. | `reservationsAreAllOrNothing`, `outOfStockHoldsNothing` |
| 7 | A hold past its time, before the sweeper runs? | Still valid; after the sweep, commit is refused and renew holds again. | `holdsExpireLazily` |
| 8 | Can ordinary buyers take sale units? | No: they are set aside. | `poolsSetStockAside`, `saleUnitsAreSetAside` |
| 9 | Can the counter go below zero under threads? | No: exactly its units are handed out. | `aShardedCounterNeverOversells` |
| 10 | A burst of attempts? | Three, then one a second. | `aTokenBucketLimitsBursts` |
| 11 | The bus refuses one event? | That order's later events wait; others go on. | `theRelayKeepsEachAggregateInOrder` |
| 12 | A duplicate event, or one that skips a version? | Ignored; refused. | `theInboxDropsCopiesAndRefusesGaps` |
| 13 | The relay dies after publishing? | Published again; the copy is dropped. | `aRelayCrashMeansAtLeastOnce` |
| 14 | The normal checkout? | Held, authorized, placed, each step recorded. | `aCheckoutPlacesTheOrder` |
| 15 | Exactly 35.00 of goods? | Free shipping. | `shippingIsFreeFromTheThreshold` |
| 16 | No warehouse has everything? | Split into parcels. | `ordersShipFromTheFewestWarehouses` |
| 17 | The price rose, or fell? Do placed orders change? | Refused; honoured; no. | `pricesAreCheckedAgain` |
| 18 | Eight retries at once? | One order, one card hold. | `aRetryReturnsTheSameOrder` |
| 19 | The same key for another cart? | Refused. | `aKeyCannotBeReused` |
| 20 | Sixteen shoppers, one unit? | One order. | `oneShopperGetsTheLastUnit` |
| 21 | A declined card, then a retry? | Stock back at once; the same refusal. | `aDeclinedCardReleasesTheStock` |
| 22 | The provider acted but the answer was lost? | Pending; asked again with the same key; one hold. | `aPaymentInDoubtIsAskedAgainWithTheSameKey` |
| 23 | The provider never answers? | Given up after 3 attempts; stock freed at once; hold voided when it answers. | `aSilentProviderIsGivenUp` |
| 24 | The stock sold while the payment was in doubt? | That checkout fails, and its hold is voided. | `stockThatSoldOutWhilePayingFailsTheCheckout` |
| 25 | A crash after holding the stock? | Undone by recovery; the shopper is told. | `aCrashAfterReservingIsUndone` |
| 26 | A crash after authorizing? | Finished by recovery: one order, one hold. | `aCrashAfterAuthorizingIsFinished` |
| 27 | A crash before asking the provider, then a retry? | The retry carries on. | `aRetryResumesACrashedCheckout` |
| 28 | An empty cart, 0 or 11 units, a product twice, no key? | Each refused with its reason. | `requestsAreValidated` |
| 29 | 400 buyers, 50 sale units? | Exactly 50 claims. | `aFlashSaleNeverOversells` |
| 30 | One customer taps ten times? | One unit. | `oneCustomerGetsOneUnitHoweverOftenTheyTap` |
| 31 | Before or after the sale? | Refused with the time. | `claimsOnlyWhileTheSaleIsOpen` |
| 32 | A claim nobody pays for? | Expires after 5 minutes; the unit goes to the next buyer. | `anAbandonedClaimComesBack` |
| 33 | A claim with ordinary items? | One order, sale price for the claimed unit. | `aClaimIsBoughtAtTheSalePrice` |
| 34 | The claim's time runs out during a slow payment? | It cannot expire while being checked out. | `aClaimInCheckoutCannotExpire` |
| 35 | A declined card with a claim? | The claim is the fan's again. | `aDeclinedCardGivesTheClaimBack` |
| 36 | Someone else's claim; the sale product also in the cart; an expired claim? | Refused each time. | `aClaimHasRules` |
| 37 | The sale ends with claims still open? | Unclaimed units back at once; open claims as they expire. | `theEndOfTheSaleReturnsUnits` |
| 38 | A sale bigger than the free stock? | Refused. | `aSaleNeedsTheStock` |
| 39 | When is the card charged? | When the parcel ships, with the fee; then the rest is released. | `shippingChargesTheParcel` |
| 40 | A split order? | Charged parcel by parcel. | `aSplitOrderIsChargedPerParcel` |
| 41 | The shipping fee on a split order? | Once, with the first parcel to ship. | `theShippingFeeIsChargedOnce` |
| 42 | Cancel before packing? | Stock back, hold voided, nothing charged. | `cancellingBeforePackingReleasesEverything` |
| 43 | Cancel part of a split order? | From the last parcel first. | `partOfAnOrderCanBeCancelled` |
| 44 | Cancel what is being packed? | Refused: return it after delivery. | `packedItemsCannotBeCancelled` |
| 45 | Cancel at the moment packing starts? | Exactly one wins. | `cancellationAndPackingRaceCleanly` |
| 46 | A return within 30 days? | Restocked and refunded. | `aReturnRestocksAndRefunds` |
| 47 | A return before delivery, of too many, after 30 days? | Refused each time with its reason. | `returnsAreLimited` |
| 48 | A damaged return, scanned twice? | Refused for the shelf, refunded once. | `aDamagedReturnIsRefundedNotRestocked` |
| 49 | The hold expired before shipping? | The amount is owed and the customer asked for a new card. | `aFailedChargeIsRecorded` |
| 50 | A return of an item that was never paid for? | Not refunded; taken off what is owed. | `aReturnOfAnUnpaidParcelIsForgiven` |
| 51 | The picker cannot find an item? | Written off and sent from another warehouse. | `aMissingItemIsSentFromElsewhere` |
| 52 | The item is nowhere? | Cancelled by the shop, never charged. | `aMissingItemThatIsNowhereIsCancelled` |
| 53 | The bus is down for a while? | Events wait; then all go out, in order. | `aBusOutageDelaysButLosesNothing` |
| 54 | An event published twice? | One charge, one email, one count. | `aRepublishedEventIsHandledOnce` |
| 55 | Units sold, net of cancellations and returns? | The ledger counts them from events alone. | `theLedgerCountsNetUnits` |
| 56 | Everything at once? | The books still balance. | `randomShoppingKeepsTheBooksBalanced` |

## 20. Scaling to Production

- **Services.** Catalog, inventory, checkout and orders, payments, fulfilment (the warehouse management system), notifications and analytics, joined by Kafka. Inventory and checkout are the hot spots.
- **Inventory store.**
  - One row per product and warehouse with `on_hand` and `reserved`. A hold is a conditional update: `UPDATE stock SET reserved = reserved + :n WHERE sku = :s AND warehouse = :w AND on_hand - reserved >= :n`. Zero rows updated means out of stock.
  - Several products in one transaction, rows touched in key order, exactly like the sorted locks here.
  - Reservations as rows with `expires_at`, indexed; the sweeper reads due rows with `SELECT ... FOR UPDATE SKIP LOCKED`, so several sweepers can share the work.
- **Hot products.** Split a popular product's stock into several rows ("buckets") and spread holds over them, or keep a counter in Redis (`DECRBY` in a Lua script for all-or-nothing) in front of the database and reconcile.
- **Flash sales at scale.** Load one token per unit into Redis before the sale (`LPOP` or `DECR` per shard); put a virtual waiting room in front; serve the page from a CDN; stop bots with challenges, device fingerprints and limits per account, card and address; create orders asynchronously from a queue. The claim step here is the same idea in one process.
- **Saga state.** A table of sagas (`state`, `updated_at`), updated with each step. The recovery job selects `state NOT IN (CONFIRMED, FAILED) AND updated_at < now() - interval '1 minute'` with `SKIP LOCKED`, which is the `tryLock` here. A workflow engine (Temporal, AWS Step Functions) gives durable steps, retries and timers out of the box.
- **Payments.** Provider idempotency keys (such as Stripe's `Idempotency-Key`), webhooks for asynchronous outcomes, and a daily reconciliation against settlement files. Card holds typically last about 7 days, so an order with a late parcel re-authorizes (or uses an incremental authorization) before capturing, instead of failing the capture as this model does.
- **Outbox and events.** The outbox is a table written in the same transaction as the order. A poller or change data capture (Debezium) publishes it to Kafka, keyed by order id, so one order's events stay in one partition, in order. Each consumer stores (aggregate, version) in its own database in the same transaction as its effect: that is the inbox.
- **Reads.** "In stock" badges and search results come from caches and search indexes that may lag. The reservation at checkout is the truth, which is why checkout prices and allocates again.
- **Multi-region.** Each warehouse's stock lives in one home region, and checkout reserves there; or a globally consistent database (Spanner, CockroachDB) takes the same ordered row locks across regions.
- **Observability.** Oversell attempts (zero), hold expiries, checkout conversion and latency per saga step, pending payments, recovered and compensated sagas, outbox lag, inbox duplicates and gaps, short-pick rate, failed captures, scrubber findings.

## 21. Design Decisions and Trade-offs

No design is best in every setting. Each row records what this solution chose, what else was considered, why the choice fits these requirements, and what it costs or when the alternative wins.

### Inventory and allocation

| Decision | Chosen | Alternatives | Why | Cost / when the alternative wins |
|---|---|---|---|---|
| Stock model | On hand and reserved per product and warehouse, holds per checkout | One counter per product; decrement at payment | Exact per warehouse, and the parcels are known at checkout | More rows and more locking; one counter is simpler for a single warehouse |
| When stock is taken | Held at checkout, before the payment | When the payment succeeds; when the item is added to the cart | Nobody pays for something that is gone | Unpaid holds keep stock off sale for up to 15 minutes; holding at add-to-cart suits tickets and seats, not general goods |
| Hold expiry | Lazy, with a sweeper | Exact expiry checked on every read; a database TTL | One writer decides; commit and expiry are ordered by the lock; reads stay simple | Stock comes back up to one sweep late |
| Lock granularity | A lock per product, several taken in sku order | One global lock; a lock per product and warehouse; optimistic versions | All-or-nothing across a cart is obvious, and independent products sell in parallel | A hot product serialises its buyers (flash sales avoid this path); finer locks would complicate allocation |
| Allocation | Fewest parcels, then distance; exact up to 12 warehouses, greedy beyond | Nearest first; a cost model with carrier rates and warehouse load; an integer program | Fewer parcels cost less and arrive together; the exact search is cheap at this size | Ignores rates, capacity and delivery promises; greedy can add a parcel (ln n bound) |
| Split lines | One product may come from two warehouses | Refuse orders no single warehouse can fill | Sells what exists | More parcels |
| Missing items | Write off, look elsewhere, else cancel by the shop | Backorder; cancel the whole order | The customer gets what exists and never pays for what does not | The write-off is local; a real warehouse also recounts the bin, and other orders on that bin may be short too |

### Checkout and payments

| Decision | Chosen | Alternatives | Why | Cost / when the alternative wins |
|---|---|---|---|---|
| Transaction across systems | An orchestrated saga with compensation | Two-phase commit; a choreography of events | Card providers do not take part in two-phase commit; one orchestrator shows the flow and its state | More code; the saga's state must be stored in production |
| Idempotency | A key with a fingerprint that includes the seen prices | Deduplicate by cart contents; no keys | The same request gets the same result; a different cart under one key is refused | Keys are kept forever here; production keeps them about a day |
| When the card is charged | Authorize at checkout, capture each parcel as it ships | Charge everything at checkout | Charge only for what ships; cancelling is a free void | Holds expire after about a week, so late parcels need a new authorization |
| Unknown payment outcome | Pending, the same key asked again, 3 attempts, then undo and void | Assume it failed; assume it succeeded; keep the request waiting | Never guesses; the shopper is not left on a spinner | Stock stays held while pending, and the shopper waits for an email |
| Recovery | A background job after a minute of silence: undo before the payment, finish after | Resume only when the client retries; a workflow engine | Every saga ends, even if the shopper closes the tab | Up to a minute's delay; the `driving` lock keeps it from racing a live request |
| The pivot | The authorization: forward after it | Allow undo at any step | Nothing that needs a refund is ever undone | Stock that vanished during a long doubt must still be handled (void) |
| Price changes | Refuse rises, honour drops | Refuse any change; always honour the cart's price | The shopper is never surprised upward | Honouring drops gives up a little revenue |
| Shipping fee | Decided at checkout, charged with the first parcel shipped | Recomputed after cancellations; spread over parcels | Predictable, and never a surprise fee | A shopper can cancel below 35.00 and keep free shipping |

### Flash sales

| Decision | Chosen | Alternatives | Why | Cost / when the alternative wins |
|---|---|---|---|---|
| Shape | A claim step, then the normal checkout | Send the rush straight to checkout | A cheap lock-free gate absorbs the rush; checkouts are bounded by units | Two steps for the buyer, and abandoned claims to expire |
| Counter | A sharded atomic counter | One `AtomicInteger`; a lock; a database row | Spreads contention and stays exact | `total()` is not a snapshot; an empty slot means walking to the next |
| Units | Set aside when the sale is scheduled | Share ordinary stock | The sale cannot oversell or starve ordinary buyers by surprise | Units set aside cannot be sold at full price during the sale |
| Abuse | A token bucket and a limit per customer | Challenges; a queue; identity checks | Stops tapping scripts and keeps it fair per account | Bots with many accounts need fraud signals beyond this |
| Claim expiry | 5 minutes, frozen while being checked out | No expiry; expiry even mid-checkout | Abandoned units come back fast, and payers never lose theirs | A slow payment delays a unit's return |
| End of sale | Unclaimed units back at once, open claims later | Wait for all claims | Stock is sellable sooner | Two paths back to stock |

### Events, fulfilment and money

| Decision | Chosen | Alternatives | Why | Cost / when the alternative wins |
|---|---|---|---|---|
| Publishing events | A transactional outbox and a relay | Publish after committing; change data capture | The change and its event cannot part | Relay lag, and an outbox to prune |
| Delivery | At least once, in order per order, an inbox per consumer | Exactly-once broker transactions | Works with any bus | Consumers keep versions; one stuck event holds back its order's later events |
| Inbox scope | One inbox per consumer, handling one event at a time | Parallel consumers per partition | Simple and ordered | Throughput of one; production runs one consumer per partition, keyed by order |
| Failed capture | Recorded as owed, customer asked for a new card, shipping continues | Stop shipping; re-authorize first | Shows the case without blocking the warehouse | Collecting the debt is out of scope; production re-authorizes before capturing |
| Return money | Settled by the payment consumer when it handles the return: refund what was charged, forgive what was not | Decide the refund when the return is received | Events in order mean every capture's outcome is known by then; refunds never exceed captures | The handler asks the order service, a call back from consumer to producer |
| Which parcel a return comes from | The newest delivered parcel first | The oldest first | Matches the box most likely sent back, and restocks the warehouse that shipped last | Oldest first would use up the windows that close soonest, leaving the customer more time for the rest |
| What can be cancelled | Units in parcels not yet being packed, the last parcel first | Anything not yet shipped | A clear rule: once packing starts it is too late | A customer cannot stop a parcel that is being packed |

## 22. Interview Q&A

Follow-up questions an interviewer typically asks once the design is on the board. Try answering before reading the answer.

### Inventory

#### Q1. How do you stop two shoppers from buying the last unit?

Both checkouts reserve before paying, and a reservation changes the product's stock level under the product's lock: check `available >= wanted`, then add to `reserved`. The second shopper's check runs after the first one's update, sees nothing left, and is refused before the card is touched. In the test, sixteen shoppers race for one headset: one order, fifteen "Not enough stock" answers, and one card hold.

In a database the same thing is one conditional update: `UPDATE stock SET reserved = reserved + 1 WHERE sku = 'HEADSET' AND warehouse = 'WEST' AND on_hand - reserved >= 1`. One row updated means held; zero means gone.

#### Q2. When do you take the stock: add to cart, checkout or payment?

At checkout, before the payment, for 15 minutes.
- At add-to-cart, people hold stock for days without buying, and bots can empty a product. It suits concert seats, not general goods.
- At payment success, two people can pay for the last unit, and one must be refunded with an apology.
- At checkout, the payment only starts once the stock is safe, and an abandoned checkout gives it back when its hold runs out.

#### Q3. How do holds expire, and why lazily?

Each hold has an `expiresAt`. A sweeper, run every few seconds, turns active holds whose time has come into EXPIRED and gives their units back. Until it runs, the hold still counts. So the only writer that ends holds is the sweeper, under the product locks, and a commit racing it is simply ordered by the lock: commit first and the order is placed; sweeper first and the commit gets `ReservationExpiredException`. The checkout then renews: if the units are still free it holds them again, otherwise it fails cleanly.

Checking expiry on every read would make "available" depend on the clock, scatter the rule over every read, and let a commit find its units half-expired. The cost of laziness is that stock comes back up to one sweep late.

#### Q4. A cart has three products. How do you hold all or nothing without deadlocks?

Lock the three products in sku order, allocate every line, and hold all of them only if every line fits; otherwise throw, naming every short line, having changed nothing. Two carts that share products always lock them in the same order, so neither can hold one lock while waiting for a lock the other holds: no deadlock. Order operations take their order's lock first and product locks after, and the inventory never calls back into orders, so the global order holds.

#### Q5. Which warehouse ships an order?

A strategy decides. The default, `FewestShipments`, sends the fewest parcels, then the shortest total distance. `NearestFirst` sends each unit from the nearest warehouse that has it. For a lamp and a cable to Seattle, nearest first sends the lamp from Reno and the cable from Newark (two parcels); fewest parcels sends both from Newark (one). Real systems also weigh carrier rates, warehouse workload and the delivery date promised; that is a richer strategy behind the same interface.

#### Q6. Isn't "fewest parcels" NP-hard?

Yes: choosing the fewest warehouses that cover every line is set cover. But the inputs are small: the candidates are only the warehouses that stock something in the cart. With up to 12 of them, trying every subset is 4,096 checks, so the default finds the true minimum (and among minimal sets, the closest). Beyond 12 it uses the greedy rule, which is within a factor of ln(n) of the best. The test shows greedy using three warehouses where two suffice: BIG covers four products, so greedy takes it first and then still needs both others.

#### Q7. The picker cannot find an item. What happens?

`reportMissing` writes the units off (they were never really there), then looks for the same number in the other warehouses with the allocation strategy, adding them to a parcel there that has not been started or to a new one. The customer is told where the item now comes from. Whatever cannot be found anywhere is cancelled by the shop: it is never charged, the customer is told, and shipping promised free stays free. A real warehouse would also trigger a recount of the bin, because other orders on it may be short too.

### Checkout and payments

#### Q8. Why a saga and not a database transaction?

The stock is in the shop's database and the money is at a card provider. No transaction covers both: providers do not take part in two-phase commit, and holding locks while a remote service answers would freeze stock. So checkout is a sequence of local steps, each recorded before the next, each with a compensating step that undoes it: release the stock, give back the claim, void the hold. An orchestrator (`CheckoutService`) runs the sequence, so the whole flow and its current state are in one place. A choreography (each service reacting to the previous one's event) spreads the flow across services, which suits loosely coupled teams but is harder to follow and to recover.

#### Q9. Walk through the saga, and what each failure undoes.

| Step | Failure | Undo |
|---|---|---|
| STARTED: price, take the claim, reserve | Price rose, out of stock, bad claim | Give the claim back (nothing else was done) |
| RESERVED → AUTHORIZING: renew the hold, ask the provider | Declined | Release the stock, give the claim back |
| AUTHORIZING | No answer | Nothing: pending, ask again with the same key |
| AUTHORIZING | 3 attempts unanswered, or the stock is gone | Release the stock and the claim, void any hold |
| AUTHORIZED: commit, spend the claim, place the order | Stock gone during a long doubt | Void the hold |
| CONFIRMED | | |

Every step and every undo can be repeated: keyed by checkout id or by a provider key derived from it.

#### Q10. The shopper double-clicks "Place order". Why is there only one order?

Both requests carry the same checkout key. `putIfAbsent` gives them the same saga, and its `driving` lock lets one run while the other waits; the second then finds the saga CONFIRMED and returns the same order. If the second request had a different cart under the same key, the fingerprint would differ and it would be refused. Inside the saga, the provider sees the key `auth-<checkout>` and the order service one order per checkout, so even a retry after a crash cannot double them.

#### Q11. Why authorize at checkout but capture when the parcel ships?

Authorizing places a hold: it proves the money is there without taking it. Capturing takes it. Capturing per parcel at shipment charges only for what was sent (card networks in many places require this), makes cancellation a free release instead of a refund, and splits a multi-warehouse order naturally. The cost is that holds expire, typically after about a week, so a parcel that ships late can fail to capture.

#### Q12. The card provider times out. Was the card charged?

Nobody knows yet, so the saga does not guess. Guessing "failed" and releasing the stock could leave a hold (or a charge) without an order; guessing "succeeded" could ship goods nobody paid for. Instead:
- the shopper sees "pending" and will get an email;
- the stock stays held, renewed before each attempt;
- the recovery job asks again with the same key, and a provider that acted the first time returns its first answer, so there is still only one hold;
- after three unanswered attempts the saga gives up: the stock is freed at once, and any hold is voided once the provider answers.

#### Q13. The server crashes halfway through a checkout. What happens?

The saga's state was recorded after each step. A minute later, the recovery job takes over any saga nobody is moving (`tryLock`, so it never fights a live request).
- STARTED or RESERVED: the crash came before any money; the shopper saw an error, so the saga is undone and the shopper told. Charging someone who believes the checkout failed would be worse than losing the sale.
- AUTHORIZING: asked again with the same key.
- AUTHORIZED: finished, because committing stock and placing the order are local and repeatable.
A retry by the shopper does the same: it resumes the saga where it stopped.

#### Q14. The provider is down for good. How do you release a hold whose id you never received?

After three attempts the saga compensates. The stock goes back immediately: there is no reason to keep it from other buyers. To void the hold, the saga needs its id, so it sends the authorize request again with the same key. A provider that placed the hold returns its id, and the saga voids it; a provider that never saw the request places a hold now, which is voided at once. If the provider is still silent, the saga stays COMPENSATING and the recovery job tries again until it answers.

#### Q15. The price changed between the cart and the checkout.

The cart sends the prices the shopper saw. If any is now higher, checkout is refused with `PriceChangedException` ("Prices went up since you looked: LAMP 24.99 -> 27.99; please review your cart"), and the client shows the new prices. Sending again with the new prices succeeds. If a price fell, the lower price is charged. Either way the priced lines are frozen into the order, so a later change never alters it. The seen prices are part of the request's fingerprint, so a retry with new prices needs a new key.

#### Q16. A payment was in doubt so long that the hold expired and someone else bought the stock.

Before each attempt the saga renews its hold. If the sweeper had reclaimed it, renewing allocates again; if the units are gone, renewing fails, and so does the checkout: "Sold out while your payment was being confirmed ...; any hold on your card will be released". The same can happen at commit, after an approval that took too long; then the fresh authorization is voided. The test runs exactly this: one shopper's payment is in doubt, the sweeper frees the headset, another buys it, and the first checkout fails with its hold voided.

### Flash sales

#### Q17. Two thousand requests for a hundred units. Why not just lock the product?

A product lock serialises every buyer: 2,000 threads queue for one lock, each doing a full reservation, and ordinary shoppers of that product queue behind them. Most of those requests will fail anyway. So a sale splits the work: a cheap, lock-free claim step decides who gets a unit, and only the winners go through checkout. The claim checks are ordered by cost (rate limit, opening hours, a sold-out check that needs no bookkeeping, the customer's limit) before the one compare-and-set that takes a unit.

#### Q18. How does the sharded counter work, and why not one `AtomicInteger`?

The unclaimed units are spread over 8 slots of an `AtomicIntegerArray`. A claim picks a random slot and decrements it with compare-and-set, moving to the next slot if it is empty; a unit given back returns to its slot. One `AtomicInteger` is correct too, but all 2,000 threads fight over one cache line, and failed compare-and-sets retry, so throughput drops as contention grows. Slots divide the contention by the slot count while staying exact: each unit is taken by exactly one successful compare-and-set. The price is that the total is not an atomic snapshot (fine for display), and a nearly sold-out sale walks a few empty slots.

#### Q19. How do you stop one customer, or a bot, from taking all the units?

Three layers. A token bucket per customer allows three attempts at once, then one a second. A limit per customer, enforced with `ConcurrentHashMap.compute` on (sale, customer) so concurrent taps cannot both pass, counts claims that are active, being checked out or spent. And a sold-out answer gives back the count it took. In the test, ten taps at once give one claim, seven "too many attempts" and two "limit" answers. Bots with many accounts need more: challenges, device fingerprints, limits per card and address, and a waiting room.

#### Q20. Someone claims a unit and never pays.

The claim expires after 5 minutes. The sweeper flips it from ACTIVE to EXPIRED by compare-and-set, gives back the customer's count, and returns the unit to its slot, where the next buyer can claim it. The refusal message says so: "Sold out for now: unpaid claims expire after a few minutes, so units may come back". In the demo, 40 claimants walk away, and five minutes later 40 latecomers get those units.

#### Q21. The payment is slow, and the claim's five minutes run out.

It cannot lose the unit. The checkout marks the claim CHECKING_OUT when it reserves stock, before calling the provider, and the sweeper only expires ACTIVE claims. If the checkout succeeds, the claim is SPENT; if it fails (a declined card), the claim goes back to ACTIVE, and the fan can try another card if time remains. The status and the owning checkout change together in one compare-and-set, so the sweeper and the checkout can never both win.

#### Q22. What happens when the sale ends?

`closeEndedSales` marks it ended and drains its slots under the sale's monitor, then gives the unclaimed units back to ordinary stock at once. Claims still open keep their units; when one expires later, its unit sees the sale has ended (under the same monitor) and goes to ordinary stock instead of a slot. The scrubber checks the invariant for every sale: units in the pool equal unclaimed units plus units held by open claims.

#### Q23. How would you run a flash sale at real scale?

The same shape, distributed. Before the sale, load one token per unit into Redis, sharded across keys; a claim is an atomic `LPOP` or `DECR` on a random shard, with the customer's count in Redis too. Put a virtual waiting room in front to admit buyers at a rate the checkout can take, serve the static page from a CDN, and stop bots at the edge. Winners get a short-lived claim token and check out through the normal path; orders can be created from a queue. Reconcile Redis against the database after the sale.

### Events and consistency

#### Q24. Why an outbox? Why not publish to Kafka after committing?

Because the two can part. Commit, then crash before publishing: the order exists and nobody captures its payment. Publish, then fail to commit: payments captures money for an order that does not exist. With an outbox, the event is written in the same step (in production, the same transaction) as the change, so both happen or neither does. A relay publishes the outbox later, and retries until the bus accepts.

#### Q25. At-least-once means duplicates. How is a parcel never charged twice?

Two layers. Each consumer's inbox remembers the last version it handled per order and ignores anything at or below it; in the test, a relay that crashes after publishing sends the event again, and all three consumers ignore the copy. And the effects are idempotent themselves: the capture uses the key `capture-<parcel>`, so even a consumer that crashed after capturing but before recording the version captures once.

#### Q26. Why must one order's events stay in order, and how?

Because consumers act on them in order: a capture for a parcel must happen before the release of the rest of the hold, or the release would void money not yet captured; a refund needs the capture before it. Each event carries the order's version. The relay publishes in order and, when the bus refuses an event, holds back that order's later events while other orders carry on. The inbox refuses a version that skips ahead. In production, Kafka keyed by order id keeps an order's events in one partition.

#### Q27. The message bus is down for an hour.

Orders keep changing, and their events pile up in the outbox. Nothing is lost and nothing is reordered. When the bus is back, the relay publishes them all, each order's in sequence: the demo ships Nia's two parcels during an outage, and afterwards her card shows "held 38.47, captured 30.98, captured 7.49, released 0.00", in that order. The cost is delay: customers get their emails, and the shop its money, an hour late. Outbox lag is the metric to alert on.

#### Q28. How do you know the books balance?

Every service has a scrubber, and `Shop.check()` runs them all:
- inventory: reserved units per level equal what the reservations hold, and never exceed what is on hand;
- flash sales: each pool holds exactly its unclaimed units plus open claims, and the limits per customer count the claims;
- orders: every unit is in a parcel or cancelled; what each order still has to send is exactly what its reservation holds; captured money matches the captured parcels; refunds match settled returns, and what is owed matches failed captures less forgiven returns;
- checkout: confirmed sagas have orders; failed ones hold no stock, no claim and no order.
Every test ends with `check()` empty, and the stress test also checks that goods and money are conserved across the whole run.

### Fulfilment and money

#### Q29. A customer cancels at the moment the warehouse starts packing.

Both operations take the order's lock. If cancellation goes first, the parcel is cancelled and `startPicking` is refused ("Parcel ... is cancelled and cannot be picked"). If packing goes first, the parcel is PICKING and cancellation is refused ("Nothing in order ... can be cancelled any more: it is being packed or has shipped"). The test races them 25 times and the demo 20 times: exactly one wins each time.

#### Q30. How is a split order charged?

Parcel by parcel, as each ships. The first parcel to ship carries the shipping fee. When nothing is left to ship (every parcel shipped or cancelled), the rest of the hold is released. Austin's three chairs: Dallas ships 298.00 and is captured, leaving 149.00 held; Newark ships 149.00 and is captured; nothing remains.

#### Q31. The card hold expires before the last parcel ships.

The capture fails ("the authorization expired"). This model records the parcel's amount as owed, tells the customer to update their card, and keeps shipping. In production, an order whose parcel ships near the end of the hold re-authorizes first (a new authorization for the remaining amount, or an incremental authorization where the network supports it), and only falls back to collecting what is owed if that fails.

#### Q32. How do returns and refunds work, and what about returning something that was never paid for?

A return is accepted for delivered units within 30 days of their parcel's delivery, taken from the newest parcels first. When it arrives, resellable units go back on the shelf of the warehouse that sent them. The payment consumer then refunds the units from parcels that were charged. Units from a parcel whose capture failed were never paid for: a refund would be refused, and the customer owes their price. So their price is forgiven instead, taken off what is owed. Because one order's events are handled in order, every parcel's capture has an outcome by the time the return is settled.

#### Q33. A customer cancels items, and the order drops below the free-shipping threshold.

The fee was decided at checkout, so it stays free. That is a choice: some shops recompute and charge shipping on the rest, which is fairer to the shop but surprises the customer, and invites disputes. When the shop cancels (a missing item), keeping shipping free is clearly right. Recomputing would be a small change to `cancelUnits`, charging the fee on the next parcel shipped.

### Scale and extensions

#### Q34. How does this map to a real system at scale?

Inventory becomes rows updated with conditional updates, in key order, with reservation rows swept with `SKIP LOCKED`. Hot products get bucketed rows or a Redis counter in front. Sagas are rows (or a workflow engine) and recovery is a query over stale ones. The outbox is a table published by change data capture to Kafka, keyed by order id, and each consumer keeps an inbox table. Flash sales run on Redis tokens behind a waiting room. Payments use provider idempotency keys, webhooks and daily reconciliation. Section 20 has the details.

#### Q35. What would you add next?

- Re-authorization before capturing late parcels.
- Backorders and preorders: accept the order, reserve stock when it arrives, capture when it ships.
- Promotions and coupons at checkout (the shopping-cart module's pricing engine), tax per destination, multiple currencies.
- A fraud check as a saga step between reserving and authorizing.
- Editing an order before packing: change quantities or the address, as a cancellation plus a top-up.
- Delivery promises: allocate by the date the customer was shown, not only by parcels and distance.

## 23. Complexity

| Operation | Time |
|---|---|
| Reserve L lines over W candidate warehouses | O(L log L) to sort the locks, plus allocation: exact O(2^W × L) for W ≤ 12, greedy O(W² × L), nearest first O(L × W log W) |
| Renew, commit, release | O(units held) |
| Checkout | A reservation, one provider call, and O(L) to place the order |
| Claim a sale unit | O(1) expected: a bucket, one `compute`, one compare-and-set (O(slots) when slots run dry) |
| Sweep holds or claims | O(reservations) or O(claims) per run; production indexes by expiry |
| Ship a parcel | O(items in the parcel) |
| Cancel | O(lines × parcels) |
| Request a return | O(P log P) for P parcels |
| Relay run | O(pending events) |
| Inbox | O(1) per event |
| `check()` | O(products × warehouses + reservations + orders × parcels × lines + claims + sagas) |
| Memory | O(products × warehouses + reservations + orders × parcels + claims + events) |

## 24. Interview Plan (60-90 min)

| Minutes | Focus |
|---|---|
| 0-8 | Clarify: warehouses, when stock is taken, authorize versus capture, flash sales, cancellations and returns, other systems. |
| 8-18 | Entities and class diagram: stock level, reservation, saga, order, parcel, claim, event. |
| 18-30 | Inventory: holds with a time to live, lazy expiry, ordered locks, all or nothing, allocation as set cover. |
| 30-45 | The checkout saga: steps, the pivot, idempotency, compensation, payments in doubt, recovery. |
| 45-57 | Flash sales: pool, claims, sharded counter, rate and customer limits, expiry, end of sale. |
| 57-68 | Outbox and inbox: atomic events, at least once, order per order, duplicates and gaps. |
| 68-80 | Fulfilment: capture per parcel, cancellation race, missing items, returns and refunds, failed captures. |
| 80-90 | Scale: conditional updates, hot products, Redis for sales, Kafka keyed by order, workflow engines, reconciliation. |

## 25. Project Structure and How to Run

```
e-commerce-website/
├── src/main/java/com/lld/ecommerce/
│   ├── ECommerceDemo.java, Shop.java, ShopSettings.java
│   ├── CommerceException.java, OutOfStockException.java, PriceChangedException.java, PaymentDeclinedException.java
│   ├── model/       Money, Location
│   ├── catalog/     Catalog, Product
│   ├── inventory/   InventoryService, AllocationStrategy, FewestShipments, NearestFirst, Warehouse,
│   │                LineRequest, Allocation, PoolTake, ReservationStatus, ReservationView, StockView,
│   │                ReservationExpiredException
│   ├── checkout/    CheckoutService, CheckoutRequest, CartLine, CheckoutResult, CheckoutStatus,
│   │                SagaState, SagaView, SagaHooks
│   ├── flashsale/   FlashSaleService, FlashSale, ShardedCounter, TokenBucket, ClaimStatus, ClaimView, SaleView
│   ├── order/       OrderService, NewOrder, PricedLine, OrderView, LineView, ShipmentView, ReturnView,
│   │                OrderStatus, ShipmentStatus, ReturnStatus
│   ├── payment/     PaymentGateway, Authorization, Capture, PaymentHandler
│   └── events/      DomainEvent, Outbox, OutboxEvent, OutboxRelay, MessageBus, InMemoryBus, EventHandler,
│                    Inbox, NotificationHandler, Notifier, SalesLedger
└── src/test/java/com/lld/ecommerce/
    ├── support/                MutableClock, FakePayments, RecordingNotifier, FlakyBus, TestShop
    ├── ComponentsTest.java     (money, distances, allocation strategies, set cover, reservations and
    │                            lazy expiry, pools, the sharded counter, the token bucket, relay and inbox)
    ├── CheckoutTest.java       (the saga, shipping, splits, shortages, prices, idempotency, the last unit,
    │                            declines, payments in doubt, a silent provider, crashes and recovery)
    ├── FlashSaleTest.java      (overselling, limits, hours, abandoned claims, slow payments, sale end)
    ├── FulfilmentTest.java     (capture per parcel, cancellations and their race, returns and refunds,
    │                            failed captures, missing items, outages and duplicate events, the ledger)
    └── ConcurrencyTest.java    (eight threads doing everything at random; the books still balance)
```

```bash
mvn -pl e-commerce-website test
mvn -q -pl e-commerce-website compile exec:java
```

An excerpt of the demo's output:

```
== 4. Retries, a declined card, and a card provider that goes quiet ==
  Gil's browser sends the same checkout 5 times at once: orders [O-1007], card holds 1
  Hal's card is declined for a console: refused, "The card was declined (insufficient funds); nothing was charged and the items were released"
  Ivy's payment times out (the provider did place the hold, but the answer was lost): PENDING, "We are confirming your payment and will email you when the order is placed"
  Two minutes later the recovery job asks again with the same key: CONFIRMED after 2 attempts, 1 hold placed
  The provider stays silent for Jo: after 3 attempts the saga is COMPENSATING and the console is free again (20 available)

== 7. A flash sale: 100 consoles at 299.00, and 2,000 fans ==
  Mo taps Buy 10 times at once: 1 claim; 2 told "The limit is 1 per customer, and you already have 1", 7 told "Too many attempts; please wait a moment and try again"
  2,000 fans press Buy at once: 99 claims; 1,901 told "Sold out for now: unpaid claims expire after a few minutes, so units may come back"
  Five minutes later their claims expire and the units go back to the sale: 40 unclaimed
  The sale ends and the unpaid units go back to ordinary stock: 85 orders at 299.00, ordinary stock 135 (was 220)

== 8. The outbox: an outage and a relay crash lose nothing and double nothing ==
  The message bus is down while both parcels ship: the relay sends 0 events and 3 wait in the outbox
  The bus is back and they go out in order, each parcel charged as it shipped: [held 38.47, captured 30.98, captured 7.49, released 0.00]
  It restarts and publishes the event again: 3 consumers ignore the copy. Oz's card: [held 49.98, captured 49.98, released 0.00]

== 10. Everything at once: 8 threads shop, pack, lose, ship, cancel and return at random ==
  Scrubbers (stock = holds, parcels = reservations, money = parcels, claims = pool): no problems
  Units received = on hand + shipped - restocked + written off, for every product: yes
  Card provider's captures and refunds match the orders': yes
```
