# <span style="color:hsl(201,80%,58%)">E-commerce Website</span>

Design the order side of an online shop: a shopper checks out a cart, pays by card, and gets it from one or more warehouses.

**The design in one breath:** checkout first *holds* the stock, then asks for the card, then places the order. The stock belongs to the shop and the money to a card provider, so no single transaction can cover both. Checkout is a saga instead: small steps, each written down before the next one, each of which can be repeated or undone. Every change to an order leaves an event in an outbox, and payments and emails follow from those events.

This page is the explanation you can give aloud. The questions that usually come next are in [FOLLOW-UPS.md](FOLLOW-UPS.md).

---

<a id="table-of-contents"></a>
## <a name="h-00-table-of-contents"><img src="images/icons/heading/README/00-table-of-contents.svg" height="36" align="middle" alt="Table of contents"></a>

1. [Requirements](#1-requirements)
2. [The main objects](#2-the-main-objects)
3. [The decisions that matter](#3-the-decisions-that-matter)
4. [How a checkout flows](#4-how-a-checkout-flows)
5. [When two users act at once](#5-when-two-users-act-at-once)
6. [What changes at scale](#6-what-changes-at-scale)
7. [Run it](#7-run-it)

---

<a id="1-requirements"></a>
## 1. <a name="h-01-requirements"><img src="images/icons/heading/README/01-requirements.svg" height="36" align="middle" alt="Requirements"></a>

- **Never sell a unit twice**, even if sixteen people want the last one at the same moment.
- **One checkout gives one order and one charge**, however often the shopper presses the button.
- **Survive an unclear answer.** If the card provider times out, nobody knows whether the card was charged. The shop must not guess.
- **Survive a crash.** Each checkout that has started is finished or undone, even if the shopper never comes back.
- **Ship from several warehouses**, in as few parcels as possible, and charge each parcel when it leaves.
- **Flash sales:** thousands of buyers rush for a few hundred units.
- Customers can cancel until packing starts, and return items within 30 days.

Assumptions to agree on first:

- Stock is held for 15 minutes during checkout.
- The cart sends the prices the shopper saw. If one has gone up, checkout is refused; if it went down, the shopper pays less.
- The card provider accepts a key with each request and answers a repeated key with its first answer.
- Search, promotions, tax and accounts are out of scope. Carts and coupons are in [shopping-cart-system](../shopping-cart-system/).

<a id="2-the-main-objects"></a>
## 2. <a name="h-02-the-main-objects"><img src="images/icons/heading/README/02-the-main-objects.svg" height="36" align="middle" alt="The main objects"></a>

```mermaid
classDiagram
    direction LR
    class CheckoutService {
        +checkout(request) CheckoutResult
        +recover() int
    }
    class InventoryService {
        +reserve(id, lines, shipTo, hold, pending) ReservationView
        +renew(id, hold) ReservationView
        +commit(id) ReservationView
        +release(id) boolean
        +expireReservations() int
    }
    class AllocationStrategy {
        <<interface>>
        +allocate(lines, stock, shipTo) Optional~List~
    }
    class PaymentGateway {
        <<interface>>
        +authorize(key, customerId, amount) Authorization
        +capture(key, authorizationId, amount) Capture
        +voidAuthorization(key, authorizationId)
    }
    class OrderService {
        +place(placed) OrderView
        +ship(shipmentId, tracking) ShipmentView
        +cancel(orderId, sku, quantity) OrderView
    }
    class FlashSaleService {
        +claim(saleId, customerId) ClaimView
    }
    class Outbox {
        +append(aggregateId, version, payload) OutboxEvent
    }
    CheckoutService --> InventoryService
    CheckoutService --> PaymentGateway
    CheckoutService --> OrderService
    CheckoutService --> FlashSaleService
    InventoryService --> AllocationStrategy
    OrderService --> InventoryService
    OrderService --> Outbox
    Outbox --> OutboxRelay : read by
    OutboxRelay --> Inbox : delivers to each
    Inbox --> PaymentHandler
    Inbox --> NotificationHandler
```

- `CheckoutService` runs one saga per checkout and remembers how far it got.
- `InventoryService` knows for each product and warehouse how many units are on hand and how many of them are reserved.
- `AllocationStrategy` decides which warehouse sends what: `FewestShipments` or `NearestFirst`.
- `PaymentGateway` stands for the card provider. It can place a hold on the card (*authorize*), take money from the hold (*capture*), and release it (*void*).
- `OrderService` keeps orders and their parcels, one per warehouse. The order's status is worked out from its parcels and never stored.
- `Outbox`, `OutboxRelay` and `Inbox` carry events to the payment, email and sales consumers.
- `FlashSaleService` hands out claims to the few units of a sale.
- `Shop` puts the parts together, and `Shop.tick()` runs the background jobs.

<a id="3-the-decisions-that-matter"></a>
## 3. <a name="h-03-the-decisions-that-matter"><img src="images/icons/heading/README/03-the-decisions-that-matter.svg" height="36" align="middle" alt="The decisions that matter"></a>

### Hold the stock before taking the money

Take the stock when it goes into the cart, and people keep it for days without buying. Take it after the payment, and two people may pay for the last unit. So checkout reserves it first, for 15 minutes, and only then asks for the card. If the shopper walks away, `expireReservations` puts it back.

A reservation covers the whole cart or nothing. If something is short, the refusal names every product that is missing.

### Checkout is a saga

```mermaid
stateDiagram-v2
    [*] --> STARTED
    STARTED --> RESERVED : stock held
    RESERVED --> AUTHORIZING : about to ask the card provider
    AUTHORIZING --> AUTHORIZED : card approved
    AUTHORIZED --> CONFIRMED : order placed
    STARTED --> COMPENSATING : price rose, out of stock or crashed
    RESERVED --> COMPENSATING : crashed here, undone by recover
    AUTHORIZING --> COMPENSATING : declined, or no answer three times
    AUTHORIZED --> COMPENSATING : stock was sold meanwhile
    COMPENSATING --> FAILED : stock and card released
    CONFIRMED --> [*]
    FAILED --> [*]
```

Each state is recorded before the next step begins. After a crash, `recover()` finds checkouts that nobody has moved for a minute, and the state tells it what to do:

- **Before the card was asked** (`STARTED`, `RESERVED`): undo it. The shopper has seen an error and would be surprised by a charge.
- **While asking** (`AUTHORIZING`): ask again.
- **After the approval** (`AUTHORIZED`): finish it. What is left happens inside the shop and can be repeated.

### An unclear payment is asked again, with the same key

After a timeout, "no" might leave a hold on the card without an order, and "yes" might send goods that nobody pays for. So checkout answers `PENDING`, keeps the stock, and `recover()` repeats the same request with the same key. If the provider did place the hold the first time, it returns the same one. After three attempts without an answer the shop gives up: the stock is free again at once, and the hold, if there is one, is released as soon as the provider is back.

### Money follows events

At checkout the card is only authorized. The money is taken when a parcel ships. `OrderService` doesn't call the provider for that. It changes the order and writes an event to the `Outbox` in the same step, so there can't be one without the other. The `OutboxRelay` sends the events on, oldest first.

An event may arrive twice, so each consumer has an `Inbox` that remembers the last version it has seen of each order. It drops a copy, and refuses an event that arrives too early. This matters for money: the rest of the hold may only be released after the last parcel has been charged.

<a id="4-how-a-checkout-flows"></a>
## 4. <a name="h-04-how-a-checkout-flows"><img src="images/icons/heading/README/04-how-a-checkout-flows.svg" height="36" align="middle" alt="How a checkout flows"></a>

```mermaid
sequenceDiagram
    actor S as Shopper
    participant C as CheckoutService
    participant I as InventoryService
    participant P as PaymentGateway
    participant O as OrderService
    S->>C: checkout(key k-1, cart, address)
    Note over C: compare prices
    C->>I: reserve(k-1, lines, 15 min)
    I-->>C: held in Newark and Dallas
    Note over C: RESERVED, then AUTHORIZING
    C->>P: authorize("auth-k-1", total)
    P-->>C: approved, AUTH-1
    Note over C: AUTHORIZED
    C->>I: commit(k-1)
    Note over I: the hold no longer expires
    C->>O: place(order with AUTH-1)
    Note over O: one parcel per warehouse, OrderPlaced in the outbox
    O-->>C: O-1001
    C-->>S: CONFIRMED, order O-1001
```

Every call carries the checkout's key, so each step can be repeated: the reservation, the hold on the card and the order all exist once per key.

**Which warehouse sends what?** Taking each item from the nearest warehouse can turn one order into three parcels. `FewestShipments` looks for the smallest group of warehouses that has everything. That is the set cover problem, which is hard for many warehouses. For up to 12 it tries all 4,096 combinations. Beyond that, it keeps adding the warehouse that covers the most missing units.

<a id="5-when-two-users-act-at-once"></a>
## 5. <a name="h-05-when-two-users-act-at-once"><img src="images/icons/heading/README/05-when-two-users-act-at-once.svg" height="36" align="middle" alt="When two users act at once"></a>

- **Two shoppers, one unit left.** Each product has a lock. Under it, checkout looks at `onHand - reserved` and adds to `reserved`. The second shopper finds nothing left and is refused before their card is touched.
- **Two carts with the same products.** The locks are always taken in the order of the product codes, so neither cart waits for the other forever.
- **A double click.** Both requests have the same key and share one saga. The second waits for the first and gets the same answer. The same key with a different cart is refused.
- **A payment and the cleanup job.** The stock may be given back just before the approval arrives. The commit then tries to hold it again. If it has been sold, the checkout fails and the hold on the card is released.
- **Cancelling while packing starts.** Both take the order's lock, so exactly one wins.

**A flash sale needs more.** With one lock per product, two thousand buyers would queue for a hundred units. So the units are set aside before the sale, and buyers first *claim* one. A claim takes no lock: it takes one unit from a `ShardedCounter`, a count that is split over eight slots, so that fewer buyers fight over the same number. Only the winners go on to the normal checkout. A claim lasts five minutes and then goes back to the sale, but not while its checkout is running.

`CheckoutTest`, `FlashSaleTest` and `FulfilmentTest` race these cases with threads that start together. `ConcurrencyTest` lets eight threads do everything at random, and `Shop.check()` then recounts every unit and every cent.

<a id="6-what-changes-at-scale"></a>
## 6. <a name="h-06-what-changes-at-scale"><img src="images/icons/heading/README/06-what-changes-at-scale.svg" height="36" align="middle" alt="What changes at scale"></a>

- **Locks become conditional updates.** `UPDATE stock SET reserved = reserved + 1 WHERE sku = ? AND warehouse = ? AND on_hand - reserved >= 1`. If no row changes, the product is sold out. Several products are updated in one transaction, in the same order as here.
- **The saga becomes a table row** with a state and a time, and `recover()` a query for old rows. A workflow engine such as Temporal does the same work.
- **The outbox becomes a table** written in the same transaction as the order. A relay or Debezium sends it to Kafka with the order number as the key, so the events of one order stay in order.
- **Flash sales move to Redis,** with one token per unit and a waiting room in front that lets in only as many buyers as checkout can take.
- **Card holds run out,** typically after about a week. If a parcel leaves later, the shop asks for a new hold first.

<a id="7-run-it"></a>
## 7. <a name="h-07-run-it"><img src="images/icons/heading/README/07-run-it.svg" height="36" align="middle" alt="Run it"></a>

From the repository root:

```bash
mvn -pl e-commerce-website verify                 # build and test
mvn -q -pl e-commerce-website compile exec:java   # demo: races, timeouts, crashes, a flash sale, returns
```

To read the code, start with `CheckoutService.advance`, which is the state diagram above, then `InventoryService.reserve` and `commit`.

In an interview, write only these two and a `PaymentGateway` interface. Flash sales, parcels, returns and events are there to talk about.
