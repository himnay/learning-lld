# <span style="color:hsl(201,80%,58%)">Online Bookstore</span>

Design an online shop for books: people search, read reviews, buy printed books and e-books, and order books that aren't out yet.

**The design in one breath:** people look for a *work*, but they buy an *edition* of it, such as the paperback. Printed editions have a *shelf*, which counts the copies and keeps the queue of customers waiting for more. An e-book has no copies, so buying one means getting a *licence*, once. A preorder is a promise: the card is charged on release day. The search has its own index, which is rebuilt from the catalogue a moment after each change, so searching and selling don't get in each other's way.

This page is the explanation you can give aloud. The questions that usually come next are in [FOLLOW-UPS.md](FOLLOW-UPS.md).

This is the largest module in the repository. In an interview, choose one half of it: either *orders*, which this page tells, or *search and ratings*, which are explained in [FOLLOW-UPS.md](FOLLOW-UPS.md#4-search-ratings-and-recommendations).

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

- **Search** by words, with typing mistakes forgiven, and narrow the result by category, format or price.
- **Buy** printed books and e-books in one order.
- **Order what isn't there:** a sold-out book (*backorder*) or one that isn't out yet (*preorder*).
- **Cancel** what hasn't been sent, and **return** an e-book that wasn't downloaded.
- **Reviews,** recommendations, and alerts when a price drops.

The system must guarantee:

- a copy is never promised to two customers;
- whoever waits longer is served first;
- nobody pays twice, and nobody buys the same e-book twice;
- money that has to go back does go back, even if the payment provider is down at that moment.

Assumptions to agree on first:

- A preorder costs the lowest price the book had between the order and the release.
- Printed books cost 3.99 for shipping, or nothing from 35.00 on.
- An e-book can be returned within 7 days, if it wasn't downloaded.
- One shop, one currency, one warehouse.

<a id="2-the-main-objects"></a>
## 2. <a name="h-02-the-main-objects"><img src="images/icons/heading/README/02-the-main-objects.svg" height="36" align="middle" alt="The main objects"></a>

```mermaid
classDiagram
    direction LR
    class OrderService {
        +checkout(key, customerId, items, allowBackorder) Order
        +cancel(orderId, isbn) Money
        +returnEbook(orderId, isbn) Money
        +ship(orderId) List~OrderLine~
        +receiveStock(isbn, quantity)
        +releaseDue() int
        +retryRefunds() int
    }
    class Order {
        customerId
        shipping
    }
    class OrderLine {
        isbn
        quantity
        unitPrice
        +status() LineStatus
    }
    class Shelf {
        onHand
        reserved
        onSale
        waiting
        preorders
    }
    class Library {
        +claim(customerId, isbn, orderId)
        +grant(customerId, isbn, orderId)
        +downloadLink(customerId, isbn, deviceId) String
    }
    class CatalogService {
        +edition(isbn) Edition
        +lowestPriceSince(isbn, since) Money
    }
    class Work {
        <<record>>
        title
        authors
    }
    class Edition {
        <<record>>
        isbn
        format
        price
        releaseDate
    }
    class SearchIndex {
        +refresh() long
        +search(query) SearchResult
    }
    class PaymentGateway {
        <<interface>>
        +charge(key, customerId, amount) Charge
        +undo(chargeKey)
        +refund(key, chargeId, amount)
    }
    OrderService "1" o-- "*" Order
    Order "1" *-- "*" OrderLine
    OrderService "1" *-- "*" Shelf
    OrderService --> Library
    OrderService --> CatalogService
    OrderService --> PaymentGateway
    CatalogService "1" o-- "*" Work
    CatalogService "1" o-- "*" Edition
    Edition "*" --> "1" Work : workId
    SearchIndex --> CatalogService
```

- `Work` is the book as it was written, `Edition` is one form of it that you can buy, with its own ISBN and price.
- `OrderService` sells. An `Order` has one `OrderLine` for each edition, and each line goes its own way: the e-book is delivered at once, the paperback next week.
- `Shelf` holds everything about the copies of one edition: how many are there, how many are promised, and who is waiting.
- `Library` knows which e-books each customer owns, and on which devices they read.
- `SearchIndex` answers searches. `RatingService`, `RecommendationService` and `AlertService` listen to what happens and do their own work.

`Bookstore` puts all of them together.

<a id="3-the-decisions-that-matter"></a>
## 3. <a name="h-03-the-decisions-that-matter"><img src="images/icons/heading/README/03-the-decisions-that-matter.svg" height="36" align="middle" alt="The decisions that matter"></a>

### The status belongs to the line, not to the order

One order can hold an e-book, a paperback from the shelf and a book that comes out in March. "Shipped" or "cancelled" is true for one of them, not for the order. So each line has its own status, and can be cancelled and refunded on its own.

```mermaid
stateDiagram-v2
    [*] --> READY_TO_SHIP : copy in stock
    [*] --> BACKORDERED : sold out
    [*] --> PREORDERED : not released
    [*] --> DELIVERED : e-book
    PREORDERED --> CHARGING : release day
    CHARGING --> PREORDERED : no answer
    CHARGING --> READY_TO_SHIP : paid
    CHARGING --> BACKORDERED : paid, sold out
    CHARGING --> DELIVERED : paid e-book
    CHARGING --> CANCELLED : declined
    BACKORDERED --> READY_TO_SHIP : copies arrive
    READY_TO_SHIP --> SHIPPED : ship
    SHIPPED --> DELIVERED : deliver
    PREORDERED --> CANCELLED : cancel
    BACKORDERED --> CANCELLED : cancel
    READY_TO_SHIP --> CANCELLED : cancel
    DELIVERED --> REFUNDED : e-book returned
```

### Waiting customers come first, always

When copies arrive, the queue is served before anybody else can buy them. If the first customer needs two copies and only one has arrived, that copy waits for them. This is strict, and now and then a copy lies there for a few days. But without the rule, someone who wants many copies might wait forever, because others keep taking the single ones.

### An e-book is claimed before it is paid

An e-book can't be sold out. The danger is that one customer buys it twice, for instance in two browser tabs. So a checkout first *claims* the licence. The second tab finds the claim and is refused, before any money moves. If the payment succeeds, the claim becomes the licence. If not, it is taken back.

### A preorder is charged on release day

Shortly after midnight the job `releaseDue` goes through the preorders, in the order they were placed. For each one it finds the lowest price, charges the card, and hands out the e-book or sets a copy aside. Only when the last preorder is done does the book go on normal sale. So nobody who comes at 00:01 can overtake someone who ordered months ago.

### Each payment has a key, and each refund is written down

An answer from the payment provider can get lost, and then we don't know whether the card was charged. What we do depends on whether we still want the money:

- **On release day we do.** The line goes back to the front of the queue, and the next run charges it again, with the same key and the same amount. The provider recognises the key.
- **At checkout we don't.** The customer sees an error, and the order isn't placed. So we call `undo` for that key, which gives the money back if it was taken.

An `undo` or a refund can fail as well. That is why it is noted first. The cancellation counts at once, and `retryRefunds` sends the refund until the provider has confirmed it.

<a id="4-how-an-order-flows"></a>
## 4. <a name="h-04-how-an-order-flows"><img src="images/icons/heading/README/04-how-an-order-flows.svg" height="36" align="middle" alt="How an order flows"></a>

An order for a paperback and an e-book:

```mermaid
sequenceDiagram
    actor C as Customer
    participant O as OrderService
    participant L as Library
    participant S as Shelf
    participant P as PaymentGateway
    C->>O: checkout(key, cart)
    O->>L: claim the e-book
    O->>S: set one paperback aside
    O->>P: charge(books + tax + shipping)
    alt paid
        P-->>O: approved
        O->>L: grant the e-book
        O-->>C: order, e-book DELIVERED, paperback READY_TO_SHIP
    else declined, or no answer
        O->>S: give the paperback back
        O->>L: release the claim
        O-->>C: error, nothing is kept
    end
```

Later the warehouse calls `ship`, and the copy leaves the shelf. No lock is held while the provider works, because that can take seconds.

<a id="5-when-two-users-act-at-once"></a>
## 5. <a name="h-05-when-two-users-act-at-once"><img src="images/icons/heading/README/05-when-two-users-act-at-once.svg" height="36" align="middle" alt="When two users act at once"></a>

- **Eight customers want the last copy.** Each shelf has its own lock. One customer gets the copy, and the others are told it is sold out or join the queue.
- **Two orders with the same books in a different order.** A checkout locks one shelf at a time and lets go before the next. So two checkouts can't block each other. If a later book is missing, the earlier ones are put back.
- **A double click on "Buy".** Both clicks carry the same key. The second gets the same order.
- **A customer returns an e-book while downloading it.** Both need the customer's account, which has a lock. One of them wins, and the other is refused.
- **The shop stops selling a book while someone is paying for it.** The shelf is closed at once. When the payment is through, the checkout sees the closed shelf and gives the money back, instead of waiting for copies that will never come.

`ConcurrencyTest` lets eight threads shop, cancel, return and search at random, while the release day passes and the payment provider fails now and then. At the end, copies, queues, licences and money have to add up.

<a id="6-what-changes-at-scale"></a>
## 6. <a name="h-06-what-changes-at-scale"><img src="images/icons/heading/README/06-what-changes-at-scale.svg" height="36" align="middle" alt="What changes at scale"></a>

- **Shelves become rows:** `UPDATE stock SET reserved = reserved + 1 WHERE isbn = ? AND on_hand - reserved >= 1`. The queue is a table, sorted by the time of the order.
- **Open refunds go into an outbox table,** saved together with the cancellation. A worker sends them.
- **Search goes to Elasticsearch.** It works like the small index here, and the catalogue tells it which books have changed.
- **A big release** has 50,000 preorders at midnight. The charges can run in parallel, as long as the copies are given out in order.
- **E-book files** come from a CDN, with links that are valid for a few minutes.
- **Recommendations** are calculated at night and only looked up during the day.

<a id="7-run-it"></a>
## 7. <a name="h-07-run-it"><img src="images/icons/heading/README/07-run-it.svg" height="36" align="middle" alt="Run it"></a>

From the repository root:

```bash
mvn -pl online-bookstore verify                      # build and test
mvn -q -pl online-bookstore compile exec:java        # demo in ten short parts
```

To read the code, start with `OrderService.checkout` and `place`, then `receiveStock` and `releaseDue`. `Shelf` and `OrderLine` are the data behind them. For the search, begin with `SearchIndex.refresh`, then `search`.

In an interview, write `Shelf`, `OrderLine` and `checkout`. Describe the release job with the state diagram.
