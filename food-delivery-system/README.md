# <span style="color:hsl(201,80%,58%)">Food Delivery System</span>

Design the backend of a food delivery app: customers order from nearby restaurants, restaurants cook, delivery partners bring the food, and everybody pays or is paid the right amount.

**The design in one breath:** at checkout the customer gets a *quote*, a price that is fixed for five minutes. Placing the order only holds that amount on the card. When the restaurant accepts, the order is offered to one nearby partner at a time, and an atomic change of the partner's state makes sure nobody gets two orders. Money is taken at the end: the full price on delivery, a fee after a late cancellation, nothing after a rejection.

This page is the explanation you can give aloud. The questions that usually come next are in [FOLLOW-UPS.md](FOLLOW-UPS.md).

---

<a id="table-of-contents"></a>
## <a name="h-00-table-of-contents"><img src="images/icons/heading/README/00-table-of-contents.svg" height="36" align="middle" alt="Table of contents"></a>

1. [Requirements](#1-requirements)
2. [The main objects](#2-the-main-objects)
3. [The decisions that matter](#3-the-decisions-that-matter)
4. [How an order flows](#4-how-an-order-flows)
5. [When two users act at once](#5-when-two-users-act-at-once)
6. [What changes at scale](#6-what-changes-at-scale)
7. [Run it](#7-run-it)

---

<a id="1-requirements"></a>
## 1. <a name="h-01-requirements"><img src="images/icons/heading/README/01-requirements.svg" height="36" align="middle" alt="Requirements"></a>

- **Search** restaurants that are open and deliver to an address, fastest first.
- **Order** from a cart: see an itemised price, place the order, and pay exactly the price shown.
- **Cook.** The restaurant accepts or rejects the order, and says when the food is ready.
- **Deliver.** The system finds a partner nearby, who picks the food up and brings it.
- **Afterwards.** Customers follow the order, cancel it, rate it, and get money back for missing dishes.

What makes it hard is that three people and a timer work on the same order at the same time. The system must guarantee:

- one tap or five taps on "Place order" give one order and one hold on the card;
- a partner never has two orders, a dish is never sold twice, a coupon never used too often;
- a payment provider that is down doesn't stop a delivery, and no payment or refund happens twice.

Assumptions to agree on first:

- One restaurant per order. One order per partner at a time.
- A restaurant that doesn't answer within 5 minutes has rejected the order. A partner has 30 seconds to answer an offer.
- Cancelling is free until the restaurant accepts, then costs half of the food, and all of it once it is ready. After pickup it is too late.
- Paying the partners, orders for later and several currencies are out of scope.

<a id="2-the-main-objects"></a>
## 2. <a name="h-02-the-main-objects"><img src="images/icons/heading/README/02-the-main-objects.svg" height="36" align="middle" alt="The main objects"></a>

```mermaid
classDiagram
    direction LR
    class FoodDeliveryService {
        +search(at, cuisine) List~RestaurantResult~
        +checkout(customerId, dropoff, couponCode, tip) Quote
        +placeOrder(customerId, quoteId, idempotencyKey) Order
        +acceptOrder(restaurantId, orderId, prepTime)
        +acceptOffer(partnerId, orderId)
        +deliver(partnerId, orderId)
        +cancel(customerId, orderId, acceptedFee) Money
        +processTimeouts()
    }
    class Quote {
        <<record>>
        lines
        price
        expiresAt
    }
    class Order {
        lock
        status
        partnerId
        charged
        +moveTo(next, at, by, note)
    }
    class RestaurantCatalog {
        +search(at, cuisine, now, travel) List~RestaurantResult~
    }
    class DispatchService {
        +request(request, excludedPartners) Optional~Offer~
        +accept(partnerId, orderId)
        +decline(partnerId, orderId)
        +expireOffers() int
    }
    class DeliveryPartner {
        state
    }
    class AssignmentStrategy {
        <<interface>>
        +rank(request, candidates, now) List~Candidate~
    }
    class PaymentGateway {
        <<interface>>
        +authorize(idempotencyKey, customerId, amount) Authorization
        +capture(authorizationId, amount)
        +voidAuthorization(authorizationId)
        +refund(idempotencyKey, authorizationId, amount)
    }
    FoodDeliveryService ..> Quote
    FoodDeliveryService "1" o-- "*" Order
    FoodDeliveryService --> RestaurantCatalog
    FoodDeliveryService --> DispatchService
    FoodDeliveryService --> PaymentGateway
    DispatchService "1" o-- "*" DeliveryPartner
    DispatchService --> AssignmentStrategy
```

- `FoodDeliveryService` is the one entry point for the apps of customers, restaurants and partners.
- `Quote` is the fixed price: the dishes with their prices, the fees, the discount and the time it expires.
- `Order` is what became of a quote. Its lock guards the status, the partner and the money.
- `RestaurantCatalog` knows restaurants and dishes. `MenuItem` counts the portions left today, if the kitchen limits them.
- `DispatchService` finds partners. It knows who is online, where they are, and which offers are open.
- `AssignmentStrategy` puts the free partners in order, best first.
- `PaymentGateway` talks to the card provider: hold money, take it, let it go, give some back.
- `CouponService` checks the rules of a coupon and counts how often it was used.

<a id="3-the-decisions-that-matter"></a>
## 3. <a name="h-03-the-decisions-that-matter"><img src="images/icons/heading/README/03-the-decisions-that-matter.svg" height="36" align="middle" alt="The decisions that matter"></a>

### The price is fixed at checkout

Menus change, and the delivery fee rises when many orders wait. If `placeOrder` calculated the price again, the customer could pay something they never saw. So `checkout` puts every part of the price into a `Quote`, and the order costs exactly that:

| Part | Example | Rule |
|---|---|---|
| Food | 21.50 | minus the coupon, if there is one |
| Tax | 1.08 | 5% of the food after the coupon |
| Delivery | 3.00 | 2.00 for the first 2 km, 0.50 per started km after that, more when partners are short |
| Tip | 2.00 | |
| **Total** | **27.58** | |

An order for less than 10.00 also pays a small fee, because the ride costs the same. A quote can be used once and is valid for five minutes.

Amounts are whole cents in a `long`. A `double` can't store 0.10 exactly, and the errors add up.

### Hold the money first, take it at the end

At placement nobody knows what the order will cost in the end. So the card is only *authorised*: the bank sets the amount aside. How the order ends decides what is taken:

| The order ends as | Taken from the card |
|---|---|
| `DELIVERED` | the full price |
| `CANCELLED` | nothing, half of the food or all of it, depending on how far the kitchen was |
| `REJECTED` | nothing |

The status comes first and the money follows. Food that was handed over stays handed over, even if the card provider is down. In the same locked step that ends the order, the service notes what is owed in `unsettled`, and then `settle` sends it. If no answer comes, `processTimeouts` sends the same request again until one does.

Refunds for missing dishes work the same way. Each one has its own key, which stays the same when it is sent again, so the customer gets the money once.

### Every status change is checked in one place

```mermaid
stateDiagram-v2
    [*] --> PLACED : placeOrder
    PLACED --> ACCEPTED : restaurant accepts
    PLACED --> REJECTED : restaurant rejects or stays silent
    PLACED --> CANCELLED : free
    ACCEPTED --> READY : food is ready
    ACCEPTED --> REJECTED : kitchen can't make it
    ACCEPTED --> CANCELLED : half of the food
    READY --> PICKED_UP : assigned partner
    READY --> CANCELLED : all of the food
    PICKED_UP --> DELIVERED
    DELIVERED --> [*]
    REJECTED --> [*]
    CANCELLED --> [*]
```

`OrderStatus` holds this table, and `Order.moveTo` refuses everything else. Nobody can deliver food that was never picked up.

### Ask one partner at a time

`DispatchService` looks for free partners within 3 km of the restaurant, then 6, then 10. The best one gets the offer for 30 seconds. If they decline or don't answer, the next one is asked, and nobody is asked twice for the same order. If nobody is left, the order waits. As soon as a partner becomes free, the oldest waiting order is offered first.

The nearest partner isn't always the best. If the food needs 15 more minutes, someone two minutes away would stand at the counter. `BalancedAssignmentStrategy` prefers the partner who arrives when the food is ready, and helps those who have waited longest for work.

To find partners nearby, `GridIndex` cuts the map into cells of about 1 km. A search reads only the cells around the restaurant, so it costs the same in a small town and in a big city.

<a id="4-how-an-order-flows"></a>
## 4. <a name="h-04-how-an-order-flows"><img src="images/icons/heading/README/04-how-an-order-flows.svg" height="36" align="middle" alt="How an order flows"></a>

```mermaid
sequenceDiagram
    actor C as Customer
    participant S as FoodDeliveryService
    participant P as PaymentGateway
    participant D as DispatchService
    actor R as Partner
    C->>S: checkout(dropoff)
    S-->>C: Quote q7: 25.58, valid 5 minutes
    C->>S: placeOrder(q7, "tap-1")
    Note over S: use up the quote, reserve dishes, count the coupon
    S->>P: authorize("q7", 25.58)
    P-->>S: approved
    S-->>C: order PLACED
    Note over S: the restaurant calls acceptOrder: ACCEPTED
    S->>D: request(pickup, food ready at)
    D->>R: offer, 30 seconds
    R->>S: acceptOffer
    Note over S: markReady: READY, then pickUp: PICKED_UP
    R->>S: deliver
    Note over S: DELIVERED, 25.58 owed
    S->>P: capture(25.58)
```

If something fails during `placeOrder`, such as a sold-out dish or a declined card, the dishes, the coupon and the quote are given back. The customer can try again with the same quote until it expires.

The app sends a key such as "tap-1" with each attempt. The first request with a key does the work. Others with the same key wait for it and get the same order.

<a id="5-when-two-users-act-at-once"></a>
## 5. <a name="h-05-when-two-users-act-at-once"><img src="images/icons/heading/README/05-when-two-users-act-at-once.svg" height="36" align="middle" alt="When two users act at once"></a>

Each order has its own lock. The customer, the restaurant, the partner and the timer take turns on one order, while different orders never wait for each other.

- **The customer cancels as the restaurant accepts.** Whoever gets the lock first wins. If the restaurant wins, cancelling now costs half of the food. The app passes the fee the customer saw, here zero, and `cancel` refuses if the real fee is higher. Nobody pays a fee they didn't agree to.
- **Two orders want the same partner.** The partner's state is an immutable `PartnerState` in an `AtomicReference`. `compareAndSet` changes it from `AVAILABLE` to `OFFERED` only if nobody else did so first. The order that loses tries its next candidate.
- **Two customers order the last portion.** The same trick works on the number of portions. The second customer reads "has sold out", and nothing is held on their card.
- **Fifty people use a coupon with ten uses.** Checking and counting happen in one synchronized step when the order is placed. Ten succeed.
- **An offer expires as the partner accepts.** Everything about one order's search for a partner runs under one monitor, so exactly one of the two happens.

Messages to the apps are sent after the locks are released. A slow or broken app can't block an order. Two messages may arrive in the wrong order, so each has a version number and the app keeps the highest.

`FoodDeliveryServiceTest` runs these races with virtual threads: 20 orders for 10 partners, and 30 orders accepted and cancelled at the same moment.

<a id="6-what-changes-at-scale"></a>
## 6. <a name="h-06-what-changes-at-scale"><img src="images/icons/heading/README/06-what-changes-at-scale.svg" height="36" align="middle" alt="What changes at scale"></a>

- **The order** lives in a relational database. What is locked here becomes one transaction that also writes the message or payment to send into an *outbox* table. A worker sends what is in there, which is what `unsettled` and `unsentRefunds` do in memory.
- **Locations** arrive every few seconds from each partner. They go to Redis, which can search by distance, and disappear if a partner falls silent.
- **Finding partners** runs per city zone. Every second or two, one job matches all waiting orders with all free partners, which gives better results than one order after another.
- **Search** reads its own index of restaurants and is cached for a short time.
- **The timer** no longer goes through all orders. Each deadline becomes a delayed message.

<a id="7-run-it"></a>
## 7. <a name="h-07-run-it"><img src="images/icons/heading/README/07-run-it.svg" height="36" align="middle" alt="Run it"></a>

From the repository root:

```bash
mvn -pl food-delivery-system verify                      # build and test
mvn -q -pl food-delivery-system compile exec:java        # demo: an evening from the first order to the rush hour
```

To read the code, start with `placeOrder`, then `deliver` and `settle`, then `DispatchService.offerNext`.

In an interview, write the order states, `placeOrder` and `offerNext`. Coupons, ratings and refunds are there to talk about.
