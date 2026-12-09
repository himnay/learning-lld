# Online Bookstore

> Design an online bookstore. Readers search a catalog of books sold in several formats, filter by facets, read and write reviews, and get recommendations. They buy printed books, which run out, and e-books, which never run out but must never be bought twice. Books not yet out are preordered and charged on release day at the lowest price they had since the order. Owned e-books are downloaded through signed, single-use links to a limited number of devices, and readers can watch a book for a price drop or for copies coming back.

A bookstore looks like a shop with a search box. The hard parts are elsewhere:
- **Works and editions.** *The Clockwork Orchard* is one book to a reader but three products to the store: a hardcover, a paperback and an e-book, each with its own ISBN, price and stock. Search shows works; filters, carts and stock are about editions. "Hardcover under 10" must not match a book whose hardcover costs 24.99 and whose e-book costs 9.99.
- **Search quality.** Typos ("clokwork orchrd"), accents ("cafe" for "Café"), plurals, a query with a word no book has, an ISBN pasted with hyphens, and facet counts that still show the other formats after one is ticked.
- **Search freshness and paging.** Prices and ratings change all the time. The index must catch up within seconds without locking readers, and page 2 must not repeat or skip a book when the index changes between pages.
- **Ratings people can trust.** One 5-star review must not outrank a book with twenty reviews averaging 4.8; one helpful vote out of one must not outrank 9 out of 10; percentages must add up to 100; text is moderated, and an edit must not take a review offline.
- **Recommendations.** "Customers who bought this also bought" without everyone being sent the bestseller, the next book of a series first, something sensible for a brand-new customer, and a bestseller list that forgets last month.
- **Two kinds of goods.** Printed books run out, wait in backorder queues and ship. E-books never run out, but a customer must not buy the same one twice, even from two tabs at once, and a refund must not race a download.
- **Preorders.** Not charged at checkout. On release day they are charged in the order placed, at the lowest price since each order, and scarce copies go to the earliest. An order placed at 00:02, before the release job has run, must not overtake them. The card processor may be down at midnight.
- **Digital rights.** Download links that cannot be forged, replayed, shared or used after a refund; signing keys that rotate without breaking links; limits on devices so one account does not supply a book club.

This module models all of it in memory:
- A catalog of works and editions: ISBN-13 and ISBN-10 validation and conversion, nested categories, series, and every price each edition has had.
- A search index built like a small Lucene: an analyzer (accents, case, plurals), immutable segments with deletion sets, near-real-time refresh that rebuilds changed works from the source of truth, lock-free readers on snapshots, merging, BM25 with field boosts, typo tolerance with "did you mean", all words required unless no book has them all, disjunctive facet counts, filters that hold for one edition, ISBN lookup, cursor paging bound to a snapshot, and autocomplete ranked by popularity.
- Ratings and reviews: one per customer per work, moderation, edits that wait while the old version stays live, Bayesian averages, helpfulness ranked by the Wilson lower bound, percentages by the largest remainder, verified purchases.
- Recommendations: item-to-item cosine similarity over distinct buyers with a minimum support, next in series, a cold start from what sells now, and bestsellers with exponential time decay kept by forward decay.
- Orders: licence claims for e-books, copies held one shelf at a time with rollback, strict first-come backorder queues, tax by format, a free-shipping threshold, idempotent checkout, cancellations with refunds, e-book returns until downloaded, preorders charged by a release job with a price guarantee, safe retries when the processor fails, and withdrawals that cannot strand a line.
- A library of licences and devices: HMAC-signed, single-use, expiring download links, key rotation, watermarks, a device limit, and a sliding-window limit on removing devices.
- Price-drop and back-in-stock alerts that tell only as many people as there are copies.
- Scrubbers that recompute every invariant: copies against lines, money against the processor, licences against lines, star counts against reviews, co-purchase counts against histories, and the search index against the catalog.

---

## Table of Contents

1. [Problem Statement](#1-problem-statement)
2. [Clarifying Questions](#2-clarifying-questions)
3. [Requirements](#3-requirements)
4. [Use Case Diagram](#4-use-case-diagram)
5. [Core Entities](#5-core-entities)
6. [Class Diagram](#6-class-diagram)
7. [Sequence Diagram: Checking Out a Mixed Cart](#7-sequence-diagram-checking-out-a-mixed-cart)
8. [Sequence Diagram: Release Day](#8-sequence-diagram-release-day)
9. [Sequence Diagram: A Search, From Query to Page](#9-sequence-diagram-a-search-from-query-to-page)
10. [Sequence Diagram: Downloading an E-book](#10-sequence-diagram-downloading-an-e-book)
11. [State Machine Diagrams](#11-state-machine-diagrams)
12. [Activity Diagram: The Release Job](#12-activity-diagram-the-release-job)
13. [Catalog and ISBNs in Detail](#13-catalog-and-isbns-in-detail)
14. [Search in Detail](#14-search-in-detail)
15. [Ratings and Reviews in Detail](#15-ratings-and-reviews-in-detail)
16. [Recommendations in Detail](#16-recommendations-in-detail)
17. [Orders, Backorders and Preorders in Detail](#17-orders-backorders-and-preorders-in-detail)
18. [E-books in Detail](#18-e-books-in-detail)
19. [Alerts in Detail](#19-alerts-in-detail)
20. [Data Flow Diagram](#20-data-flow-diagram)
21. [Design Patterns, Principles and Best Practices](#21-design-patterns-principles-and-best-practices)
22. [Concurrency and Thread Safety](#22-concurrency-and-thread-safety)
23. [Edge Cases and Cross-Questions](#23-edge-cases-and-cross-questions)
24. [Scaling to Production](#24-scaling-to-production)
25. [Design Decisions and Trade-offs](#25-design-decisions-and-trade-offs)
26. [Interview Q&A](#26-interview-qa)
    - [Q1. Why separate works from editions?](#q1-why-separate-works-from-editions)
    - [Q2. How does search stay fresh without slowing down writers or readers?](#q2-how-does-search-stay-fresh-without-slowing-down-writers-or-readers)
    - [Q3. Why rebuild documents from the catalog instead of applying the change events?](#q3-why-rebuild-documents-from-the-catalog-instead-of-applying-the-change-events)
    - [Q4. How does the ranking work, and why boost fields?](#q4-how-does-the-ranking-work-and-why-boost-fields)
    - [Q5. How do you handle typos without matching everything?](#q5-how-do-you-handle-typos-without-matching-everything)
    - [Q6. A query matches nothing. What then?](#q6-a-query-matches-nothing-what-then)
    - [Q7. Why do facet counts ignore their own filter?](#q7-why-do-facet-counts-ignore-their-own-filter)
    - [Q8. "Hardcover under 10" shows a book whose hardcover costs 24.99. Why, and how do you fix it?](#q8-hardcover-under-10-shows-a-book-whose-hardcover-costs-2499-why-and-how-do-you-fix-it)
    - [Q9. Why cursors instead of page numbers?](#q9-why-cursors-instead-of-page-numbers)
    - [Q10. How does autocomplete work, and how would you scale it?](#q10-how-does-autocomplete-work-and-how-would-you-scale-it)
    - [Q11. Someone pastes an ISBN. What happens?](#q11-someone-pastes-an-isbn-what-happens)
    - [Q12. Why not sort by average rating?](#q12-why-not-sort-by-average-rating)
    - [Q13. How do you rank the most helpful reviews?](#q13-how-do-you-rank-the-most-helpful-reviews)
    - [Q14. How do you stop review fraud?](#q14-how-do-you-stop-review-fraud)
    - [Q15. How does "customers who bought this also bought" work, and why cosine?](#q15-how-does-customers-who-bought-this-also-bought-work-and-why-cosine)
    - [Q16. What does a new customer see?](#q16-what-does-a-new-customer-see)
    - [Q17. How do you keep a bestseller list that forgets old sales without recomputing everything?](#q17-how-do-you-keep-a-bestseller-list-that-forgets-old-sales-without-recomputing-everything)
    - [Q18. How do you stop a customer buying the same e-book twice, even from two tabs?](#q18-how-do-you-stop-a-customer-buying-the-same-e-book-twice-even-from-two-tabs)
    - [Q19. How do you sell the last copy to exactly one shopper, across a cart of several books, without deadlocks?](#q19-how-do-you-sell-the-last-copy-to-exactly-one-shopper-across-a-cart-of-several-books-without-deadlocks)
    - [Q20. Why serve backorders strictly in order? Isn't that wasteful?](#q20-why-serve-backorders-strictly-in-order-isnt-that-wasteful)
    - [Q21. The customer double-clicks "Place order".](#q21-the-customer-double-clicks-place-order)
    - [Q22. How are tax and shipping worked out, and what happens to shipping on a cancellation?](#q22-how-are-tax-and-shipping-worked-out-and-what-happens-to-shipping-on-a-cancellation)
    - [Q23. A refund and a download race for the same e-book. Who wins?](#q23-a-refund-and-a-download-race-for-the-same-e-book-who-wins)
    - [Q24. Why not charge preorders at checkout, or authorize at checkout and capture on release day?](#q24-why-not-charge-preorders-at-checkout-or-authorize-at-checkout-and-capture-on-release-day)
    - [Q25. How does the price guarantee work?](#q25-how-does-the-price-guarantee-work)
    - [Q26. Copies are scarce on release day. Who gets them?](#q26-copies-are-scarce-on-release-day-who-gets-them)
    - [Q27. Someone orders at 00:02 on release day, before the job has run. And at 00:30, after it?](#q27-someone-orders-at-0002-on-release-day-before-the-job-has-run-and-at-0030-after-it)
    - [Q28. The card processor is down at midnight. What happens?](#q28-the-card-processor-is-down-at-midnight-what-happens)
    - [Q29. The release job crashes halfway. What then?](#q29-the-release-job-crashes-halfway-what-then)
    - [Q30. How would you charge 50,000 preorders at midnight?](#q30-how-would-you-charge-50000-preorders-at-midnight)
    - [Q31. The publisher delays the release.](#q31-the-publisher-delays-the-release)
    - [Q32. An edition is withdrawn while orders are in flight.](#q32-an-edition-is-withdrawn-while-orders-are-in-flight)
    - [Q33. How do download links work, and why HMAC?](#q33-how-do-download-links-work-and-why-hmac)
    - [Q34. A link is shared on a forum.](#q34-a-link-is-shared-on-a-forum)
    - [Q35. How do you rotate signing keys without breaking links?](#q35-how-do-you-rotate-signing-keys-without-breaking-links)
    - [Q36. Why limit device removals, and why a sliding window?](#q36-why-limit-device-removals-and-why-a-sliding-window)
    - [Q37. Watermarks or DRM?](#q37-watermarks-or-drm)
    - [Q38. 10,000 people watch a sold-out book and 3 copies arrive.](#q38-10000-people-watch-a-sold-out-book-and-3-copies-arrive)
    - [Q39. How do you know nothing is out of step?](#q39-how-do-you-know-nothing-is-out-of-step)
    - [Q40. What would you add next?](#q40-what-would-you-add-next)
27. [Complexity](#27-complexity)
28. [Interview Plan (60-90 min)](#28-interview-plan-60-90-min)
29. [Project Structure and How to Run](#29-project-structure-and-how-to-run)

---

## 1. Problem Statement

An online bookstore sells books in several formats.
- **Catalog.** A *work* (title, authors, series, category, language, description) is sold as *editions*: hardcover, paperback, e-book or audiobook, each with an ISBN, a price and a release date. Prices change, and editions can be withdrawn.
- **Search.** Readers search by words, typos included, or by ISBN; filter by category, author, language, format, price and rating; sort by relevance, price, rating or date; page through the results; and get suggestions as they type.
- **Reviews.** Customers rate works and write reviews, and other customers vote reviews helpful or not. Text is moderated.
- **Recommendations.** "Customers who bought this also bought", picks for one customer, and bestsellers by category.
- **Orders.** A cart may mix printed books and e-books. Printed books have stock and ship; when they run out, a customer may accept a backorder. E-books go to the customer's library at once. Lines can be cancelled until they ship, and e-books returned within 7 days if never downloaded.
- **Preorders.** Editions not yet released can be ordered. They are charged on release day at the lowest price since the order, and copies go to the earliest preorders first.
- **E-books.** Customers download owned e-books to registered devices through links that expire and work once.
- **Alerts.** Customers watch an edition for a price drop or for copies coming back.

## 2. Clarifying Questions

| Question | Assumption |
|---|---|
| What is a "book"? | A work, sold as editions. Search returns works (one result per book, listing its formats); carts, prices, stock and orders are per edition, that is per ISBN. |
| ISBNs? | Stored as ISBN-13. ISBN-10 input, including an X check digit, is converted. Check digits are verified; hyphens and spaces are ignored. |
| Categories? | A path such as `Fiction/Fantasy/Epic Fantasy`. Filtering by `Fiction` includes everything below it. |
| How fresh must search be? | Near real time: a change can be found after the next refresh (about a second in production). Orders always read the catalog, never the index. |
| Typos? | Words of 4 to 7 letters may contain one typo, longer words two, words of 3 letters or fewer none. Exact matches score above corrected ones. |
| Several words? | Every word must match. Only when no book has them all are books with some of them shown, flagged as relaxed. |
| Sorting by rating? | By a Bayesian average: each work starts with 10 imaginary ratings at the store's mean. The average shown, and the star filter, use the plain average. |
| Reviews? | One per customer per work; writing again edits it. A plain rating is published at once; text waits for moderation, and while an edit waits the old version stays live. |
| Payment? | One charge at checkout for what can be delivered now: books, tax and shipping. Preorders are charged by the release job. The processor is idempotent per key; it may decline, or fail without saying whether it charged. |
| Tax and shipping? | Printed books 0%, digital 5%, rounded half up on each line. Shipping is 3.99 below 35.00 of printed books paid at checkout and free from there. Preorders ship free. |
| Out of stock? | Refused, unless the customer accepts a backorder: the line is then paid and waits in a strict first-come queue for that edition. |
| Preorders? | Released at midnight store time. A release job charges them in the order placed; until it has finished with an edition, new orders for it are preorders too. |
| Price guarantee? | A preorder pays the lowest price its edition had between the order and the first attempt to charge it. |
| E-book limits? | Bought once per customer. Up to 5 devices; at most 2 removals in any 30 days. Download links last 5 minutes and work once. |
| Returns? | E-books within 7 days if not downloaded. Printed books can be cancelled until they ship; returns of delivered goods are in the [e-commerce-website](../e-commerce-website/) module. |
| Withdrawn editions? | No longer sold or found. Preorders and backorders are cancelled and refunded, lines with copies set aside still ship, and owned e-books stay readable. |
| Out of scope | Accounts and addresses, carts and coupons ([shopping-cart-system](../shopping-cart-system/)), several warehouses and payment sagas ([e-commerce-website](../e-commerce-website/)), gift cards, subscriptions, real DRM encryption, audiobook streaming, marketplace sellers. Discussed in the Q&A. |

## 3. Requirements

**Functional**
- Catalog: add works and editions (validating ISBNs, prices and authors), change prices (keeping the history), withdraw editions, list a series in order, find the lowest price since a moment.
- Search:
  - full text over title, authors, series, category and description, with boosts, typo tolerance, "did you mean" and relaxed matching;
  - ISBN-10 and ISBN-13 lookup;
  - filters and facet counts for category (with subcategories), author, language, format, price band and rating;
  - sorting by relevance, price either way, rating and newest; cursor paging; autocomplete;
  - near-real-time refresh and segment merging.
- Ratings: submit or edit a review, moderate, vote, list by helpfulness or date, summaries with percentages, verified purchases.
- Recommendations: also bought, picks for a customer (series, similar, popular), bestsellers by category.
- Orders:
  - checkout with an idempotency key, mixing printed books, e-books and preorders, with backorders if accepted;
  - ship, deliver, cancel with refunds (shipping included when due), return e-books;
  - receive stock (serving backorders first), run the release job, cancel what waits for a withdrawn edition;
  - stock levels and queue positions.
- Library: licences, devices, signed download links, redemption, sweeping used links, key rotation.
- Alerts: price-drop watches and back-in-stock watches.
- A `check()` on every service.

**Non-functional**
- **Never oversell.** Copies set aside never exceed copies on hand.
- **Never sell one customer the same e-book twice**, however many tabs check out at once.
- **Fair queues.** Backorders are served in order, and no new order or late preorder takes copies ahead of them.
- **Money adds up.** The processor's books equal what the orders say they took; every cancelled line is refunded exactly once.
- **Search never blocks.** Readers take no lock; one refresh at a time builds a new snapshot; no change is lost between a write and a refresh.
- **Stable paging.** The pages of one search never repeat or skip a result, even while the index changes.
- **Links cannot be forged or replayed**, and a link issued before a refund stops working after it.
- **No deadlocks.** One lock order; the processor is never called with a lock held; the concurrent test runs under a timeout.

## 4. Use Case Diagram

```mermaid
flowchart LR
    reader(("Reader"))
    customer(("Customer"))
    moderator(("Moderator"))
    staff(("Store staff"))
    jobs(("Background jobs"))
    processor(("Card processor"))

    subgraph store["Online bookstore"]
        uc1["Search, filter and page"]
        uc2["Autocomplete"]
        uc3["Read reviews and recommendations"]
        uc4["Check out a cart"]
        uc5["Preorder"]
        uc6["Cancel, return an e-book"]
        uc7["Review and vote"]
        uc8["Register devices, download"]
        uc9["Watch a price or a restock"]
        uc10["Moderate reviews"]
        uc11["Add editions, reprice, withdraw"]
        uc12["Receive stock, ship"]
        uc13["Release preorders"]
        uc14["Refresh and merge the index"]
        uc15["Charge and refund"]
    end

    reader --> uc1 & uc2 & uc3
    customer --> uc4 & uc5 & uc6 & uc7 & uc8 & uc9
    moderator --> uc10
    staff --> uc11 & uc12
    jobs --> uc13 & uc14
    uc4 & uc6 & uc13 -. "charge or refund" .-> uc15
    uc15 --- processor
```

## 5. Core Entities

| Entity | What it is |
|---|---|
| `Isbn` | 13 digits with a valid check digit. Parses ISBN-10 (with X) and converts back. |
| `Work` | The book as readers know it: id, title, authors, an optional `Series` (name and number), a category path, a language and a description. |
| `Edition` | One sellable format of a work: ISBN, `Format`, price, release date, withdrawn. Immutable; a change makes a new value. |
| Price history | Every price an edition has had, and when. Answers "the lowest price since". |
| `WorkDoc`, `EditionDoc` | A work as the index stores it: terms per field, field lengths, autocomplete phrases, rating totals, and its sellable editions. |
| `Segment` | An immutable batch of documents: postings, field length sums, an ISBN map and a sorted phrase map. |
| `Snapshot` | One version of the index: segments, a deletion set per segment, and the rating prior. Never changes once published. |
| `SearchQuery`, `SearchResult` | A query (text, filters, sort, page size, cursor) and its answer (hits, total, facet counts, next cursor, relaxed, "did you mean", snapshot version). |
| Review | One customer's rating of one work: the published version, a version waiting for moderation, a rejection, verified, votes. |
| `RatingSummary` | Count, average, Bayesian average and the percentage for each star. |
| `Recommendation` | A work and the reason it is shown. |
| `Order` | Key, cart fingerprint, lines, shipping, the checkout charge, whether shipping was refunded. |
| `OrderLine` | One edition in an order: quantity, price, tax, stage, charge, refund, and whether copies are held or queued. |
| Shelf | One edition's stock and release state: on hand, reserved, received, shipped, on sale, closed, a waiting queue and a preorder queue. |
| Licence | One customer's right to one e-book: PENDING (being bought), ACTIVE or REVOKED, with downloads and devices. |
| Signed link | `keyId.claims.signature`: customer, ISBN, device, expiry and a single-use id, signed with HMAC-SHA256. |
| Watch | A price target, or a place in a back-in-stock queue. |

## 6. Class Diagram

```mermaid
classDiagram
    class Bookstore {
        +catalog CatalogService
        +search SearchIndex
        +ratings RatingService
        +recommendations RecommendationService
        +orders OrderService
        +library Library
        +alerts AlertService
        +withdraw(isbn) Edition
        +check() List
    }
    class CatalogService {
        +addWork(work)
        +addEdition(edition)
        +changePrice(isbn, price)
        +withdraw(isbn)
        +lowestPriceSince(isbn, since) Money
        +series(name) List
    }
    class CatalogListener {
        <<interface>>
        +workChanged(work)
        +editionChanged(before, now)
    }
    class SearchIndex {
        -dirty Set
        -current Snapshot
        +refresh() long
        +merge()
        +search(query) SearchResult
        +suggest(prefix, limit) List
    }
    class Snapshot {
        +version long
        +segments List
        +deleted List
        +prior Prior
    }
    class Segment {
        +docs List
        +postings Map
        +phrases NavigableMap
    }
    class RatingService {
        +submit(customer, work, stars, text) String
        +moderate(id, approve, reason)
        +vote(voter, id, helpful)
        +summary(work) RatingSummary
    }
    class RecommendationService {
        +purchased(customer, works, at)
        +alsoBought(work, limit) List
        +forCustomer(customer, limit) List
        +bestsellers(category, limit) List
    }
    class OrderService {
        +checkout(key, customer, items, backorder) Order
        +ship(order) List
        +cancel(order, isbn) Money
        +returnEbook(order, isbn) Money
        +receiveStock(isbn, copies)
        +releaseDue() int
        +cancelWaiting(isbn) int
    }
    class Order {
        +id() String
        +lines() List
        +shipping() Money
        +checkoutCharged() Money
    }
    class OrderLine {
        +status() LineStatus
        +total() Money
    }
    class Shelf {
        onHand int
        reserved int
        onSale boolean
        closed boolean
        waiting Deque
        preorders Deque
    }
    class Library {
        +claim(customer, isbn, order)
        +grant(customer, isbn, order)
        +revokeUnlessDownloaded(customer, isbn, order)
        +registerDevice(customer, device)
        +downloadLink(customer, isbn, device) String
        +redeem(link) Download
    }
    class LinkSigner {
        +rotate()
        sign(claims) String
        verify(link) LinkClaims
    }
    class AlertService {
        +watchPrice(customer, isbn, target)
        +watchStock(customer, isbn)
    }
    class PaymentGateway {
        <<interface>>
        +charge(key, customer, amount) Charge
        +refund(key, charge, amount)
    }

    Bookstore *-- CatalogService
    Bookstore *-- SearchIndex
    Bookstore *-- RatingService
    Bookstore *-- RecommendationService
    Bookstore *-- OrderService
    Bookstore *-- Library
    Bookstore *-- AlertService
    SearchIndex ..|> CatalogListener
    AlertService ..|> CatalogListener
    CatalogService --> CatalogListener : notifies
    SearchIndex --> Snapshot
    Snapshot o-- Segment
    SearchIndex ..> RatingService : rating totals
    OrderService --> Library : claims and grants
    OrderService --> PaymentGateway
    OrderService *-- Shelf
    OrderService *-- Order
    Order *-- OrderLine
    OrderService ..> RecommendationService : purchases
    OrderService ..> AlertService : back in stock
    Library --> LinkSigner
    RatingService ..> OrderService : verified purchase
```

## 7. Sequence Diagram: Checking Out a Mixed Cart

```mermaid
sequenceDiagram
    actor C as Customer
    participant O as OrderService
    participant L as Library
    participant S as Shelf of each edition
    participant P as Card processor
    participant N as Notifier

    C->>O: checkout(key, cart, allowBackorder)
    O->>O: key seen before? same cart gets the same order
    loop each e-book line
        O->>L: claim(customer, isbn, order)
        L-->>O: PENDING claim, or You already own it
    end
    loop each line, one shelf lock at a time
        O->>S: closed? on sale? queue empty and copies free?
        S-->>O: copies held, or preorder, or backorder, or out of stock
    end
    alt a line was refused
        O->>S: release held copies, serving the queue
        O->>L: release claims
        O-->>C: refused, and the key is free for a retry
    else every line accepted
        O->>P: charge(checkout-O-1001, lines + tax + shipping)
        alt declined
            O->>S: release held copies
            O->>L: release claims
            O-->>C: Your card was declined, nothing was charged
        else approved
            O->>L: grant e-books (ACTIVE)
            O->>S: queue backorders behind earlier ones
            O->>N: Order O-1001 is placed
            O->>S: register preorders behind earlier ones
            O-->>C: the order
        end
    end
```

## 8. Sequence Diagram: Release Day

```mermaid
sequenceDiagram
    participant J as Release job
    participant S as Shelf of the edition
    participant Cat as CatalogService
    participant P as Card processor
    actor A as First preorder

    Note over S: onSale false, preorders A, B, C
    J->>S: take the first preorder (shelf lock)
    S-->>J: A
    J->>Cat: lowestPriceSince(isbn, when A ordered)
    J->>S: hold copies if the queue is empty and enough are free
    J->>P: charge(preorder-line, price + tax)
    alt approved
        J-->>A: out today, charged, in your library or shipping soon
    else declined
        J->>S: cancel A, its copies go to the next preorder
    else processor unreachable
        J->>S: put A back first with its price, stay off sale
        Note over J: stop this edition, the next run retries with the same key
    end
    J->>S: no preorders left? on sale, then serve the waiting queue
```

## 9. Sequence Diagram: A Search, From Query to Page

```mermaid
sequenceDiagram
    actor R as Reader
    participant I as SearchIndex
    participant Snap as Snapshot
    participant A as Analyzer

    R->>I: search(clokwork orchrd, format Paperback, 3 per page)
    I->>I: a cursor? decode it, check it is for this search, use its snapshot
    I->>Snap: read the current snapshot (volatile, no lock)
    I->>A: terms(clokwork orchrd)
    A-->>I: clokwork, orchrd
    I->>Snap: is the word indexed? else words within 1 or 2 edits
    Snap-->>I: clockwork (1 edit), orchard (1 edit)
    I->>Snap: postings, BM25 per field with boosts
    I->>I: keep works with every word, or relax when none has them all
    I->>I: keep editions that pass format and price together
    I->>I: sort, take the page after the cursor, count facets without their own filter
    I-->>R: hits, total, facets, next cursor, did you mean clockwork orchard
```

## 10. Sequence Diagram: Downloading an E-book

```mermaid
sequenceDiagram
    actor C as Customer
    participant L as Library
    participant K as LinkSigner
    participant D as Download server

    C->>L: downloadLink(customer, isbn, device)
    L->>L: licence ACTIVE and device registered? (account lock)
    L->>K: sign(customer, isbn, device, expiry in 5 minutes, random id)
    K-->>C: k2.claims.signature
    C->>D: GET the link
    D->>K: known key (current or previous)? HMAC compared in constant time
    D->>L: redeem: expired? licence still ACTIVE? device still registered?
    L->>L: mark the link id used, count the download (account lock)
    D-->>C: the file, watermarked Licensed to ann (order O-1001)
```

## 11. State Machine Diagrams

### An order line

```mermaid
stateDiagram-v2
    [*] --> PREORDERED: edition not on sale yet
    [*] --> READY_TO_SHIP: paid, copies held
    [*] --> BACKORDERED: paid, joins the queue
    [*] --> DELIVERED: e-book paid
    PREORDERED --> CHARGING: release job
    PREORDERED --> CANCELLED: cancelled or withdrawn, nothing charged
    CHARGING --> PREORDERED: processor unreachable, back at the head
    CHARGING --> READY_TO_SHIP: approved, copies held
    CHARGING --> BACKORDERED: approved, no copies yet
    CHARGING --> DELIVERED: approved e-book
    CHARGING --> CANCELLED: declined
    BACKORDERED --> READY_TO_SHIP: copies arrive, head of the queue
    BACKORDERED --> CANCELLED: cancelled or withdrawn, refunded
    READY_TO_SHIP --> CANCELLED: cancelled, refunded, copies passed on
    READY_TO_SHIP --> SHIPPED: shipped
    SHIPPED --> DELIVERED: delivered
    DELIVERED --> REFUNDED: e-book returned within 7 days, never downloaded
    CANCELLED --> [*]
    REFUNDED --> [*]
```

### An e-book licence

```mermaid
stateDiagram-v2
    [*] --> PENDING: claimed at checkout
    PENDING --> ACTIVE: paid at checkout or on release day
    PENDING --> [*]: checkout failed, preorder cancelled or declined
    ACTIVE --> REVOKED: returned before any download
    REVOKED --> PENDING: bought again
```

### A review

```mermaid
stateDiagram-v2
    [*] --> PUBLISHED: stars only
    [*] --> PENDING: with text
    PENDING --> PUBLISHED: approved
    PENDING --> REJECTED: rejected
    REJECTED --> PENDING: written again with text
    PUBLISHED --> PUBLISHED: edited, stars only
    PUBLISHED --> EDIT_WAITING: edited with text, old version stays live
    EDIT_WAITING --> PUBLISHED: approved (new version) or rejected (old version)
```

### An edition's shelf

```mermaid
stateDiagram-v2
    [*] --> Preorder: release date ahead
    [*] --> OnSale: already released
    Preorder --> OnSale: release job charged every preorder
    Preorder --> Preorder: processor unreachable, next run retries
    OnSale --> Preorder: a late preorder could not be charged
    Preorder --> Closed: withdrawn
    OnSale --> Closed: withdrawn
```

## 12. Activity Diagram: The Release Job

```mermaid
flowchart TD
    start(["Just after midnight"]) --> pick["Editions not on sale and released by today, in ISBN order"]
    pick --> more{"Another edition?"}
    more -- no --> done(["Return the preorders processed"])
    more -- yes --> poll["Take the first preorder (shelf lock)"]
    poll --> empty{"None left?"}
    empty -- yes --> sale["Mark on sale, serve the waiting queue"] --> more
    empty -- no --> price["Price kept from a failed try, else the lowest since the order"]
    price --> hold["Hold copies if the queue is empty and enough are free"]
    hold --> charge["Charge with key preorder-line"]
    charge --> outcome{"Answer?"}
    outcome -- approved --> fulfil["E-book to the library, or ready to ship, or backordered"] --> poll
    outcome -- declined --> cancel["Cancel, release the copies, tell the customer"] --> poll
    outcome -- unreachable --> back["Put it back first, release the copies, keep the edition off sale"] --> more
```

## 13. Catalog and ISBNs in Detail

### Works and editions

Search shows works; carts, prices, stock and orders use editions. A work's editions are stored inside its search document, so a filter can test one edition at a time (see facets below). An `Edition` is an immutable record: `changePrice` and `withdraw` replace it under the edition's lock and tell the listeners (the search index and the alerts) before the lock is released, so each listener sees one edition's changes in the order they happened.

### ISBN-13 and ISBN-10

- **ISBN-13.** The digits are weighted 1, 3, 1, 3, ...; the check digit makes the weighted sum a multiple of 10. It starts with 978 or 979.
- **ISBN-10.** The digits are weighted 10 down to 1; the check digit makes the sum a multiple of 11, and a check value of 10 is written X.
- **Conversion.** ISBN-10 to ISBN-13: put 978 in front of the first nine digits and compute a new check digit. Only 978 numbers have an ISBN-10 form.
- **Why check.** One mistyped digit always breaks the check digit, so the store says "this ISBN is wrong" instead of showing nothing, or the wrong book. ISBN-10 also catches every swap of neighbouring digits; ISBN-13 misses a swap only when the two digits differ by 5.
- **Examples.** `0-306-40615-2` is stored as `9780306406157` and converts back to `0306406152`; `080442957X` is `9780804429573`; `978-0-306-40615-8` is refused: "The check digit of ISBN-13 978-0-306-40615-8 is wrong".

### Price history and the lowest price since

Every price change is appended, with its time, under the edition's lock, so the history and the listeners see the same order. `lowestPriceSince(isbn, t)` is the minimum of the price in force at `t` (the last change at or before `t`) and of every later price. The preorder price guarantee uses it, and so would an audit ("was this book really on offer at 9.99?").

### Categories and series

A category is a path such as `Fiction/Fantasy/Epic Fantasy`. A work counts under each level (`Fiction`, `Fiction/Fantasy`, `Fiction/Fantasy/Epic Fantasy`), and a filter on a path matches it and everything below it, at a `/` boundary, so `Fiction/Fan` matches nothing. A series is a name and a number; `series(name)` lists its works by number.

## 14. Search in Detail

### The analyzer

The index and every query go through the same steps, so "CAFE story" finds a book indexed from "Café Stories":
1. Unicode NFD decomposition, then combining marks removed: "Café" becomes "Cafe".
2. Lower case with the root locale, not the default one (the Turkish dotless i would otherwise break "TITLE").
3. Apostrophes dropped: "Hitchhiker’s" becomes "hitchhikers".
4. Split on anything that is not a letter or a digit.
5. Plurals folded: "stories" to "story", "boxes" to "box", "dragons" to "dragon"; words ending in "ss", "us" or "is" are left alone. It over-folds now and then ("atlas" to "atla"), which is harmless because queries are folded the same way.

Stop words are kept: BM25 already gives "the" almost no weight, and titles such as *It* would vanish without them. Autocomplete matches words without plural folding, because people type the start of the real word.

### Segments, snapshots and near-real-time refresh

- **Writers never touch the index.** A catalog or rating change only adds the work's id to a concurrent dirty set, through a listener.
- **`refresh()`**, one at a time, drains the dirty set, reads each work again from the catalog and the ratings (the source of truth), builds one new immutable segment from the new documents, marks the old documents deleted (a deletion bitset is copied before it changes), and publishes a new `Snapshot` with one volatile write. A work with nothing left for sale gets no new document, so it disappears.
- **Rebuild, do not replay.** Applying change events could leave an old price indexed when two changes to one work arrive out of order, or when an event is lost. Rebuilding from the current state makes every refresh idempotent and independent of event order.
- **Nothing is lost.** The listener marks a work dirty after the catalog has changed, and refresh removes the mark before reading the catalog. Either the refresh reads the change, or the mark stays for the next refresh.
- **Readers never lock.** A search takes the current snapshot from a volatile field. A published snapshot never changes, so a query sees one consistent version while refreshes run.
- **Merging.** More than 4 segments trigger a merge that rewrites the live documents into one segment and drops the deleted ones. Until then BM25 statistics count deleted documents too, as Lucene's do.
- **Old snapshots.** The last 16 stay readable, so later pages of a search read the snapshot of its first page.

### Scoring: BM25 with field boosts

For each query term and each field of a document:

```
score += boost(field) × idf × tf × (k1 + 1) / (tf + k1 × (1 − b + b × length(field) / averageLength(field)))
idf    = ln(1 + (N − df + 0.5) / (df + 0.5))          k1 = 1.2, b = 0.75
boosts: title 3, author 2, series 2, category 1.5, description 1
```

- **Saturation (k1).** The tenth "dragon" in a description adds little.
- **Length (b).** A word in a short title counts more than the same word in a long description.
- **Rarity (idf).** Rare words count more; "the" counts almost nothing.
- **Example.** "clockwork" ranks *The Clockwork Orchard* (title) above *A Field Guide to Dragons*, whose description mentions "clockwork drakes".
- **Ties** fall back to the Bayesian rating and then the work id, so the order is total, which a cursor needs.

### Typos and "did you mean"

- A query word is corrected only when the index does not contain it.
- Edits allowed by length: none up to 3 letters (too many short words are one edit apart), one for 4 to 7 letters, two from 8.
- The distance is optimal string alignment: inserting, deleting or replacing a letter, or swapping two neighbours, each costs 1. It stops as soon as the limit is passed.
- A corrected match weighs 0.6 for one edit and 0.3 for two, so an exact match outranks a corrected one.
- "Did you mean" takes, for each corrected word, the candidate with the fewest edits and then the most documents: "clokwork orchrd" becomes "clockwork orchard".
- This scans the term dictionary. Production intersects a Levenshtein automaton with a finite-state transducer of the terms (Lucene's fuzzy query), which visits only plausible terms.

### Every word, unless no book has them all

Several words must all match. When no book has them all, the search returns books with some of them, ranked by how many words matched and then by score, and says `relaxed`, so the page can say "showing results for some of your words". "brass trees" finds *The Clockwork Orchard*, the only book with both words; no book has both "glass" and "trees", so "glass trees" returns *The Glass Tide* and *The Clockwork Orchard*, relaxed.

### Facets and filters

- **OR within a facet, AND across facets.** Paperback or e-book, and in Fantasy.
- **Disjunctive counts.** Each facet is counted over the results of every filter except its own. After ticking Paperback the format counts still read Hardcover 6, Paperback 6 (ticked), E-book 7, Audiobook 1, so the reader can widen the search. Counting with every filter would show Paperback alone.
- **Format and price hold for one edition** (the nested-document problem). *The Clockwork Orchard* has a 24.99 hardcover and a 9.99 e-book: it does not match Hardcover + Under 10, and it matches Hardcover + 20 to 50. Copying the editions' formats and prices into flat fields of the work would match both.
- **Hits show what matched.** A hit shows the cheapest edition that passed the filters and the formats that did.
- **Categories count at every level.** A book in `Fiction/Fantasy/Epic Fantasy` counts under all three.
- **Ratings.** The filter ("4 stars & up") uses the average shown to the reader, to one decimal, so what is shown is what is filtered. Sorting by rating uses the Bayesian average.

### Paging with cursors ("search after")

- A cursor holds the snapshot version, the sort key of the last hit (two numbers and the work id) and a fingerprint of the search (text, filters, sort, page size), Base64 encoded.
- The next page starts strictly after that key in the same snapshot: nothing repeats and nothing is skipped, even when books are added, removed or repriced between pages. In the demo a book indexed while paging is not seen by that paging, and a new search finds it.
- A cursor from another search is refused ("This page link belongs to a different search"), and so is a damaged one ("This page link is broken: please search again").
- Once its snapshot is gone (16 refreshes later), the next page reads the current snapshot, still strictly after the key: nothing repeats, though changes made since may show.
- Offsets would repeat or skip results whenever the index changes between pages, and page 500 would cost as much as all 499 before it.

### ISBN lookup

Text of 10 or 13 digits (hyphens and spaces ignored, an X allowed at the end of an ISBN-10) with a valid check digit is looked up in each segment's ISBN map, newest segment first, and returns exactly that edition with its own format and price. A withdrawn edition is not found, though its work still is, through its other editions.

### Autocomplete

Each document carries phrases starting at every word of its title and of each author's name: "the clockwork orchard", "clockwork orchard", "orchard", "ada quill", "quill". Each segment keeps them in a sorted map, so a prefix is a range scan from the prefix to the prefix followed by the highest character. Matches are ranked by recent sales (the recommendation service's decayed score), then by title, and at least 2 characters are needed. "quill" suggests all three of Ada Quill's books; "orch" suggests *The Clockwork Orchard*. Production uses a completion suggester built on a finite-state transducer, kept in memory.

## 15. Ratings and Reviews in Detail

### One review per customer, with moderation

- Writing again edits the customer's review, so star counts move rather than grow.
- A plain star rating is published at once. Text waits for moderation and does not count until it is approved.
- While an edit waits, the published version stays live. A rejected edit leaves it in place, and the author sees the reason.
- 1 to 5 stars, at most 5,000 characters, and the work must exist.
- **Verified purchase** is decided each time the review is written: has this customer paid for any edition of the work, without the line being cancelled or refunded?
- A work's reviews, star counts and votes change under that work's lock, and the store-wide totals behind the prior change inside the same lock, so a scrubber can recount one against the other.

### Bayesian average

```
bayesian = (sum of stars + C × m) / (number of ratings + C)        C = 10, m = the store's mean (3.0 before any rating)
```

- *Café Stories*, one 5-star rating, with a store mean of 3.90: (5 + 39.03) / 11 = **4.00**.
- *The Glass Tide*, twenty ratings averaging 4.8: (96 + 39.03) / 30 = **4.50**, so it ranks first.
- A book nobody has rated sits at the store mean, above *Slow Bread*, which averages 2.0 from ten ratings.

### Wilson lower bound for helpfulness

For p = helpful / votes, n = votes and z = 1.96 (95% confidence):

```
lower bound = (p + z²/2n − z × √(p(1 − p)/n + z²/4n²)) / (1 + z²/n)
```

1 helpful vote of 1 gives 0.21; 9 of 10 give 0.60, so the review with more evidence ranks first. Sorting by the share of helpful votes would put 1 of 1 (100%) on top; sorting by the number of helpful votes would favour old reviews forever. Votes: one per voter per review, changeable, never on one's own review, only on published reviews.

### Percentages that add up to 100

Rounding each share on its own can give 99 or 101: three equal shares round to 33 + 33 + 33. The largest remainder method rounds every share down, then gives the missing points to the largest remainders, ties going to the higher star: one rating each of 3, 4 and 5 stars shows as 33%, 33% and 34%.

## 16. Recommendations in Detail

### Also bought: item-to-item collaborative filtering

- Each purchase adds the customer to the buyer set of each work (editions fold into their work, and buying again changes nothing) and counts each pair of works the customer now owns together once.
- Similarity is the cosine of the two buyer sets: co-buyers / √(buyers(a) × buyers(b)). Ten people bought *The Glass Tide* and three bought *The Clockwork Orchard*, and three bought both: 3 / √30 = 0.55. Two bought *The Iron Harvest*, both of whom bought *Orchard*: 2 / √6 = 0.82. *Harvest* comes first; counting co-buyers alone would always pick the bestseller.
- Pairs with fewer than 2 co-buyers are ignored (minimum support): one customer's unusual pair is noise.
- The top k come from a bounded heap whose head is the worst kept: O(n log k).

### For one customer

1. The next unowned book of each series the customer reads, lowest number first, which also fills gaps ("Next in Orchard Cycle: book 2").
2. Works similar to what the customer owns, with similarities summed over everything owned, naming the strongest link ("Because you bought ...").
3. What sells now, to fill the list: all a new customer gets, the cold start ("Popular right now").

Owned and withdrawn works are never suggested.

### Bestsellers with time decay, kept by forward decay

- A sale at time t counts e^(−λ(now − t)), with λ = ln 2 / half-life and a half-life of 7 days: a sale a week old counts half.
- Decaying every score as time passes would touch every work all the time. Forward decay instead adds e^(λ(t − epoch)) when the sale happens. At any moment every score equals its decayed score times the same factor e^(λ(now − epoch)), so the ranking is exactly the same, and nothing changes as time passes.
- Those weights grow with time. Before an exponent passes 300 (a double overflows near 709), the epoch moves forward and every score is multiplied by e^(−λ × shift), so scores stay finite after years of sales.
- 10 sales a month ago against 6 today: 10 × 2^(−30/7) ≈ 0.51 against 6, so *Clocks and Clockmakers* leads the Nonfiction list.
- A category's bestsellers include its subcategories.

## 17. Orders, Backorders and Preorders in Detail

### Checkout, step by step

1. **Idempotency.** The key maps to the order. The same key with the same cart (customer, editions, quantities and the backorder choice) returns the same order; with a different cart it is refused; while the first attempt is still running the answer is "still being placed"; a failed attempt frees the key for a retry.
2. **Lines.** The same edition twice is merged into one line. Withdrawn editions are refused, and an e-book's quantity must be 1.
3. **Licence claims.** Each e-book line claims its licence (PENDING) first. A customer who owns the e-book, or is buying it in another tab, is refused here, before any money moves.
4. **Shelves, one at a time.** Under each edition's own lock: closed, refuse; not on sale, preorder; printed with an empty queue and enough copies free, hold them; otherwise a backorder if the customer accepts one, else "out of stock".
5. **Price.** Lines payable now are priced from the catalog and taxed by format, rounded per line; their printed lines decide shipping.
6. **One charge**, with the key `checkout-<order>` and no lock held.
7. **Any failure** (a line refused, a declined card) releases the copies held (serving the queue) and the claims, and frees the key.
8. **Success.** E-books are granted, backorders join their queues, the order is placed and announced, and preorders are registered behind earlier ones.

**Why one shelf lock at a time.** Never holding two shelf locks means no lock order is needed and no deadlock is possible; a failure undoes the earlier holds. The cost: another shopper may briefly see a copy held by a checkout that is about to fail, and be refused. The [e-commerce-website](../e-commerce-website/) module makes the opposite trade: every product lock in sorted order, all or nothing at once.

### Backorders: a strict queue

- A paid line without copies joins its edition's queue. New copies go to the head first; the next line gets copies only once the head has all it needs.
- A head that needs 2 copies blocks a line behind it that needs 1, even with 1 copy free. That is the price of fairness: nobody is served out of turn, and no line waits forever while smaller ones pass it.
- While the queue has lines, every copy on the shelf is promised: a new order cannot take one, even a free one ("the copies we have are promised to earlier orders").
- Cancelling a line that holds copies passes them to the queue.
- Back-in-stock alerts go out only after the queue has been served, for the copies left over.

### Shipping, tax, cancellations and refunds

- Tax depends on the format: printed 0%, digital 5%, rounded half up per line.
- Shipping is 3.99 below 35.00 of printed books paid at checkout. E-books do not count: a 32.00 hardcover with a 4.99 e-book pays shipping.
- Cancelling a line refunds it (key `cancel-<line>`). Cancelling the last printed line paid at checkout also refunds shipping (key `shipping-<order>`).
- A preorder is cancelled with nothing to refund, and its e-book claim is released. Shipped books are returned, not cancelled; delivered e-books are returned within 7 days instead.
- The orders' own net (checkout charges + release charges − refunds) must equal the processor's.

### Preorders

- **Nothing charged at checkout.** An e-book preorder holds a PENDING claim, so it cannot be bought twice.
- **The release job** runs just after midnight store time, one run at a time. For each edition released by today and not on sale, in ISBN order, it takes the preorders in the order placed and charges each one. Approved e-books go to the library; approved printed lines take copies or join the queue; declined lines are cancelled and their copies passed on.
- **Price guarantee.** A preorder pays the lowest price between its order and its first charge attempt. Ordered at 12.99, dropped to 9.99, rose to 14.99: charged 9.99 plus tax, "(the lowest price since you ordered)".
- **Scarce copies** go to the earliest preorders. Later ones are charged and backordered, and served when copies arrive.
- **Nobody overtakes.** Until the job has finished with an edition, it is not on sale: an order placed at 00:02 on release day is still a preorder and queues behind the others. A preorder registered after the job has finished is charged at once.
- **A processor outage.** If a charge fails without an answer, the line goes back to the head of the preorders with its price frozen, because the attempt may have charged the card and a retry must repeat it exactly, with the same key and amount. The edition stays off sale, so nobody overtakes, and the job moves on to the next edition. The next run charges it again with the same key: if the first attempt went through, the processor returns that charge instead of taking the money twice.

### Withdrawn editions

- `Bookstore.withdraw` asks the catalog to withdraw the edition (search drops it, alerts drop its watches), then tells the order service, outside the catalog's lock, because refunds talk to the processor.
- The order service closes the edition's shelf, so no line can start waiting for it, then cancels and refunds the preorders and backorders already waiting. Lines with copies held still ship, and owned e-books stay readable.
- A checkout or a release charge in flight during the withdrawal finds the shelf closed when it tries to queue its line, and cancels and refunds the line instead of leaving it in a queue that will never be served.

## 18. E-books in Detail

### Licences

An e-book has no stock: what must not happen twice is one customer buying it twice. A checkout claims the licence (PENDING); payment makes it ACTIVE; a failed checkout, a cancelled preorder or a declined release charge releases the claim; a return makes it REVOKED, and a revoked e-book can be bought again. Everything about one customer (claims, refunds, devices, downloads) changes under that customer's account lock.

### Devices

At most 5 devices; registering one again changes nothing. At most 2 removals in any 30 days, kept as a queue of removal times (a sliding window), so one account cannot be rotated across a book club's readers. The refusal names the date of the next possible removal.

### Signed download links

- A link is `keyId.claims.signature`. The claims are the customer, the ISBN, the device, the expiry (now + 5 minutes) and a random 12-byte id, Base64url encoded; the signature is HMAC-SHA256 over `keyId.claims` with the key named by `keyId`.
- The download server checks the signature and the expiry with no database: the link proves itself.
- Signatures are compared with `MessageDigest.isEqual`, in constant time, so the response time does not reveal how much of a forged signature was right.
- Changing any part, or splicing the claims of one link onto the signature of another, is refused as tampered; anything that does not have three parts "is not a download link".
- The claims are signed, not encrypted: the customer id can be read. That is fine here; encrypt them (JWE) if they were sensitive.

### Redemption checks state, not only the signature

A stateless link cannot be revoked, so redemption checks the state as well: not expired, licence still ACTIVE, device still registered, link id never used (recorded under the account lock), and only then counts the download. A link issued before a refund or a device removal stops working after it.

### Key rotation

Keys rotate. The previous key still verifies, so a link signed a moment before a rotation works; a key two rotations old is retired ("signed with a retired key: ask for a new one"). Rotation must therefore be slower than the link lifetime. Production keeps the keys in a key management service.

### Returns, and the race with a download

An e-book can be returned within 7 days of delivery if it has never been downloaded. The return (`revokeUnlessDownloaded`) and a download (`redeem`) both run under the customer's account lock: the return checks that nothing was downloaded and revokes; the download checks that the licence is ACTIVE and counts. Exactly one wins, every time: 20 racing pairs in a test, 10 in the demo.

### Watermarks and sweeping

- Every download is stamped "Licensed to ann (order O-1001)": social DRM, which deters sharing without locking readers to one app.
- Used link ids are kept until their links expire, then swept: an expired link is refused anyway, so memory stays bounded.
- A withdrawn e-book stays downloadable for those who bought it.

## 19. Alerts in Detail

- **Price watches.** One per customer per edition; a new target replaces the old. A watch fires once, at the first price at or below its target, and is then gone; a watch whose target is already met fires at once. The watch list's lock covers both reading the price when a watch is added and the price-drop handler, so a drop cannot slip in between: either the new watch sees the new price, or the handler sees the new watch.
- **Back in stock.** Watchers queue in the order they asked. When copies are left after the backorders are served, only as many watchers as there are copies are told, first come first served, and leave the list; the others wait for the next delivery. Telling 10,000 people about 3 copies is a thundering herd that ends in 9,997 disappointments.
- E-books cannot be watched for stock ("digital: it never runs out"). Withdrawn editions cannot be watched, and drop their watches.

## 20. Data Flow Diagram

```mermaid
flowchart LR
    staff(("Staff")) -->|"works, editions, prices, withdrawals"| catalog[("Catalog and price history")]
    catalog -->|"changed work ids"| dirty["Dirty set"]
    ratings[("Reviews and star totals")] -->|"changed work ids"| dirty
    dirty -->|"refresh"| index[("Segments and snapshots")]
    catalog -->|"current works and editions"| index
    ratings -->|"current totals"| index
    reader(("Reader")) -->|"query and cursor"| index
    index -->|"hits, facets, next cursor"| reader
    customer(("Customer")) -->|"cart and key"| orders[("Orders and shelves")]
    catalog -->|"prices, lowest since"| orders
    orders -->|"claims, grants, revocations"| library[("Licences and devices")]
    orders -->|"charges and refunds"| processor(("Card processor"))
    orders -->|"purchases"| recs[("Buyers, co-buyers, decayed sales")]
    recs -->|"popularity for autocomplete"| index
    orders -->|"verified purchases"| ratings
    orders -->|"copies left over"| alerts[("Watches")]
    catalog -->|"price drops, withdrawals"| alerts
    customer -->|"signed link"| library
    library -->|"watermarked file"| customer
```

## 21. Design Patterns, Principles and Best Practices

### Design patterns

| Pattern | Where | Why it fits here |
|---|---|---|
| **Facade and composition root** | `Bookstore` | Builds the services, then registers the listeners, so no constructor lets `this` escape half-built. Offers `withdraw` (catalog, then orders, outside the catalog's lock) and `check()` (every scrubber). |
| **Observer** | `CatalogListener` (search, alerts), `RatingListener` (search), `PurchaseListener` (recommendations), `StockListener` (alerts) | The catalog does not know the index or the alerts exist; a new consumer is one more listener. |
| **Immutable snapshot (copy-on-write)** | `Snapshot`, `Segment`, deletion bitsets cloned before a change | Readers never lock; a published version never changes; the pages of one search read one point in time. |
| **Log-structured segments with merging** | `refresh()` adds a segment, `merge()` compacts | Updates are appends and deletion marks; merging bounds the cost of reading many segments. |
| **Dirty set, rebuilt from the source of truth** | `dirty` and `document(workId)` | Idempotent and order-free: no lost or out-of-order update can leave stale data indexed. |
| **Strategy** | `TaxPolicy`, `PurchaseCheck`, the popularity function | Tax differs by market; tests and other services plug in. |
| **Value objects** | `Money`, `Isbn`, `Edition`, `Series`, `SearchQuery`, `Hit` | Validated once, immutable, safe to share between threads. |
| **Reserve, then confirm** | Licence PENDING, then ACTIVE; copies held, then shipped | Two tabs cannot both buy an e-book; a failed checkout gives everything back. |
| **Idempotency key** | Checkout keys; processor keys `checkout-`, `preorder-`, `cancel-`, `shipping-`, `return-` | Clients, the release job and retries never double an order, a charge or a refund. |
| **Compensation** | A failed checkout releases its copies and claims | All or nothing across lines, without holding every lock at once. |
| **State machine** | `OrderLine` stages, `LicenseStatus`, review versions | Each change checks the current state: shipped books cannot be cancelled, downloaded e-books cannot be returned. |
| **FIFO queues** | Backorder and preorder queues, back-in-stock watchers | Fair, and nothing waits forever. |
| **Signed token** | `LinkSigner` (HMAC, like a JWT), key ids for rotation | The download server checks a link without asking the store. |
| **Bounded heap (top k)** | `similar()` in recommendations | O(n log k) instead of sorting everything. |
| **Scrubber (reconciliation)** | `check()` on every service | Recomputes every invariant from the data, as real stores reconcile stock and payments. |

### Principles

| Principle | How it shows up | Why |
|---|---|---|
| **Single responsibility** | The catalog keeps the truth; the index finds; ratings judge; recommendations suggest; orders move copies and money; the library holds rights; alerts tell. | Each is tested on its own (71 scenario tests) and all together (the stress test). |
| **Source of truth and derived views** | The index and the recommendation counts are derived and could be rebuilt; orders read prices from the catalog, never from the index. | A stale view can show an old price for a second; it can never charge one. |
| **Open/closed** | A new format is an enum value with a `digital` flag; a new facet is an enum value; a new tax rule is a new policy; a new consumer is a listener. | The catalog and the shop's rules change often. |
| **Dependency inversion** | `Clock`, `ZoneId`, `PaymentGateway`, `Notifier`, `RandomGenerator` and `PurchaseCheck` are injected. | Release days, expiries, declines, outages and races are deterministic in tests. |
| **No processor calls under a lock** | Every charge and refund happens with no lock held; withdrawal refunds run after the catalog's lock is released. | A slow processor cannot freeze a shelf, an order or the catalog. |
| **Fairness by design** | Queues served strictly in order; an edition goes on sale only after its preorders are charged. | "First come, first served" is what customers are promised. |
| **Fail fast, with reasons** | Validation at the edge; messages such as "The Glass Tide (paperback) is out of stock: the copies we have are promised to earlier orders". | The app shows the sentence as it is. |

### Best practices

| Practice | Where | Why |
|---|---|---|
| Money in whole cents, tax rounded half up per line | `Money`, `TaxPolicy` | No floating-point drift; totals add up. |
| Keys derived from business ids | `preorder-<line>`, `cancel-<line>`, `shipping-<order>` | A retry after a crash rebuilds the same key. |
| Freeze a request before retrying it | A preorder keeps its price after a failed charge | The processor may already have charged it; a different amount under the same key is refused (the fake processor enforces this too). |
| Secrets compared in constant time | `MessageDigest.isEqual` | No timing side channel on signatures. |
| A scrubber after every scenario | `assertThat(t.store.check()).isEmpty()` | Every test also proves the books balance. |
| Fault injection through the fake processor | `failNext` (before or after charging), `duringNextCharge` | Outages, lost answers and concurrent withdrawals are tested deterministically. |
| Deterministic tests | A mutable clock, seeded randomness, threads released by a latch with a timeout | A failure can be replayed; a deadlock fails instead of hanging. |
| Messages written for people | Every `BookstoreException` and notification | Fewer support calls. |

## 22. Concurrency and Thread Safety

| Shared state | Protection | Guarantee (and test) |
|---|---|---|
| An edition and its price history | A lock per edition; listeners told inside it | Listeners see one edition's changes in order; the history matches (`priceHistoryGivesTheLowestPriceSince`). |
| The search index | A volatile snapshot; one writer at a time (`refresh` and `merge` are synchronized); copy-on-write | Readers never lock, and pages read one snapshot (`pagesNeverRepeatAndReadOneSnapshot`). |
| The dirty set | A concurrent set, drained before the source is read | No change is lost between a write and a refresh (`changesAppearAfterRefresh`). |
| A work's reviews and star counts, and the store totals | A lock per work; the totals change inside it | The scrubber recounts stars from reviews and finds them equal (`RatingService.check`). |
| Buyers, co-buyers and decayed sales | A read-write lock | Readers see whole purchases (`RecommendationService.check`). |
| Checkout keys | `putIfAbsent` | One order per key (`aRetryReturnsTheSameOrder`). |
| An order | The order's monitor | A cancellation and a release charge cannot both change a line. |
| A shelf | The shelf's monitor; never two shelves at once | Eight shoppers, one copy: one order (`theLastCopyGoesToOneShopper`). |
| The release job | One run at a time | Preorders are charged in order. |
| A library account | The account's monitor | Two tabs, one claim (`twoTabsCannotBuyTheSameEbook`); a return and a download, one winner (`aReturnAndADownloadCannotBothWin`). |
| Used link ids | A concurrent map, written under the account lock | A link works once (`aSignedLinkDownloadsOnce`). |
| Signing keys | One volatile pair; rotation synchronized | A verifier never sees half a rotation (`keysRotateWithoutBreakingFreshLinks`). |
| Watch lists | Each list guarded by itself | A price drop cannot slip between reading the price and adding a watch. |

**Lock order.**
- Orders: an order's monitor, then a shelf's, then a library account's. Checkout takes shelf locks one at a time, with no order lock; the release job takes an order, then its shelf.
- The catalog: an edition's lock, then the listeners' own (the alerts' watch lists; the dirty set takes none). Listeners never call back into the catalog's writers or into orders.
- Search: the refresh lock, then a work's rating lock while reading its totals. Ratings tell the index about changes after releasing their lock.
- The processor is never called with a lock held. Order notifications are sent with no lock held; price-drop alerts are sent from the catalog's listener, inside the edition's lock, which assumes a notifier that only enqueues (an outbox), never one that sends mail inline.

There is no cycle, so there is no deadlock; the stress test would time out if there were.

**Why monitors.** Each lock guards one small object for a few lines, never across a call to the processor, so `synchronized` is enough. A `ReentrantLock` would buy `tryLock` and timeouts, which nothing here needs. On Java 24 and later a virtual thread no longer pins its carrier inside `synchronized`; before that, a blocking call inside a monitor would pin it, which these short sections avoid.

**What the stress test checks.** Eight threads each run 600 random steps: checkouts mixing printed books and e-books with and without backorders (some cards declined), cancellations, restocks, shipping and delivery, e-book returns, device registrations and downloads, reviews, moderation and votes, repricing, and searches with filters, second pages and autocomplete, while one thread moves the clock to release day and runs the release job, and another withdraws an edition. Afterwards:
- no worker hit an unexpected exception or deadlocked, more than 50 orders were placed and more than 20 searches ran;
- `check()` finds nothing: copies, queues, preorders, licences, money per order, star counts, co-purchase counts and the search index all agree;
- the processor's net equals the orders' net;
- the edition with preorders is on sale.

## 23. Edge Cases and Cross-Questions

| # | Interviewer asks | Answer | Test |
|---|---|---|---|
| 1 | A mistyped ISBN digit? | Refused by the check digit, with a message. | `isbnCheckDigitsAreVerified` |
| 2 | An ISBN-10 ending in X? | Converted to the same book's ISBN-13, and back. | `isbn10ConvertsBothWays` |
| 3 | What did this edition cost last Tuesday? | Every price is kept; the lowest since any moment is answered. | `priceHistoryGivesTheLowestPriceSince` |
| 4 | Does Fiction include Epic Fantasy? Series order? | Paths include their ancestors; series sort by number. | `categoriesNestAndSeriesAreOrdered` |
| 5 | The same ISBN twice? An unknown work? No author? | All refused. | `catalogRulesAreEnforced` |
| 6 | A word in the title or in the description? | The title ranks higher (boosts, length normalisation). | `titleMatchesOutrankDescriptionMatches` |
| 7 | "CAFE story" for *Café Stories*? | Accents, case and plurals are folded on both sides. | `accentsAndPluralsAreFolded` |
| 8 | Typos? | One or two edits by word length, with "did you mean". | `typosAreForgiven` |
| 9 | A typo in a short word? | Words of 3 letters or fewer must be exact. | `shortWordsMustBeExact` |
| 10 | A word no book has? | All words required; relaxed only when nothing has them all. | `allWordsUnlessNothingHasThemAll` |
| 11 | An ISBN pasted with hyphens? A withdrawn edition? | Exactly that edition; a withdrawn edition is not found. | `anIsbnFindsItsEdition` |
| 12 | Ticking Paperback hides the other formats' counts? | No: each facet ignores its own filter. | `facetCountsKeepOtherChoicesVisible` |
| 13 | Hardcover under 10, with a 24.99 hardcover and a 9.99 e-book? | No match: format and price must hold for one edition. | `editionFiltersMatchOneEdition` |
| 14 | A parent category? | Includes every subcategory; counts show the tree. | `aCategoryIncludesItsSubcategories` |
| 15 | One 5-star review against twenty 4.8s? | The filter uses the shown average; sorting uses Bayes. | `starFiltersUseTheShownAverageAndRankingUsesBayes` |
| 16 | When does a price change show? A withdrawal? | At the next refresh, never in between. | `changesAppearAfterRefresh` |
| 17 | A book added between page 1 and page 2? | Pages read the first page's snapshot, after the cursor's key. | `pagesNeverRepeatAndReadOneSnapshot` |
| 18 | A cursor from another search? A very old one? | Refused; an expired snapshot falls back to the current one. | `aCursorBelongsToItsSearch` |
| 19 | Thousands of refreshes? | Segments merge, losing and duplicating nothing. | `segmentsMergeWithoutLosingAnything` |
| 20 | Autocomplete for the middle of a title, or an author? | Phrases start at every word; most popular first. | `autocompleteMatchesWordStartsByPopularity` |
| 21 | One rating at 5 stars? | Pulled to 4.0 by the prior; twenty at 4.8 stay near 4.5. | `bayesianAverageNeedsEvidence` |
| 22 | Reviewing the same book twice? | It edits the one review; counts move. | `oneReviewPerCustomer` |
| 23 | Abusive text? | Text waits for moderation; plain ratings count at once. | `textWaitsForModeration` |
| 24 | Editing a published review? | The old version stays live until the edit is approved. | `anEditWaitsWhileTheOldVersionStaysLive` |
| 25 | 1 helpful vote of 1 against 9 of 10? | Wilson lower bound: 9 of 10 first. | `helpfulVotesRankByWilson` |
| 26 | Voting on your own review, twice, or on a hidden one? | Refused, replaced, refused. | `votingRules` |
| 27 | Percentages adding up to 99? | Largest remainder: always 100. | `percentagesAlwaysAddUpTo100` |
| 28 | Verified purchase, then a cancellation? | Marked while the purchase stands. | `verifiedPurchasesAreMarked` |
| 29 | Everyone also bought the bestseller? | Cosine similarity normalises popularity. | `alsoBoughtNormalisesPopularity` |
| 30 | One customer's odd pair? | Ignored below 2 co-buyers. | `pairsNeedTwoCustomers` |
| 31 | Hardcover and e-book of one book, or buying twice? | Counted once per work and customer. | `editionsAndRepeatPurchasesCountOnce` |
| 32 | A series reader? | The next unowned book first, gaps included. | `nextInSeriesComesFirst` |
| 33 | A brand-new customer? | What sells now, decayed with a 7-day half-life. | `newCustomersGetWhatIsPopularNow` |
| 34 | Decayed scores after years? | The epoch moves before anything overflows. | `decayStaysFiniteForYears` |
| 35 | Suggesting what is owned or withdrawn? | Never. | `ownedAndWithdrawnWorksAreNeverSuggested` |
| 36 | A paperback and an e-book in one cart? | One charge; the e-book is in the library at once. | `aMixedOrderIsChargedOnce` |
| 37 | Do e-books count toward free shipping? | No; only printed books paid at checkout. | `shippingIsFreeFrom35OfPrintedBooks` |
| 38 | Buying an owned e-book, or two copies? | Refused. | `anEbookIsBoughtOnce` |
| 39 | The same e-book from two tabs at once? | The licence claim lets one through, before any charge. | `twoTabsCannotBuyTheSameEbook` |
| 40 | Eight shoppers, one copy? | One order; stock never negative. | `theLastCopyGoesToOneShopper` |
| 41 | One line of three is out of stock? | The checkout fails and gives back what the others took. | `aFailedLineUndoesTheOthers` |
| 42 | The edition is withdrawn while the card is charged? | The backorder is cancelled and refunded, shipping too. | `aWithdrawalDuringCheckoutCannotStrandABackorder` |
| 43 | A declined card? | Copies and claims go back; nothing kept. | `aDeclinedCardKeepsNothing` |
| 44 | A double click? The same key with another cart? | The same order; refused; a failed attempt frees the key. | `aRetryReturnsTheSameOrder` |
| 45 | Two backorders, one copy, the first needs two? | The copy waits for the first. | `backordersAreServedInOrder` |
| 46 | Copies arrive while backorders wait: can a new order take them? | No: they are promised. | `newOrdersDoNotJumpTheQueue` |
| 47 | Cancelling a line? | Refunded, copies passed on, shipping refunded with the last printed line. | `cancellingRefundsAndPassesCopiesOn` |
| 48 | Cancelling shipped books or a delivered e-book? | Refused: return instead. | `shippedBooksCannotBeCancelled` |
| 49 | Returning an e-book after reading it? | Only within 7 days and if never downloaded. | `anEbookCanBeReturnedUntilDownloaded` |
| 50 | A return racing a download? | Exactly one wins, every time. | `aReturnAndADownloadCannotBothWin` |
| 51 | When is a preorder charged? | On release day, by the release job; nothing at checkout. | `preordersAreChargedOnRelease` |
| 52 | The price drops before release? | The lowest price since the order. | `thePriceIsTheLowestSinceTheOrder` |
| 53 | Two copies, three preorders? | The earliest two; the third waits, charged. | `limitedStockGoesToTheEarliestPreorders` |
| 54 | An order at 00:02, before the job? | Still a preorder, behind the others. | `anOrderBeforeTheReleaseJobQueuesBehindPreorders` |
| 55 | A preorder's card is declined? | Cancelled; its copy goes to the next. | `aDeclinedPreorderPassesItsCopyOn` |
| 56 | The processor is down at midnight? | Back at the head, price frozen, edition off sale, charged once by the next run. | `aProcessorOutageDuringReleaseIsRetriedSafely` |
| 57 | Withdrawn while a preorder is charged? | That line refunded; those behind cancelled uncharged. | `aWithdrawalDuringTheReleaseChargeRefundsTheLine` |
| 58 | Cancelling a preorder? | Free; the e-book can be preordered again. | `preordersCanBeCancelledBeforeRelease` |
| 59 | Withdrawing an edition with lines waiting? | Waiting lines refunded; held lines still ship. | `aWithdrawnEditionCancelsWhatIsWaiting` |
| 60 | A sixth device? | Refused; registering one again changes nothing. | `devicesAreLimited` |
| 61 | Rotating devices across a book club? | At most 2 removals in any 30 days. | `removingDevicesIsRateLimited` |
| 62 | Sharing or replaying a link? | It works once, watermarked with its owner. | `aSignedLinkDownloadsOnce` |
| 63 | An altered, spliced, garbage or old link? | Tampered, not a link, or expired. | `tamperedOrExpiredLinksAreRefused` |
| 64 | Rotating keys? | The previous key still verifies; older ones are retired. | `keysRotateWithoutBreakingFreshLinks` |
| 65 | A link issued before a refund or a device removal? | Refused when used. | `aLinkDiesWithItsLicenceOrDevice` |
| 66 | A withdrawn e-book someone owns? | Still readable; nobody can buy it. | `aWithdrawnEbookStaysReadable` |
| 67 | Do used link ids pile up? | Swept once expired. | `usedLinksAreForgottenAfterExpiry` |
| 68 | A price watch and several drops? | Fires once. | `aPriceWatchFiresOnce` |
| 69 | A watch already met? A new target? | Fires at once; replaces the old. | `aWatchAlreadyMetFiresAtOnce` |
| 70 | 5 watchers, 2 copies? | Two told, first come first served. | `backInStockTellsOnlyAsManyAsThereAreCopies` |
| 71 | Watchers and backorders? | Backorders first; watchers hear about copies left over. | `backordersComeBeforeAlerts` |
| 72 | Everything at once? | The books still balance. | `randomShoppingKeepsTheBooksBalanced` |

## 24. Scaling to Production

- **Services.** Catalog, search, reviews, recommendations, orders, payments, the library with its download service, and notifications, joined by events (Kafka). Search and downloads take most of the traffic; orders take most of the care.
- **Catalog.** A relational database: `works`, `editions` (ISBN unique), `price_history` (append-only), and category and series tables. Every write also records an event in an outbox, published by change data capture (Debezium).
- **Search.** Elasticsearch or OpenSearch, which are Lucene: segments, a refresh every second, background merges, BM25, fuzzy queries with Levenshtein automata, `nested` documents for editions (format and price on one edition), `search_after` with a point in time for paging, and a completion suggester for autocomplete. An indexer consumes catalog and rating events, but only as "this work changed": it re-reads the work from the catalog before indexing it, as the dirty set does here. A nightly job compares the index with the catalog, as `check()` does. Aliases let a whole new index be built and swapped in for mapping changes.
- **Typos at scale.** A spelling suggester built from the index terms and from what users search for; query logs give synonyms ("sci-fi" for "science fiction") and the zero-result queries to fix first.
- **Reviews.** Rows per review, with per-work aggregates (count, sum, per-star counts) updated in the same transaction. A moderation queue with machine scoring first and people for borderline cases; fraud signals such as bursts of 5-star reviews from new accounts.
- **Recommendations.** Item-to-item similarities computed in a nightly batch (Spark) over orders, the top 50 per work stored in a key-value store and served in milliseconds. Bestsellers from a streaming job (Flink) keeping decayed counts. Personal picks blend the two and are tested with A/B experiments; a model (two-tower or matrix factorisation) can replace cosine similarity later.
- **Stock and orders.** One row per edition and warehouse with `on_hand` and `reserved`, changed by conditional updates (`... WHERE on_hand - reserved >= :n`). Backorder queues as rows ordered by `(isbn, queued_at)`. Checkout payments as in [e-commerce-website](../e-commerce-website/): a saga that answers "pending" when the processor times out, and a recovery job that asks again with the same key.
- **Release day.** 50,000 preorders for a hit book at midnight. The release job is partitioned by edition; within an edition only the order of copies matters, so charges can run in parallel in batches as long as copies are assigned in queue order. Charges are rate-limited to what the processor allows and retried with the same keys. Lines in CHARGING after a crash are found by a recovery query and charged again with their own key and amount. E-books are granted as charges succeed, and the download service is scaled up beforehand.
- **E-books.** Files in object storage behind a CDN; the signed link becomes a CDN signed URL (or cookie) with a short expiry. Keys live in a key management service and rotate. Publishers who require it get real DRM (encrypted files with licence servers, such as Readium LCP) instead of, or on top of, watermarking. Used link ids live in a store with a time to live, such as Redis with `SET id 1 NX EX 300`.
- **Alerts.** Watches in a table indexed by `(isbn, target)`. A price event becomes one query: watches on that ISBN with a target at or above the new price. Notifications go through a queue, with per-customer rate limits and quiet hours.
- **Multi-region.** Search replicas and the CDN in every region; orders and payments in each customer's home region; the catalog replicated with a lag the index already tolerates.
- **Observability.** Search latency, the zero-result rate and how often "did you mean" is accepted; refresh lag and merge time; checkout conversion; preorder charge success and duration on release day; backorder age; download refusals by reason (expired, tampered, revoked); alert delivery; scrubber findings.

## 25. Design Decisions and Trade-offs

No design is best in every setting. Each row records what this solution chose, what else was considered, why the choice fits these requirements, and what it costs or when the alternative wins.

### Catalog

| Decision | Chosen | Alternatives | Why | Cost / when the alternative wins |
|---|---|---|---|---|
| What a product is | Works sold as editions | One flat product per ISBN; a work with formats as variants of one product | Readers think in books, warehouses in ISBNs; search shows one result per book | Two levels everywhere; flat products are simpler when each title has one format |
| Identifier | ISBN-13, ISBN-10 accepted and converted | Internal ids only; both ISBN forms stored | One canonical key; typos caught by the check digit | Books without an ISBN (some self-published or old titles) need internal ids |
| Edition changes | Immutable records replaced under a per-edition lock | Mutable fields; one catalog lock | Listeners see changes in order; reads need no lock | A new object per change |
| Price history | Every change kept forever | Only the current price; the lowest price tracked per preorder | Answers "lowest since" for any moment, and audits | Grows with every change; tracking per preorder would be cheaper with millions of preorders and few audits |

### Search

| Decision | Chosen | Alternatives | Why | Cost / when the alternative wins |
|---|---|---|---|---|
| Index | An inverted index with immutable segments | Scanning the catalog; a database `LIKE` or full-text column; one mutable index | Relevance, typos and facets need an inverted index; immutable segments give lock-free readers | Updates are deletes plus adds, and merging is needed; a database full-text column is enough for a small catalog |
| Freshness | Near real time: a refresh makes changes visible | Every write searchable at once; nightly rebuilds | Cheap writes, consistent snapshots, seconds of delay | A reader may see a price a second old; orders read the catalog, so nobody is charged it |
| Updating documents | Mark dirty, rebuild from the source | Apply each change event to the document | Idempotent, order-free, nothing lost | Every refresh reads the source; heavy write bursts reread the same work once per refresh, not once per change |
| Ranking | BM25 with field boosts | TF-IDF; learning to rank; vector search | Strong and explainable without training data | No personalisation or semantic matching ("books like Dune"); learning to rank wins once there are click logs |
| Typos | Optimal string alignment by word length, scanning terms | No typos; n-gram matching; phonetic codes; Levenshtein automata | Simple and exact for one process | Scanning every term is slow for millions of terms; production uses automata over a term dictionary |
| Several words | All required, relaxed when nothing matches | Always OR; a minimum share of words | Precise results, and no empty page | A query with one typo in an uncorrectable short word falls back to relaxed results |
| Stop words | Kept | Removed | BM25 already discounts them; titles such as *It* survive | Bigger postings for "the" |
| Facet counts | Disjunctive, from the matching candidates | Counts with every filter; precomputed counts | Readers can widen a search after narrowing it | Each facet is counted with its own filter left out, so several counting passes per query |
| Editions in the index | Nested inside the work's document | Flattened fields; one document per edition grouped at query time | Correct "hardcover under 10", one result per book | Updating one edition rewrites the whole work's document |
| Paging | A cursor after the last key, bound to a snapshot | Offsets; a server-side scroll | No repeats or skips, and cheap deep pages | No jumping straight to page 7; after 16 refreshes the snapshot is gone and later changes may show |
| Autocomplete | Phrases at word starts in a sorted map, ranked by sales | A trie; n-grams; a finite-state transducer | Simple range scans; "orch" finds "The Clockwork Orchard" | Memory per phrase; no typos in suggestions |

### Ratings and recommendations

| Decision | Chosen | Alternatives | Why | Cost / when the alternative wins |
|---|---|---|---|---|
| Reviews per customer | One per work, edited in place | Many reviews per customer | One voice per customer per book | No history of a customer's changing opinion beyond the current version |
| Moderation | Text waits; plain ratings publish at once; an edit waits while the old version stays live | Everything published at once; everything waits | Safe text without slowing simple ratings | A delay before text appears; ratings without text can still be abused (fraud detection's job) |
| Rating shown and ranked | Plain average shown and filtered; Bayesian average for sorting | One number everywhere; a Bayesian number shown | What is shown is what is filtered, and ranking needs evidence | Two numbers to explain; the prior's weight (10) is a judgement |
| Helpfulness | Wilson lower bound | Share of helpful votes; net votes; newest first | Rewards evidence and is cheap | Very new reviews rank low until voted on |
| Percentages | Largest remainder | Rounding each share | Always adds up to 100 | A share can be shown one point off its own rounding |
| Similar books | Cosine over distinct buyers, minimum support 2, kept online | Co-purchase counts; matrix factorisation; embeddings | Normalises popularity, easy to explain, updates at once | Pair counts grow with basket size squared; a nightly batch and a model win at scale |
| Bestsellers | Exponential decay kept by forward decay | Sliding-window counts; decaying every score on a timer | Exact ranking, O(1) per sale, nothing to update as time passes | Scores only compare within one epoch; a fixed window is easier to explain ("this week") |
| Cold start | What sells now | Editors' picks; asking the customer | Always available, no data needed | Not personal at all |

### Orders and preorders

| Decision | Chosen | Alternatives | Why | Cost / when the alternative wins |
|---|---|---|---|---|
| E-book double purchase | A PENDING licence claim before payment | Check ownership after payment and refund; a unique key per customer and e-book | Stops two tabs before any money moves | A claim must be released on every failure path |
| Holding copies | One shelf lock at a time, with rollback | All locks in sorted order (as in e-commerce-website); optimistic versions | No lock order, no deadlock | Another shopper may see a copy that is about to be released |
| Backorder service | Strict order: the head blocks smaller lines behind it | Serve whoever fits; priority to small lines | Fair and starvation-free | Copies can sit idle while the head waits; serving whoever fits sells faster |
| New orders while backorders wait | Refused or queued behind | Allowed to take free copies | Copies are promised in order | A shopper sees "out of stock" while copies are on the shelf |
| Charging backorders | At checkout | When copies are reserved | Simple: a backorder is a firm purchase | Money is taken for books that may be weeks away; charging on reservation is kinder but needs a second charge flow |
| Charging preorders | On release day, by a job | At checkout; an authorization at checkout and capture on release | No money taken months early; card holds would expire long before release | A card may fail on release day: the preorder is then cancelled |
| Preorder fairness | The edition goes on sale only after its preorders are charged | On sale at midnight regardless | No new order overtakes a preorder | Orders between midnight and the end of the job are preorders too |
| Price guarantee | Lowest price between the order and the first charge attempt | The price at checkout; the price on release day | What customers expect from preorder guarantees | Keeping every price; a retry keeps the first attempt's price even if the price drops again before it |
| Processor outage on release day | Back to the head, price frozen, edition off sale, same key next run | Skip the line and continue; a new key per attempt | Exactly one charge, and nobody overtakes | New orders wait as preorders until the next run; one failing line holds back its edition |
| Shipping for preorders | Free | Charged at release with the book | One line per release charge, a common promise | The store pays shipping on preorders |
| Withdrawal | Catalog first, then orders outside the catalog's lock; a closed shelf refuses new waiters | Orders as a catalog listener; cancel everything including held lines | No processor call under the catalog's lock; nothing stranded; paid copies still ship | Two steps, so a caller who withdraws through the catalog alone leaves waiting lines (the facade prevents it) |

### E-books and alerts

| Decision | Chosen | Alternatives | Why | Cost / when the alternative wins |
|---|---|---|---|---|
| Download authorization | HMAC-signed links with a key id, checked against state when used | Opaque tokens in a database; public-key signatures | The download server checks the signature alone; state checks make refunds stick | Shared secret on every download server; public keys (Ed25519) let servers verify without being able to sign |
| Single use | Used ids kept until expiry | Reusable links until they expire | Stops replay and sharing | State per download, bounded by the sweep |
| Link lifetime | 5 minutes | Hours; one use with no expiry | Short enough to make sharing pointless | A download that starts late must ask again |
| Protection | Watermarks (social DRM) | Encryption with a licence server | Readers keep their books in any app; sharing is traceable | Some publishers require encryption |
| Devices | 5, with at most 2 removals in 30 days | No limit; a fixed set | Limits account sharing without trapping honest readers | A customer who loses three devices in a month must call support |
| Back-in-stock alerts | As many as there are copies, in the order asked | Tell everyone; tell a fixed number | No thundering herd, fair | Some people told may not buy; the rest wait for the next delivery |
| Price watches | Fire once, then gone | Fire on every drop | No spam | A customer who wants a second alert must watch again |

## 26. Interview Q&A

Follow-up questions an interviewer typically asks once the design is on the board. Try answering before reading the answer.

### Catalog and search

#### Q1. Why separate works from editions?

Because readers and warehouses mean different things by "a book". A reader searches for *The Clockwork Orchard* once and wants to see it once, with "hardcover, paperback, e-book" under it. The warehouse, the price list, the tax rules and the stock are per edition: each format has its own ISBN, price, release date and shelf. So the search document is the work, with its editions nested inside it, and carts, orders and stock are per ISBN. Reviews belong to the work (a review of the story is the same whatever the binding), and recommendations count buyers per work, so buying the hardcover and later the e-book is one purchase of the book.

#### Q2. How does search stay fresh without slowing down writers or readers?

Writers only mark the work dirty: one insert into a concurrent set. A refresh, one at a time, rebuilds the dirty works into a new immutable segment, marks their old documents deleted in copied bitsets, and publishes a new snapshot with one volatile write. Readers take whichever snapshot is current and never lock; nothing they hold ever changes. The delay between a write and seeing it is one refresh interval (a second in Elasticsearch). That is fine for search, because nothing is sold from the index: checkout reads prices and stock from the catalog and the shelves.

#### Q3. Why rebuild documents from the catalog instead of applying the change events?

Events can arrive out of order, twice, or not at all. If a price change to 9.99 and then to 12.99 were applied in the wrong order, the index would show 9.99 forever. Rebuilding asks the source of truth "what is this work now?", so the result is the same however many events there were and in whatever order. The dirty mark is removed before the catalog is read, and set after the catalog changes, so a change during a refresh is either read by it or left marked for the next one. Production indexers work the same way: the event says only "work W changed".

#### Q4. How does the ranking work, and why boost fields?

BM25: each query term contributes its rarity (idf) times a saturating function of how often it occurs in a field, normalised by the field's length. Rare words count more, repeating a word has diminishing returns, and a word in a short field counts more than in a long one. Boosts weigh fields by what a match means: a title match (3) says far more than a description match (1), so "clockwork" puts *The Clockwork Orchard* above a guidebook whose description mentions clockwork drakes. Ties fall back to the Bayesian rating, then the work id, so the order is total. Learning to rank on click data is the next step once there is traffic.

#### Q5. How do you handle typos without matching everything?

Only words the index does not contain are corrected, so a correctly spelt word never turns into another one. The number of edits allowed grows with length: none for 3 letters or fewer ("cat" and "car" are both real words), one up to 7, two from 8. Swapping two neighbouring letters counts as one edit (optimal string alignment), which is the commonest typo. A corrected match scores 0.6 of an exact one per edit, so exact matches always win, and the page says "did you mean clockwork orchard". At scale the term dictionary is a finite-state transducer, and a Levenshtein automaton walks it, so only plausible terms are visited.

#### Q6. A query matches nothing. What then?

First, typos are corrected (Q5). Second, if no book contains every word, the search relaxes to books with most of the words and says so: "glass trees" shows *The Glass Tide* and *The Clockwork Orchard*, ranked by how many words matched. Only if even that finds nothing does the page fall back to suggestions, such as bestsellers in the category the reader was browsing. Every zero-result query is logged: they are the to-do list for synonyms ("sci-fi" for "science fiction") and for the catalog team.

#### Q7. Why do facet counts ignore their own filter?

Because a facet is a menu of choices, and the choices must stay visible after one is ticked. If the format counts were computed with "Paperback" applied, they would read "Paperback 6" and nothing else, and the reader could never add "E-book" without unticking first. So each facet is counted over the results of every filter except its own: after ticking Paperback, the format menu still says Hardcover 6, E-book 7, Audiobook 1, while the category and author counts do include the Paperback filter. Within one facet the values are ORed, across facets ANDed.

#### Q8. "Hardcover under 10" shows a book whose hardcover costs 24.99. Why, and how do you fix it?

That is the flattened-document bug. If a work's document stores `formats = [hardcover, ebook]` and `prices = [24.99, 9.99]`, then "hardcover" matches one edition and "under 10" matches the other, and the work passes both filters. The fix is to keep editions as nested objects and test every per-edition filter against one edition at a time: here an edition passes only if it is a hardcover and costs under 10, and none does. The hit then shows the cheapest edition that passed and only the formats that passed. In Elasticsearch this is the `nested` type with a `nested` query.

#### Q9. Why cursors instead of page numbers?

Page numbers are offsets, and offsets break when the data changes: a book added before position 20 between page 1 and page 2 pushes book 20 onto page 2 again, and a removal skips one. Deep offsets are also slow, because the engine must rank everything before the offset. A cursor carries the sort key of the last hit (and the work id as a tie-breaker), and the next page starts strictly after it, so nothing repeats. Here the cursor also names the snapshot, so later pages read the same point in time as the first, and a fingerprint of the search, so a cursor cannot be replayed against another query. Elasticsearch offers the same: `search_after` with a point in time.

#### Q10. How does autocomplete work, and how would you scale it?

Every work contributes phrases starting at each word of its title and of its authors' names: "the clockwork orchard", "clockwork orchard", "orchard", "ada quill", "quill". They sit in a sorted map per segment, so a typed prefix is a range scan, and the matches are ranked by recent sales. At scale a completion suggester keeps the phrases in an in-memory finite-state transducer with weights, answering in a few milliseconds; the client waits until typing pauses (debounce) and needs 2 characters; the most common prefixes can be cached at the edge. Typo-tolerant prefixes and personal history are the usual next features.

#### Q11. Someone pastes an ISBN. What happens?

Hyphens and spaces are removed; if what is left is 10 or 13 digits (an X allowed at the end of an ISBN-10) and the check digit is valid, it is an exact lookup in each segment's ISBN map, and the result is exactly that edition, with its own format and price, not the work's cheapest edition. A string of digits with a wrong check digit is searched as text instead. A withdrawn edition is not found by its ISBN, though its work still is through its other editions.

### Ratings and recommendations

#### Q12. Why not sort by average rating?

Because a single 5-star review would beat two thousand averaging 4.8. Few ratings are weak evidence, so each work starts with 10 imaginary ratings at the store's mean: one 5-star rating with a store mean of 3.9 becomes (5 + 39) / 11 = 4.0, while twenty averaging 4.8 become 4.5. As real ratings accumulate they swamp the prior. It is the same formula as IMDb's weighted rating. The page still shows the plain average, and the "4 stars & up" filter uses the shown number, so the reader never sees a 4.2 book excluded from "4 stars & up".

#### Q13. How do you rank the most helpful reviews?

By the lower bound of the Wilson score interval on the share of helpful votes, at 95% confidence. It answers "what share of readers find this helpful, at least, given the evidence?": 1 helpful vote of 1 gives 0.21, 9 of 10 give 0.60. Sorting by the plain share would put 1 of 1 at 100% on top; sorting by the number of helpful votes would freeze the oldest reviews at the top forever. Votes are one per voter (changeable), never on one's own review, and only on published reviews.

#### Q14. How do you stop review fraud?

Several layers, since no single rule is enough:
- one review per customer per book, and a verified-purchase badge decided from paid, uncancelled orders;
- text moderated, by a model first and people for borderline cases;
- signals such as bursts of 5-star reviews from new accounts, accounts linked to the author or publisher, or the same text across books;
- rate limits per account and device;
- optionally a heavier weight for verified reviews in the average, and votes counting only from accounts with history.
The Bayesian prior also blunts a handful of fake reviews on a book with many real ones.

#### Q15. How does "customers who bought this also bought" work, and why cosine?

Item-to-item collaborative filtering. For each pair of works, count the distinct customers who bought both, and divide by √(buyers(a) × buyers(b)): the cosine of the two buyer sets. Raw counts would put the bestseller on every list, because everyone buys it; dividing by its many buyers removes that. With 10 buyers of *The Glass Tide*, 3 of *Orchard* (all of whom also bought *Tide*) and 2 of *Harvest* (both of whom bought *Orchard*), *Orchard* scores 0.82 with *Harvest* and 0.55 with *Tide*. Pairs with fewer than 2 co-buyers are ignored as noise. It is item-to-item because the item graph changes slowly and can be precomputed, unlike customer-to-customer similarity.

#### Q16. What does a new customer see?

What sells now: bestsellers with time decay, "Popular right now". Once the customer buys something, the picks become the next unowned book of each series they read, then books similar to what they own (summed over everything they own), topped up with what sells now. Owned and withdrawn books are never suggested. Asking a few questions at sign-up, or editors' picks per category, are common improvements to the cold start.

#### Q17. How do you keep a bestseller list that forgets old sales without recomputing everything?

Exponential decay with a 7-day half-life, kept by forward decay. Instead of shrinking every score as time passes, each sale adds e^(λ(t − epoch)), which grows with the sale's time. At any moment every score is its true decayed score times the same factor, so the ranking is exact and a sale costs O(1). The weights grow, so before an exponent passes 300 the epoch moves forward and every score is multiplied down once. 10 sales a month ago weigh about 0.51 against 6 sales today.

### Orders

#### Q18. How do you stop a customer buying the same e-book twice, even from two tabs?

Before any money moves, checkout claims the licence: under the customer's account lock, a PENDING entry for that e-book is written, unless an ACTIVE one ("You already own it") or another PENDING one ("already being bought in order O-1007") exists. Two tabs racing are serialised by the account lock, so exactly one claim succeeds and the other checkout stops before charging. Payment turns the claim ACTIVE; every failure path (a refused line, a decline, a cancelled or declined preorder) releases it. A database would use a unique constraint on (customer, ISBN) over active and pending licences.

#### Q19. How do you sell the last copy to exactly one shopper, across a cart of several books, without deadlocks?

Each edition's stock changes only under its shelf's lock, with "check available, then reserve" inside it, so two shoppers can never both take the last copy. A cart takes shelf locks one at a time, holding the copies it gets, and if a later line fails, it gives back what the earlier ones took. Since no checkout ever holds two shelf locks at once, there is no lock order to get wrong and no deadlock. The cost is that a shopper may be refused a copy that a failing checkout is about to release. The alternative, used in the e-commerce module, sorts the locks and takes them all, which is atomic but needs the ordering discipline.

#### Q20. Why serve backorders strictly in order? Isn't that wasteful?

It is fair: the customer who ordered first gets served first, and no line can be overtaken forever by smaller ones (starvation). The cost is idle copies: if the head needs 2 and 1 arrives, that copy waits for the head, even though the line behind needs just 1. A store could choose "serve whoever fits", selling faster but making large orders wait indefinitely. Strict order also means a new order cannot take free copies while the queue has lines, because those copies are promised. Back-in-stock alerts go out only for copies left after the queue.

#### Q21. The customer double-clicks "Place order".

Both requests carry the same idempotency key. The first registers the key with `putIfAbsent`; the second finds it and, if the cart matches (customer, editions, quantities, backorder choice), returns the same order, or "still being placed" if the first is still running. The same key with a different cart is refused. A failed attempt removes its key, so the customer can fix the card and retry with the same key. Every processor call carries a key derived from business ids (`checkout-<order>`, `preorder-<line>`, `cancel-<line>`), so a retried call never charges or refunds twice.

#### Q22. How are tax and shipping worked out, and what happens to shipping on a cancellation?

Tax depends on the format, not the work: here printed books are zero-rated and digital editions pay 5%, rounded half up on each line, as many tax authorities require. Shipping is 3.99 when the printed books paid at checkout come to less than 35.00; e-books do not count toward the threshold because nothing ships. Cancelling a line refunds it; cancelling the last printed line paid at checkout also refunds the shipping, because nothing will ship any more. Preorders ship free, so their release charge is just the book and its tax.

#### Q23. A refund and a download race for the same e-book. Who wins?

Exactly one of them, decided by the customer's account lock. The return checks, under the lock, that the e-book has never been downloaded, and revokes the licence; the download checks, under the same lock, that the licence is still ACTIVE, and counts the download. Whichever takes the lock first wins: either a refund with no file, or a file with no refund. Never both, which a test checks over 20 racing pairs.

### Preorders

#### Q24. Why not charge preorders at checkout, or authorize at checkout and capture on release day?

Charging at checkout takes money months before the book exists, and every cancellation becomes a refund; many stores promise not to do it. Authorizing at checkout does not work either: a card hold typically lasts about 7 days, far shorter than a preorder. So the release job charges each preorder on release day. The risk is a card that has expired or been cancelled since: the charge is declined, the preorder is cancelled, its copies go to the next preorder, and the customer is told. A reminder to check the card a few days before release would reduce those declines.

#### Q25. How does the price guarantee work?

Every price of every edition is kept with its time. When a preorder is first charged, the price is the lowest the edition had from the moment of the order until then: the price in force at the order, and every later price. Ordered at 12.99, dropped to 9.99, back up to 14.99: charged 9.99 plus tax, "the lowest price since you ordered". A customer who ordered after the rise to 14.99 pays 14.99. Once an attempt has been made, that price is frozen for retries (Q28).

#### Q26. Copies are scarce on release day. Who gets them?

The earliest preorders. The release job takes preorders in the order placed, and each one charged takes copies if the queue is empty and enough are free. When copies run out, the later preorders are still charged and join the edition's backorder queue, in the same order, and are served as copies arrive. A declined card gives its copies to the next preorder.

#### Q27. Someone orders at 00:02 on release day, before the job has run. And at 00:30, after it?

At 00:02 the edition is not on sale yet: it goes on sale only when the release job has charged all its preorders. So the order is a preorder too, and queues behind the earlier ones; with two copies and two earlier preorders, it is backordered. At 00:30, after the job, it is an ordinary order. The subtle case is a checkout that started while the job was running and registers its preorder just after the job finished: it finds the edition on sale and is charged at once rather than left in a queue nobody will process.

#### Q28. The card processor is down at midnight. What happens?

The charge fails without an answer, so nobody knows whether the card was charged. The line goes back to the head of the preorders, keeping the price of the attempt, and the edition stays off sale, so no new order overtakes it; the job moves on to the next edition. The next run charges it again with the same key and the same amount. If the first attempt did go through, the processor recognises the key and returns that charge instead of taking the money again; if not, it charges now. The price must stay frozen because real processors refuse a key reused with a different amount: the test checks a customer charged exactly once although the answer was lost and the price dropped between the runs.

#### Q29. The release job crashes halfway. What then?

Lines are processed one at a time, and each moves PREORDERED, CHARGING, then its outcome. In production that state and the frozen price are written before the processor is called. After a crash:
- lines already processed are skipped, because they are no longer PREORDERED;
- lines still PREORDERED are processed by the next run;
- a line left in CHARGING is found by a recovery query and charged again with its own key and stored amount, which the processor deduplicates.
The edition goes on sale only once its queue is empty, so a crash leaves it in the safe state: off sale, with new orders queueing as preorders. Here the scrubber reports any line stuck in CHARGING.

#### Q30. How would you charge 50,000 preorders at midnight?

Order matters only where copies are scarce, and only for who gets copies, not for when the cards are charged. So: assign copies in queue order first (a cheap pass over the queue in the database), then charge in parallel batches, rate-limited to what the processor accepts and retried with the same keys; a declined line hands its copies to the next one in a second pass. E-books have no scarcity, so their preorders can be charged fully in parallel. Partition the job by edition across workers, scale the download service before midnight, and spread the "it is out" notifications.

#### Q31. The publisher delays the release.

Not modelled, but simple to add: change the edition's release date. The release job only picks editions released by today, so the preorders keep waiting, the price guarantee keeps running (it covers the order until the charge), and customers are told and may cancel for free. Moving the date earlier works the same way: the next midnight run picks it up.

#### Q32. An edition is withdrawn while orders are in flight.

The facade withdraws it in the catalog first (search drops it, alert watches go), then tells the order service, outside the catalog's lock because refunds call the processor. The order service closes the edition's shelf, then cancels and refunds every preorder and backorder waiting for it; lines with copies already held still ship, and owned e-books stay readable. A checkout or release charge that was in the middle of charging the card when this happened finds the shelf closed when it tries to queue its line, and cancels and refunds it instead. Without the closed shelf, that line would wait forever in a queue nobody will ever serve. Two tests withdraw the edition from inside the processor call to prove it.

### E-books

#### Q33. How do download links work, and why HMAC?

A link is `keyId.claims.signature`: the claims (customer, ISBN, device, expiry 5 minutes ahead, a random id) are signed with HMAC-SHA256 under a secret key. The download server, often a separate fleet or a CDN, checks the signature and the expiry by itself, without asking the store, which is what lets downloads scale. HMAC is fast and simple when the signer and the verifier share a secret; public-key signatures (Ed25519) are the choice when verifiers must not be able to sign. The signature is compared in constant time. Then state is checked at redemption: licence still active, device still registered, link not used before.

#### Q34. A link is shared on a forum.

It works once, for 5 minutes, and only while the owner's licence and device stand. The first person to use it gets a file watermarked "Licensed to ann (order O-1001)", which identifies the leaker; everyone else is told it has been used. In production the download request is also authenticated as the device named in the link (a device token), so a stranger cannot use it at all.

#### Q35. How do you rotate signing keys without breaking links?

Each link names the key that signed it. The signer keeps the current key and the previous one: new links use the current key, and links signed with the previous key still verify, so rotating never breaks a link handed out a moment before. A key two rotations old is refused as retired. Rotation must therefore happen less often than a link's lifetime, so no valid link is ever signed with a retired key. Keys belong in a key management service, and a leaked key is handled by rotating twice.

#### Q36. Why limit device removals, and why a sliding window?

The 5-device limit alone is easy to beat: register 5 friends' devices, download, remove them, register 5 more, and one purchase feeds a book club. Limiting removals to 2 in any 30 days stops that while still letting an honest reader replace a lost phone. A calendar-month limit would allow 2 removals on the 31st and 2 more on the 1st; a sliding window means any 30 days, and the refusal names the date of the next possible removal.

#### Q37. Watermarks or DRM?

Watermarking ("social DRM") stamps each file with the buyer's name and order: readers can use any app and keep their books, and a leaked copy points to its source. Encryption-based DRM ties the file to approved apps and licence servers; it is stronger against casual copying, is broken by determined people anyway, and annoys honest readers. Many publishers accept watermarks; some contracts require encryption, which would replace the file-serving step, not the licence model.

### Alerts, consistency and extensions

#### Q38. 10,000 people watch a sold-out book and 3 copies arrive.

First the backorder queue takes what it needs; watchers hear only about copies left over. Then only as many watchers as there are copies are told, in the order they asked, and they leave the list; the others stay for the next delivery. Telling all 10,000 at once is a thundering herd: thousands of simultaneous checkouts for 3 copies, 9,997 disappointed customers, and a load spike. A refinement holds the copy for the notified customer for a short time.

#### Q39. How do you know nothing is out of step?

Every service has a scrubber that recomputes its invariants from the data:
- orders: copies reserved equal copies held by lines, on hand equals received minus shipped, every queued line is waiting, nothing is on sale with preorders left, nothing waits for a withdrawn edition, each order's checkout charge equals its lines and shipping, cancelled lines are refunded exactly, licences match the lines;
- ratings: star counts equal the published reviews, and the store totals equal their sum;
- recommendations: buyer and co-buyer counts equal a recount from purchase histories;
- search: every sellable work has exactly one live document with current editions, prices and ratings, and nothing else is findable.
On top of that, the processor's net equals the orders' net. Production runs the same checks as nightly reconciliation jobs, including against the processor's settlement files.

#### Q40. What would you add next?

- Release-date changes, with notices to preorder customers.
- Territorial rights: an e-book may be sold only in some countries, which filters search and checkout by the customer's region.
- Lending an e-book to a friend for 14 days (a licence that moves and comes back), and family sharing.
- Subscriptions: licences with an end date.
- Reading position and highlights synced across devices.
- Used books from marketplace sellers: several offers per edition.
- Learning to rank from clicks, and personalised search.
- Several warehouses and delivery promises (the e-commerce module).

## 27. Complexity

| Operation | Time |
|---|---|
| Add or reprice an edition | O(1) plus the listeners (marking a work dirty, checking its price watches) |
| Lowest price since | O(price changes of the edition) |
| Refresh with D changed works | O(D × document size) to build one segment, plus copying the touched deletion sets |
| Merge | O(live documents × document size) |
| Search with T words over S segments | Typos: O(T × V) edit-distance checks over V indexed terms, each stopped early. Scoring: O(postings of the terms). Filters and facets: O(C × (E + F)) for C candidates with E editions and F facets. Sorting: O(C log C) |
| ISBN lookup | O(S) |
| Autocomplete | O(S × log P + M log M) for P phrases and M matches |
| Submit, moderate or vote | O(1) under the work's lock |
| List reviews | O(R log R) for R reviews of the work |
| Purchase of k works by a customer owning n | O(k × n) pair updates |
| Also bought | O(N log k) for N works bought together with it, with a bounded heap |
| Picks for a customer owning n works | O(n × N) plus O(W log W) to fill with what sells now |
| Bestsellers | O(W log k) over W works with sales, with a bounded heap |
| Checkout with L lines | O(L) claims and shelf operations, and one processor call |
| Serve a backorder queue | O(lines served) |
| Release job | One processor call per preorder |
| Cancel a line | O(lines of the order + length of the queue) |
| Download link, redemption | O(1) plus one HMAC |
| Sweep used links | O(used links) |
| A price drop | O(watches on the edition) |
| Back in stock | O(watchers told) |
| `check()` | O(orders × lines + shelves × queue length + reviews + co-purchase pairs + indexed documents × editions) |
| Memory | O(works + editions + price changes + postings + reviews + co-purchase pairs + orders + licences + used links + watches) |

## 28. Interview Plan (60-90 min)

| Minutes | Focus |
|---|---|
| 0-8 | Clarify: works and editions, formats, what search must handle, preorders, e-book rules, what is out of scope. |
| 8-18 | Entities and class diagram: work, edition, index document, review, order line, shelf, licence. |
| 18-35 | Search: analyzer, inverted index, BM25 with boosts, typos, relaxed matching, disjunctive and nested facets, refresh and snapshots, cursors, autocomplete. |
| 35-45 | Ratings and recommendations: Bayesian average, Wilson bound, largest remainder; cosine similarity, minimum support, series, cold start, forward decay. |
| 45-58 | Orders: e-book claims, holds with rollback, the backorder queue, idempotency, tax and shipping, cancellations, e-book returns and the race with downloads. |
| 58-70 | Preorders: the release job, the price guarantee, fairness at 00:02, outages and retries with the same key, crashes, withdrawals. |
| 70-80 | E-books: signed links, single use, state checks at redemption, key rotation, device limits, watermarks. |
| 80-90 | Scale: Elasticsearch, batch recommendations, release-day load, CDN signed URLs, reconciliation. |

## 29. Project Structure and How to Run

```
online-bookstore/
├── src/main/java/com/lld/bookstore/
│   ├── OnlineBookstoreDemo.java, Bookstore.java, BookstoreException.java, Notifier.java
│   ├── model/       Money, Isbn, Format
│   ├── catalog/     CatalogService, CatalogListener, Work, Edition, Series, Categories
│   ├── search/      SearchIndex, Analyzer, EditDistance, Segment, Snapshot, WorkDoc, EditionDoc, Field,
│   │                SearchQuery, SearchResult, Hit, Facet, FacetCount, PriceBand, Sort, Cursor
│   ├── rating/      RatingService, RatingSummary, ReviewView, Prior, PurchaseCheck, RatingListener
│   ├── recommend/   RecommendationService, Recommendation
│   ├── order/       OrderService, Order, OrderLine, LineStatus, Shelf, CartItem, StockLevel, TaxPolicy,
│   │                PaymentGateway, Charge, PaymentUnavailableException, PaymentDeclinedException,
│   │                OutOfStockException, PurchaseListener, StockListener
│   ├── digital/     Library, LinkSigner, LinkClaims, Download
│   └── alerts/      AlertService
└── src/test/java/com/lld/bookstore/
    ├── support/                  MutableClock, FakePayments, RecordingNotifier, TestStore
    ├── CatalogTest.java          (ISBN check digits and conversion, price history, categories, rules)
    ├── SearchTest.java           (ranking, folding, typos, relaxed matching, ISBNs, facets, nested filters,
    │                              ratings, refresh, cursors, merging, autocomplete)
    ├── RatingTest.java           (Bayesian average, one review each, moderation, edits, Wilson, votes,
    │                              percentages, verified purchases)
    ├── RecommendationTest.java   (cosine, minimum support, editions, series, cold start, decay, exclusions)
    ├── OrderTest.java            (mixed carts, shipping, e-book claims, the last copy, rollback, withdrawals
    │                              during checkout, declines, retries, queues, cancellations, returns, races)
    ├── PreorderTest.java         (release charges, the price guarantee, scarce copies, 00:02 orders,
    │                              declines, outages, withdrawals during release, cancellations)
    ├── DigitalTest.java          (devices, removals, signed links, tampering, rotation, revocation, sweeping)
    ├── AlertTest.java            (price watches, back in stock, queues first)
    └── ConcurrencyTest.java      (eight threads doing everything at random; the books still balance)
```

```bash
mvn -pl online-bookstore test
mvn -q -pl online-bookstore compile exec:java
```

An excerpt of the demo's output:

```
=== 2. Search ===
"clokwork orchrd" (did you mean: clockwork orchard): [The Clockwork Orchard]
"glass trees" (no book has both words, relaxed=true): [The Glass Tide, The Clockwork Orchard]
Ticked Paperback: 6 books; format counts still show the others: Hardcover=6, Paperback=6*, E-book=7, Audiobook=1
Hardcover + Under 10 for The Clockwork Orchard (24.99 hardcover, 9.99 e-book): 0 results; Hardcover + 20 to 50: [The Clockwork Orchard]
Paged 4 at a time while a new book was indexed: 10 books, 10 distinct, new book seen: false (all pages read snapshot 1); a new search finds 11

=== 3. Ratings and reviews ===
Café Stories: 5.0 stars from 1 rating -> Bayesian 4.00
The Glass Tide: 4.8 stars from 20 ratings -> Bayesian 4.50
Review with 1/1 helpful: Wilson 0.21; with 9/10: Wilson 0.60; most helpful first: [9/10, 1/1]

=== 5. Checkout: printed books and e-books ===
Cy buys the same e-book in two tabs at once: 1 order and 1 refusal (the licence claim), charged 12.59
Eight shoppers race for the last Glass Tide paperback: 1 gets it; now 3 on hand, 3 promised, 0 available

=== 7. Preorders ===
00:02 on release day, before the release job: Max's order is PREORDERED
Release job: 5 preorder lines processed in the order placed (2 hardcovers in stock; Kit's card is declined)
  jo: Winter of Gears (hardcover) -> READY_TO_SHIP at 27.99
  kit: Winter of Gears (hardcover) -> CANCELLED
  lou: Winter of Gears (hardcover) -> READY_TO_SHIP at 27.99
  max: Winter of Gears (hardcover) -> BACKORDERED at 27.99
  Winter of Gears (e-book) is out today: charged 10.49 (the lowest price since you ordered) and it is now in your library

=== 8. E-books: devices, signed links, returns ===
A third removal within 30 days: refused - You can remove 2 devices every 30 days; the next removal is possible on 2026-04-11
The same link again: refused - This download link has already been used
10 races between a return and a download of the same e-book: exactly one side won in 10 of 10

=== 10. Random load, then every scrubber ===
Money taken equals the processor's books: true
Scrubbers (stock, queues, licences, payments, ratings, co-purchases, search index): no problems
```
