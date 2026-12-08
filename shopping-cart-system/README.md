# Shopping Cart System

> Design the cart and checkout of an online shop: a promotion engine where each unit gets at most one offer, coupon stacking that picks the cheapest allowed mix and explains every unused code, exact money with discounts split over lines for tax and refunds, a guest cart merged at sign-in, versioned carts changed by compare-and-set from several devices, and a checkout that orders exactly what the shopper reviewed.

A cart looks like a list with a total. The hard parts are elsewhere. Offers interact: a unit can qualify for "3 for 2" and "10% off groceries", a percentage code competes with a fixed one, and an exclusive flash code beats both or loses to them. The shopper should get the best allowed price and a reason for every code that did not apply. Money must be exact to the cent, and discounts must land on lines so tax and refunds are right. The same cart is edited from a phone and a laptop at once, apps resend taps on bad networks, a guest signs in with a full cart, and prices, stock and offers change while a cart sits for days. Checkout must place exactly the order the shopper reviewed, or refuse and show what changed, even when 30 shoppers race for a code with 10 uses or for the last unit in stock. This module models all of this with immutable versioned carts and compare-and-set, request ids kept inside the cart, a unit-based promotion pipeline, a full search of coupon combinations, largest-remainder splitting, an atomic two-cart write for the merge, and a checkout that claims scarce things one by one and undoes them if a later step fails.

---

## Table of Contents

1. [Problem Statement](#1-problem-statement)
2. [Clarifying Questions](#2-clarifying-questions)
3. [Requirements](#3-requirements)
4. [Use Case Diagram](#4-use-case-diagram)
5. [Core Entities](#5-core-entities)
6. [Class Diagram](#6-class-diagram)
7. [Sequence Diagram: Two Devices, a Retried Tap and a Stale Screen](#7-sequence-diagram-two-devices-a-retried-tap-and-a-stale-screen)
8. [Sequence Diagram: Signing In Merges the Guest Cart](#8-sequence-diagram-signing-in-merges-the-guest-cart)
9. [Sequence Diagram: Checkout](#9-sequence-diagram-checkout)
10. [State Machine Diagrams](#10-state-machine-diagrams)
11. [Activity Diagram: Pricing a Cart](#11-activity-diagram-pricing-a-cart)
12. [Offers, Coupons and Money in Detail](#12-offers-coupons-and-money-in-detail)
13. [Data Flow Diagram: Carts, Prices, Codes and Stock](#13-data-flow-diagram-carts-prices-codes-and-stock)
14. [Design Patterns, Principles and Best Practices](#14-design-patterns-principles-and-best-practices)
15. [Concurrency and Thread Safety](#15-concurrency-and-thread-safety)
16. [Edge Cases and Cross-Questions](#16-edge-cases-and-cross-questions)
17. [Scaling to Production](#17-scaling-to-production)
18. [Design Decisions and Trade-offs](#18-design-decisions-and-trade-offs)
19. [Interview Q&A](#19-interview-qa)
    - [Q1. Why is a cart an immutable value with a version, rather than an object with a lock?](#q1-why-is-a-cart-an-immutable-value-with-a-version-rather-than-an-object-with-a-lock)
    - [Q2. Two devices change the same cart at once. What happens?](#q2-two-devices-change-the-same-cart-at-once-what-happens)
    - [Q3. Why does setting a quantity need the version the shopper saw, when adding does not?](#q3-why-does-setting-a-quantity-need-the-version-the-shopper-saw-when-adding-does-not)
    - [Q4. How do you stop a resent "add to cart" from adding twice?](#q4-how-do-you-stop-a-resent-add-to-cart-from-adding-twice)
    - [Q5. How does the guest cart merge into the account cart, and what if sign-in is retried?](#q5-how-does-the-guest-cart-merge-into-the-account-cart-and-what-if-sign-in-is-retried)
    - [Q6. How would you store carts in production?](#q6-how-would-you-store-carts-in-production)
    - [Q7. How do you stop two offers from discounting the same unit?](#q7-how-do-you-stop-two-offers-from-discounting-the-same-unit)
    - [Q8. How is an order discount split over the lines, and why bother?](#q8-how-is-an-order-discount-split-over-the-lines-and-why-bother)
    - [Q9. Why compute tax per line, after discounts?](#q9-why-compute-tax-per-line-after-discounts)
    - [Q10. How do you handle rounding so the receipt adds up?](#q10-how-do-you-handle-rounding-so-the-receipt-adds-up)
    - [Q11. Which coupons apply when a shopper enters several?](#q11-which-coupons-apply-when-a-shopper-enters-several)
    - [Q12. Why try every combination instead of choosing greedily?](#q12-why-try-every-combination-instead-of-choosing-greedily)
    - [Q13. How do you tell the shopper why a code did not apply?](#q13-how-do-you-tell-the-shopper-why-a-code-did-not-apply)
    - [Q14. When is a coupon checked: when it is added, or when the cart is priced?](#q14-when-is-a-coupon-checked-when-it-is-added-or-when-the-cart-is-priced)
    - [Q15. How do you stop a coupon with 10 uses from being used 11 times?](#q15-how-do-you-stop-a-coupon-with-10-uses-from-being-used-11-times)
    - [Q16. How do you enforce "first order only" when two checkouts race?](#q16-how-do-you-enforce-first-order-only-when-two-checkouts-race)
    - [Q17. How do you stop people from guessing codes?](#q17-how-do-you-stop-people-from-guessing-codes)
    - [Q18. The price changed between the cart page and the pay button. What happens?](#q18-the-price-changed-between-the-cart-page-and-the-pay-button-what-happens)
    - [Q19. How do you make checkout safe to retry?](#q19-how-do-you-make-checkout-safe-to-retry)
    - [Q20. Checkout fails halfway. How do you undo what was done?](#q20-checkout-fails-halfway-how-do-you-undo-what-was-done)
    - [Q21. Two shoppers buy the last unit. Who gets it?](#q21-two-shoppers-buy-the-last-unit-who-gets-it)
    - [Q22. Why not reserve stock when the item is added to the cart?](#q22-why-not-reserve-stock-when-the-item-is-added-to-the-cart)
    - [Q23. How does this scale to millions of carts and a flash sale?](#q23-how-does-this-scale-to-millions-of-carts-and-a-flash-sale)
    - [Q24. How would you add several currencies, or gift cards?](#q24-how-would-you-add-several-currencies-or-gift-cards)
    - [Q25. How would a returns flow use the line shares?](#q25-how-would-a-returns-flow-use-the-line-shares)
20. [Complexity](#20-complexity)
21. [Interview Plan (60-90 min)](#21-interview-plan-60-90-min)
22. [Project Structure and How to Run](#22-project-structure-and-how-to-run)

---

## 1. Problem Statement

Shoppers add products to a cart from one or several devices, as guests or signed in. They change quantities, remove products, save products for later and add coupon codes. The cart is always priced with today's prices. Pricing applies the merchant's automatic offers (3 for 2, bundles, category discounts, spend tiers), then the best allowed mix of the shopper's codes, then delivery, then tax per line. The cart tells the shopper what changed since they added each item: price changes, low stock, products no longer sold. It also says why each unused code did not apply. Signing in folds the guest cart into the account's cart. Checkout turns exactly the reviewed cart into an order. It counts coupon uses and takes stock, and it stays correct under retries and races.

## 2. Clarifying Questions

| Question | Assumption |
|---|---|
| Guests or accounts? | Both. A guest cart lives under a cookie id. Signing in merges it into the account's cart. Only signed-in customers can check out. |
| Which offers? | Automatic offers in the merchant's order: percent off a category, buy X get Y free, money off a bundle, percent off the order (with a cap), money off the order, spend tiers. A shipping policy charges a delivery fee below a free-delivery threshold (5.00, free from 50.00 in the tests). A coupon can carry any of these offers, or free delivery. |
| Do offers stack? | Each unit gets at most one item offer: the first one in the merchant's order that takes it. Order offers apply one after another to the running total. Coupons: at most one of each kind (item, order, delivery). An exclusive coupon stands alone and turns off the automatic offers. |
| Which codes are used? | The shop prices every allowed combination of the shopper's valid codes and keeps the lowest total. On a tie, the mix with fewer codes wins. Every unused code gets a reason. |
| Coupon rules? | Start and end dates, minimum spend (measured after automatic item offers), first order only, once per customer, a total number of uses. Up to 5 codes per cart. |
| A price changes while the item sits in the cart? | The cart always uses today's price and tells the shopper what changed since the price they saw when adding. |
| Stock? | Checked when adding, shown when pricing, taken at checkout (all or nothing). Adding to the cart reserves nothing. |
| Taxes? | Per line, on the amount after discounts, by tax category (20%, 5% or 0%). Delivery is not taxed (a simplification). |
| Several devices? | Adds, removals, saves and code changes are applied again on the latest cart if another device changed it first. Setting a quantity needs the cart version the shopper saw. |
| Retries? | Each add carries a request id, and the cart remembers its last 100. Each checkout carries an idempotency key. |
| Old carts? | Guest carts idle for 30 days are deleted, as are merged and checked-out carts 30 days after their last change. Account carts stay. |
| Out of scope | Payment, delivery slots, gift cards, loyalty points, several currencies, returns. Discussed in the Q&A. |

## 3. Requirements

**Functional**
- Carts: guest and account carts. Add with a request id; set a quantity (0 removes the line); remove; save for later; move back. Limits: the product's per-order maximum, stock, 50 different products.
- Codes: add (normalised; unknown and ended codes are refused at once) and remove. After 5 unknown codes in an hour, the cart must wait.
- Pricing, in this order:
  - today's prices;
  - automatic item offers, each unit taken at most once, then an item coupon on the units left;
  - order offers on the running total, split over the lines;
  - delivery with a free-delivery threshold;
  - tax per line;
  - the best coupon mix, with a reason for every unused code;
  - notices for price changes, low stock, limits and products no longer sold.
- Sign-in merge: quantities add up within the per-order limit and stock. Saved items and codes carry over. The guest cart closes. Anything left out gets a notice.
- Checkout:
  - needs the reviewed cart version and total;
  - refuses guests, empty carts and unresolved problems;
  - counts coupon uses, takes stock, closes the cart;
  - gives the customer a new cart.
- Housekeeping: idle and closed carts are purged.

**Non-functional**
- No lost updates: changes made at once from several devices are all kept, or refused with the current cart. Nothing is silently overwritten.
- Retries never add twice, merge twice or order twice.
- Money is exact: line discounts add up to the offers, and line totals add up to the cart total, to the cent.
- A coupon is never used beyond its limits, and stock is never sold twice, under any concurrency.
- A refused checkout leaves nothing behind: no coupon use counted, no stock taken, no first-order claim.
- The shopper is never charged a total they did not review.

## 4. Use Case Diagram

```mermaid
flowchart LR
    guest(["Guest shopper"])
    customer(["Signed-in customer"])
    merchant(["Merchant"])
    sweeper(["Housekeeping job (daily)"])
    subgraph shop ["Shopping Cart System"]
        edit(["Add, change, remove items"])
        later(["Save for later, move back"])
        codes(["Add or remove codes"])
        price(["See the priced cart and what changed"])
        merge(["Sign in: merge the guest cart"])
        checkout(["Check out the reviewed cart"])
        catalogue(["Set prices, stock, products sold"])
        offers(["Set automatic offers and coupons"])
        purge(["Delete idle and closed carts"])
    end
    guest --> edit
    guest --> later
    guest --> codes
    guest --> price
    guest --> merge
    customer --> edit
    customer --> later
    customer --> codes
    customer --> price
    customer --> checkout
    merchant --> catalogue
    merchant --> offers
    sweeper --> purge
```

## 5. Core Entities

| Entity | Responsibility |
|---|---|
| `CartService` | Facade for shoppers: carts, items, codes, the sign-in merge, pricing with notices, housekeeping. Applies every change by compare-and-set. |
| `Cart`, `Cart.Draft`, `CartLine`, `CartStatus`, `Owner` | An immutable cart with a version: lines with the price seen, saved items, codes, recent request ids. A draft builds the next version. |
| `CartStore` | Carts by id. Swaps a cart in only from the version that was read; swaps two carts at once for the merge. |
| `PricingEngine` | Prices a list of items with automatic offers and coupons; tries every allowed coupon combination; explains unused codes. |
| `Promotion` (sealed): `ItemPromotion`, `OrderPromotion`, `FreeShipping` | Offer rules: category percent off, buy X get Y free, bundles; order percent off with a cap, money off, spend tiers; free delivery. |
| `Unit` | One unit of a line during pricing. An item offer can take it only once. |
| `ShippingPolicy`, `TaxCategory` | Delivery fee with a free-delivery threshold; tax rate per category. |
| `PricedCart`, `PricedLine`, `AppliedOffer` | The result: lines with subtotal, discount share, net and tax; the offers given; codes used and unused, with reasons; notices; whether checkout is allowed. |
| `Coupon`, `CouponBook` | A code with its offer and rules; use counts per code, per customer and per order, redeemed and released atomically. |
| `CheckoutService`, `CheckoutRequest`, `Order`, `PriceChangedException` | Turns the reviewed cart into an order: version and total check, claims, undo on failure, idempotency key. |
| `Catalog`, `Catalog.Shortage` | Products, prices and stock; takes an order's stock all or nothing. |
| `Customer`, `Product`, `Money` | A customer with a first-order claim and an order count; a product with a price, tax category and per-order limit; exact money in cents. |

## 6. Class Diagram

```mermaid
classDiagram
    direction LR
    class CartService {
        -Map~String,Customer~ customers
        -Map~String,String~ activeCartOf
        -Map~String,Deque~ badCodes
        +newGuestCart() Cart
        +cartOf(customerId) Cart
        +addItem(cartId, sku, qty, requestId) Cart
        +updateQuantity(cartId, expectedVersion, sku, qty) Cart
        +removeItem(cartId, sku) Cart
        +saveForLater(cartId, sku) Cart
        +moveToCart(cartId, sku) Cart
        +applyCoupon(cartId, code) Cart
        +removeCoupon(cartId, code) Cart
        +mergeGuestCart(guestCartId, customerId) MergeResult
        +price(cartId) PricedCart
        +purgeIdleCarts() int
        -change(cartId, Function) Cart
    }
    class Cart {
        <<record>>
        +String id
        +Owner owner
        +CartStatus status
        +long version
        +Map~String,CartLine~ lines
        +Map~String,CartLine~ savedForLater
        +List~String~ coupons
        +List~String~ recentRequests
        +String mergedInto
        +Instant updatedAt
        +edit() Draft
        +remembers(requestId) boolean
    }
    class Draft {
        +put(CartLine) Draft
        +remove(sku) Draft
        +save(CartLine) Draft
        +unsave(sku) Draft
        +addCoupon(code) Draft
        +remember(requestId, limit) Draft
        +status(CartStatus) Draft
        +commit(now) Cart
    }
    class CartLine {
        <<record>>
        +String sku
        +int quantity
        +Money priceSeen
    }
    class CartStatus {
        <<enumeration>>
        ACTIVE
        MERGED
        CHECKED_OUT
    }
    class CartStore {
        -ConcurrentHashMap~String,Cart~ carts
        -ReentrantReadWriteLock transactions
        +replace(expected, updated) boolean
        +replaceBoth(expectedA, updatedA, expectedB, updatedB) boolean
        +removeIf(Predicate) int
    }
    class PricingEngine {
        -List~Promotion~ automatic
        -ShippingPolicy shipping
        +price(cartId, version, items, codes, customer, now) PricedCart
        -combinations(usable) List
        -evaluate(items, coupons, withAutomatic) Evaluation
    }
    class Promotion {
        <<sealed interface>>
        +label() String
        +scope() Scope
    }
    class ItemPromotion {
        <<sealed interface>>
        +apply(List~Unit~ units) Money
    }
    class OrderPromotion {
        <<sealed interface>>
        +discountOn(Money itemsTotal) Money
    }
    class Unit {
        +isAvailable() boolean
        take(offer, unitDiscount)
    }
    class Coupon {
        <<record>>
        +String code
        +Promotion promotion
        +Instant validFrom
        +Instant validUntil
        +Money minimumSpend
        +int perCustomerLimit
        +int totalLimit
        +boolean firstOrderOnly
        +boolean exclusive
    }
    class CouponBook {
        +redeem(coupon, customerId, orderId) Optional~String~
        +release(coupon, orderId)
        +used(code) int
        +usedBy(code, customerId) int
    }
    class CheckoutService {
        -Map~String,Order~ orders
        -Map~String,Claim~ requests
        +checkout(CheckoutRequest) Order
    }
    class Catalog {
        +product(sku) Product
        +inStock(sku) int
        +take(Map units) Optional~Shortage~
        +giveBack(Map units)
    }
    class PricedCart {
        <<record>>
        +List~PricedLine~ lines
        +List~AppliedOffer~ offers
        +List~String~ appliedCoupons
        +Map~String,String~ rejectedCoupons
        +Money total
        +List~String~ notices
        +boolean canCheckOut
    }
    class Customer {
        -AtomicReference~String~ firstOrderId
        -AtomicInteger ordersPlaced
        +claimFirstOrder(orderId) boolean
        +releaseFirstOrder(orderId)
    }
    CartService --> CartStore
    CartService --> PricingEngine
    CartService --> Catalog
    CartService --> Customer
    CartStore o-- Cart
    Cart *-- CartLine
    Cart --> CartStatus
    Cart ..> Draft : edit()
    PricingEngine --> Promotion
    PricingEngine --> CouponBook
    PricingEngine ..> Unit
    PricingEngine ..> PricedCart
    Promotion <|-- ItemPromotion
    Promotion <|-- OrderPromotion
    CouponBook o-- Coupon
    Coupon --> Promotion
    CheckoutService --> CartService
    CheckoutService --> CartStore
    CheckoutService --> CouponBook
    CheckoutService --> Catalog
```

## 7. Sequence Diagram: Two Devices, a Retried Tap and a Stale Screen

```mermaid
sequenceDiagram
    autonumber
    participant P as Phone
    participant L as Laptop
    participant S as CartService
    participant DB as CartStore
    par Both add at the same moment
        L->>S: addItem(cart, TEA, 2, "tap-7")
        S->>DB: read cart (v10)
        S->>DB: replace(v10 -> v11 with tea)
        DB-->>S: swapped
        S-->>L: cart v11
    and
        P->>S: addItem(cart, MUG, 1, "tap-8")
        S->>DB: read cart (v10)
        S->>DB: replace(v10 -> v11 with the mug)
        DB-->>S: refused: the stored version is 11
        S->>DB: read again (v11) and apply the add again
        S->>DB: replace(v11 -> v12 with tea and the mug)
        DB-->>S: swapped
        S-->>P: cart v12
    end
    L->>S: addItem(cart, TEA, 2, "tap-7") (the app timed out and resends)
    S->>DB: read cart (v12): "tap-7" is remembered
    S-->>L: cart v12, unchanged
    P->>S: updateQuantity(cart, expectedVersion 10, NOVEL, 3)
    S-->>P: StaleCartException with the current cart (v12)
    Note over P: shows the cart as it is now, and the shopper decides again
    P->>S: updateQuantity(cart, expectedVersion 12, NOVEL, 3)
    S->>DB: replace(v12 -> v13)
    S-->>P: cart v13
```

## 8. Sequence Diagram: Signing In Merges the Guest Cart

```mermaid
sequenceDiagram
    autonumber
    participant A as App
    participant S as CartService
    participant C as Catalog
    participant DB as CartStore
    A->>S: mergeGuestCart(G7, U1) (at sign-in, possibly sent twice)
    S->>DB: read guest cart G7 (ACTIVE, v6)
    S->>S: cartOf(U1): account cart C2 (v4), created if missing
    loop each guest line
        S->>C: still sold? per-order limit? stock?
        S->>S: quantity = max(existing, min(existing + guest, limit, stock)), with a notice if cut
    end
    S->>S: carry over saved items and codes (up to 5 codes)
    S->>DB: replaceBoth(G7 v6 -> MERGED v7, C2 v4 -> v5)
    alt both versions still current
        DB-->>S: both swapped under the write lock
        S-->>A: cart C2 v5 and the notices
    else either cart changed meanwhile
        DB-->>S: refused, nothing written
        S->>S: read both again and redo (a repeated sign-in finds G7 MERGED and adds nothing)
    end
```

## 9. Sequence Diagram: Checkout

```mermaid
sequenceDiagram
    autonumber
    participant A as App
    participant K as CheckoutService
    participant S as CartService
    participant Cu as Customer
    participant B as CouponBook
    participant C as Catalog
    participant DB as CartStore
    A->>K: checkout(C2, version 9, total 192.26, key "k-1")
    K->>K: key seen before? Same request: wait for its order. Different request: refuse
    K->>S: read the cart and price it now
    alt version is not 9, problems remain, or the total is not 192.26
        K-->>A: StaleCartException, "Please review your cart: ..." or PriceChangedException with the new total
    end
    K->>Cu: claimFirstOrder(O1001)
    loop each code used in the price
        K->>B: redeem(code, U1, O1001)
        B-->>K: counted, or "LIMITED has run out"
    end
    K->>C: take(the units of every line)
    C-->>K: taken, or the product that is short (anything taken is given back)
    K->>DB: replace(C2 v9 -> CHECKED_OUT v10)
    alt any step refused
        K->>C: giveBack(units)
        K->>B: release(each counted code, O1001)
        K->>Cu: releaseFirstOrder(O1001)
        K-->>A: the refusal, with the current cart or total
    else every step done
        K->>Cu: orderPlaced()
        K-->>A: Order O1001 (lines with their discount shares and tax)
    end
```

## 10. State Machine Diagrams

### Cart

```mermaid
stateDiagram-v2
    [*] --> ACTIVE: newGuestCart / cartOf
    ACTIVE --> ACTIVE: add, change, remove, save, codes (version + 1)
    ACTIVE --> MERGED: guest cart at sign-in (replaceBoth)
    ACTIVE --> CHECKED_OUT: checkout (compare-and-set from the reviewed version)
    MERGED --> [*]: purged 30 days later
    CHECKED_OUT --> [*]: purged 30 days later
    ACTIVE --> [*]: guest cart idle for 30 days, purged
```

Only an `ACTIVE` cart changes (`CartStatus.canMoveTo`). An old tab editing a merged or checked-out cart is told why: "This cart was moved to your account when you signed in" or "This cart has been checked out".

### A coupon use during checkout

```mermaid
stateDiagram-v2
    [*] --> Usable: in the cart and valid when priced
    Usable --> Counted: redeem(code, customer, order) under the book's monitor
    Usable --> Refused: a limit was reached first ("has run out", "already used")
    Counted --> Kept: cart closed, order placed
    Counted --> Released: a later step failed (stock short, cart changed)
    Kept --> [*]
    Released --> [*]
    Refused --> [*]: checkout refused with the new total
```

Redeeming again for the same order changes nothing, and so does releasing an order that holds no use. This is what makes retries and undo safe.

## 11. Activity Diagram: Pricing a Cart

```mermaid
flowchart TD
    start([price cart]) --> lines[Each line: still sold? price changed? stock? per-order limit? Add notices]
    lines --> base[Price with automatic offers only: the best so far]
    base --> check[Each code: known? started? not ended? signed in? first order? per-customer and total limits? minimum spend?]
    check -->|problem| reason1[Unused, with the reason]
    check -->|usable| combos[Every allowed set: at most one code per kind, an exclusive code only alone]
    combos --> units[Next set: split the lines into units]
    units --> item[Item offers in order: automatic, then the item coupon. Each unit taken at most once]
    item --> order[Order offers on the running total: automatic, then the order coupon. Each split over the lines]
    order --> ship[Delivery: free from the threshold after discounts, or a delivery coupon]
    ship --> tax[Tax per line on its net amount]
    tax --> keep{Lower total than the best? On a tie, fewer codes?}
    keep -->|yes| record[Keep as the best]
    keep -->|no| more{More sets?}
    record --> more
    more -->|yes| units
    more -->|no| explain[Each usable code not chosen: cannot be combined with X, your other offers save more, or no extra saving]
    explain --> result([Priced cart: lines, offers, codes used and unused, notices, can check out?])
```

## 12. Offers, Coupons and Money in Detail

### Each unit gets at most one item offer

Pricing works on units, not lines: a line of 3 teas is 3 units. Item offers run in the merchant's order, and each offer can take only units that no earlier offer took. A unit taken twice throws, so a double discount is a bug that fails loudly, not a silent loss.

Example from the tests, with COFFEE 2 x 8.00 and TEA 2 x 4.00:

| Merchant's order | What happens | Discount | Total |
|---|---|---|---|
| "Buy 2 groceries, get 1 free", then "10% off groceries" | 3-for-2 sorts units dearest first (8, 8, 4, 4), and one full group makes its cheapest unit free (a 4.00 tea), taking all three. The last tea gets 10%: 0.40. | 4.40 | 25.58 |
| "10% off groceries", then 3-for-2 | 10% takes all four units (2.40). 3-for-2 finds no free units. | 2.40 | 27.68 |

Item coupons come after automatic item offers and get the units left. With "3 mugs for 25.00" and MUGS20 (20% off kitchen) on 4 mugs, the bundle takes 3 mugs (5.00 off) and the code discounts only the fourth (2.00 off).

### Order offers and the split over lines

Order offers apply after item offers, one after another, to the running items total: automatic ones first, then the order coupon. Each one is split over the lines in proportion to their net amounts, by the largest-remainder method. Each share is first rounded down to the cent. The cents left over go to the shares with the largest fractions, so the shares always add up to the discount.

FIVEOFF (5.00 off) on MUG 10.00, TEA 3 x 4.00 and BOOK 20.00:

| Line | Net before | Exact share of 5.00 | Share | Net | Tax |
|---|---|---|---|---|---|
| Mug (20%) | 10.00 | 1.1905 | 1.19 | 8.81 | 1.76 |
| Tea (5%) | 12.00 | 1.4286 | 1.43 (gets the leftover cent) | 10.57 | 0.53 |
| Book (0%) | 20.00 | 2.3810 | 2.38 | 17.62 | 0.00 |
| | 42.00 | | 5.00 | 37.00 | 2.29 |

Delivery is 5.00 because 37.00 is below 50.00, so the total is 37.00 + 5.00 + 2.29 = 44.29. The split matters for three reasons. Lines have different tax rates and are taxed on what was paid. A return refunds the line's net share, not the shelf price. And finance reports discounts per product.

### Choosing the codes

Every code has a kind: item, order or delivery. A mix may hold at most one code of each kind, and an exclusive code must stand alone; it also turns off the automatic offers. With at most 5 codes, there are at most 31 sets. Each is priced in full, because offers interact: a percentage applies after a spend tier, a cap limits it, and the free-delivery threshold is checked after discounts. The lowest total wins. On a tie, fewer codes win, so a once-per-customer code is kept for later.

| Cart | Codes | Chosen | Why the others were not used | Total |
|---|---|---|---|---|
| BOOK 3, MUG 1 (70.00) | SAVE10, FIVEOFF, FREESHIP | SAVE10 (7.00 off) | FIVEOFF: "Cannot be combined with SAVE10". FREESHIP: "Gives no extra saving on this cart" (delivery is already free) | 64.80 |
| MUG 3 (30.00) | SAVE10, FIVEOFF, FREESHIP | FIVEOFF and FREESHIP | SAVE10: "Cannot be combined with FIVEOFF" (it would save only 3.00) | 30.00 |
| MUG 3 | FIVEOFF, FREESHIP, HALF (exclusive) | HALF | Both others: "Cannot be combined with HALF" | 23.00 |
| TEA 2 with automatic "buy 1 get 1" | FREESHIP, HALF | FREESHIP | HALF: "Your other offers save more" | 4.20 |

Codes that cannot be used at all get their reason, checked in this order: "This code is not valid", "This code is not active yet", "This code has expired", "Sign in to use this code", "This code is only for your first order", "You have already used this code", "This code has run out", "Add 20.00 more to use this code (minimum 30.00)".

### Money

`Money` is a whole number of cents in a `long`. Rounding happens only where a percentage is taken (line percent, order percent, tax), half up. Splits use the largest remainder, so parts always add up to the whole. `Money.of("1.005")` is refused instead of being rounded quietly.

### Prices and stock that change while the cart waits

Each cart line keeps the price the shopper saw when adding (`priceSeen`). Pricing always uses today's price and says what changed: "Mug is now cheaper: 8.00 (was 10.00 when you added it)". Lines above the stock or the per-order limit block checkout until the shopper fixes them. Products no longer sold are left out, with a notice. A price change does not block checkout by itself; the total check at checkout protects the shopper.

## 13. Data Flow Diagram: Carts, Prices, Codes and Stock

```mermaid
flowchart LR
    shopper(["Shopper app"])
    merchant(["Merchant tools"])
    orders(["Order service: payment, delivery"])
    subgraph system ["Shopping Cart System"]
        P1(("1 Edit cart"))
        P2(("2 Price cart"))
        P3(("3 Merge at sign-in"))
        P4(("4 Check out"))
        P5(("5 Purge"))
    end
    D1[("D1 Carts: versioned values")]
    D2[("D2 Catalogue: products, prices, stock")]
    D3[("D3 Coupon book: codes, use counts")]
    D4[("D4 Customers: first order, orders placed")]
    D5[("D5 Orders and idempotency keys")]
    shopper -- "add, change, codes + request id" --> P1
    P1 -- "read version, compare-and-set" --> D1
    D2 -- "sold? limit? stock?" --> P1
    D3 -- "code exists, not ended" --> P1
    shopper -- "show my cart" --> P2
    D1 -- "lines, codes" --> P2
    D2 -- "today's prices, stock" --> P2
    D3 -- "rules, use counts" --> P2
    D4 -- "ordered before?" --> P2
    P2 -- "priced cart, notices, reasons" --> shopper
    shopper -- "sign in" --> P3
    P3 -- "both carts in one write" --> D1
    shopper -- "checkout: version, total, key" --> P4
    P4 -- "claim first order" --> D4
    P4 -- "count uses" --> D3
    P4 -- "take stock" --> D2
    P4 -- "close cart" --> D1
    P4 -- "order" --> D5
    D5 -- "order with line shares" --> orders
    merchant -- "prices, stock, products" --> D2
    merchant -- "codes and rules" --> D3
    P5 -- "delete idle and closed carts" --> D1
```

## 14. Design Patterns, Principles and Best Practices

### Design patterns

| Pattern | Where | Why it fits here |
|---|---|---|
| **Facade** | `CartService`, `CheckoutService` | Apps see a small API; the store, pricing engine, catalogue and coupon book stay hidden. |
| **Immutable value with optimistic concurrency** | `Cart` record with a `version`; `CartStore.replace` | A writer builds the next version on the side and swaps it in only if nobody wrote meanwhile. Readers never see half a change, and no lock is held while the change is checked. |
| **Builder** | `Cart.Draft`, `Coupon.Builder` | A change touches several fields (lines, saved items, request ids, version) and commits once. Coupons have many optional rules. |
| **Strategy** | `Promotion` implementations, `ShippingPolicy`, `TaxCategory` | New offer types plug into the pipeline without changing it. |
| **Sealed hierarchy** | `Promotion` permits `ItemPromotion`, `OrderPromotion`, `FreeShipping` | Each kind has its stage in the pipeline, and the compiler knows every kind. |
| **Pipeline** | Item offers, then order offers, then delivery, then tax | Each stage works on what the previous one left: units not yet taken, the running total. The order of the stages is the policy. |
| **Specification (eligibility rules)** | `PricingEngine.problem`, `whyNotChosen` | Every rule gives a reason the shopper can read, in a fixed order. |
| **Saga with compensation (in one process)** | `CheckoutService.placeOrder` | Claim the first order, count coupon uses, take stock, close the cart. If any step fails, the earlier ones are undone. |
| **Idempotent receiver** | Request ids inside the cart; a `CompletableFuture` per checkout key; `CouponBook.redeem` per order | Retries return the first result and are never applied twice. |
| **Unit of work over two records** | `CartStore.replaceBoth` | The merge changes two carts or neither. |
| **Value objects** | `Money`, `CartLine`, `PricedLine`, `AppliedOffer`, `PricedCart`, `Order` | Immutable, safe to share across threads, easy to assert on. |

### Principles

| Principle | How it shows up | Why |
|---|---|---|
| **Single responsibility** | The cart holds state; the store swaps versions; the engine prices; the book counts coupon uses; the catalogue holds stock; the services coordinate. | Each part is tested alone (15 component tests) and together (27 service tests). |
| **Open/closed** | A new offer implements `ItemPromotion` or `OrderPromotion`; a new coupon rule is a builder option and one check. | Promotions change every week; the engine should not. |
| **Dependency inversion** | Clock, catalogue, coupon book and store are injected. | Expiry, the guessing window and races are deterministic in tests. |
| **Make illegal states unrepresentable** | Only an active cart changes; a unit cannot be taken twice; promotions are sealed; money has no fractions of a cent. | Mistakes fail fast where they happen. |
| **Separate deciding from doing** | Pricing reads the cart, catalogue and coupon book at one moment and changes nothing. Checkout prices again, then makes its changes. | Prices can be shown, cached and compared freely; effects happen once. |
| **Fail safe for the shopper** | A total the shopper did not review is never charged; a code is used only when it helps; every cut quantity and unused code is explained. | "The price I saw is the price I pay." |
| **Least astonishment** | Ties go to fewer codes; the merchant's order of offers is applied as written; every refusal says what to do. | Shoppers and merchants can predict the result. |

### Best practices

| Practice | Where | Why |
|---|---|---|
| Money in exact cents, half-up rounding, largest-remainder splits | `Money` | Lines add up to the total; tax and refunds are right to the cent. |
| Request ids written with the change, in the same swap | `Cart.recentRequests`, `Draft.remember` | The change and the dedup record can never disagree. |
| Bounded optimistic retries | `CartService.change` (1,000 attempts) | A storm of writes ends with "Your cart is busy; please try again" instead of spinning forever. |
| Normalised codes | `Coupon.normalise` | " save10 " and "SAVE10" are the same code. |
| Rate limit on unknown codes | `requireNotGuessing` | Guessing is slowed; a real code works again after the hour. |
| The client sends what it showed: version and total | `CheckoutRequest` | The server can prove the shopper saw this exact cart and price. |
| Reasons written for people | Every refusal and notice | The app shows them as they are. |
| Deterministic, adversarial tests | `MutableClock`, virtual threads started together by a latch, a seeded random stress test | Races and retries are shown, not assumed. |

## 15. Concurrency and Thread Safety

| Shared state | Protection | Guarantee (and test) |
|---|---|---|
| A cart | Immutable value; `computeIfPresent` swap from the version read, under the store's read lock | 50 adds from several devices at once: all 50 kept, version 51 (`addsFromSeveralDevicesAtOnceAreAllKept`). |
| A repeated add | Request ids inside the cart, written in the same swap | 10 copies of one tap at once: quantity 1, version 2 (`aRetriedAddIsCountedOnce`). |
| A quantity chosen on an old screen | Version check, then swap | Refused with the current cart (`settingAQuantityNeedsTheVersionTheShopperSaw`). |
| Guest and account carts in a merge | `replaceBoth` checks both versions under the store's write lock | 10 sign-ins at once: merged once, into one account cart (`aRetriedOrSimultaneousSignInMergesOnce`). |
| One active cart per customer | `activeCartOf.putIfAbsent`, then `replace(old, new)` after checkout; a request that loses deletes its unused cart | The same 10 sign-ins all get the same account cart. |
| Coupon use counts | The `CouponBook` monitor; redeem and release are idempotent per order | 30 shoppers, a code with 10 uses: exactly 10 (`aCouponWithLimitedUsesIsNeverOverRedeemed`, `couponUsesNeverExceedTheirLimit`). |
| Stock | One atomic `compute` per product; all or nothing, with give-back | 10 shoppers, 1 phone: one order (`theLastUnitIsSoldOnlyOnce`); 50 takes of the last 10 mugs: exactly 10 (`stockIsNeverOversold`). |
| First order | `AtomicReference` compare-and-set from null to the order id | Claimed once, released only by its own order (`customersClaimTheirFirstOrderOnce`). |
| Checkout keys | `putIfAbsent` of a claim holding a `CompletableFuture` | 10 retries at once: one order, one coupon use (`retriedCheckoutsPlaceOneOrder`). |
| Checkout racing an edit | Checkout closes the cart by compare-and-set from the version it priced | Either exactly the reviewed cart is ordered and the edit is refused, or checkout is refused; never a mix (`checkoutRacingAnEditNeverOrdersUnreviewedItems`). |
| Unknown-code counters | A monitor on each cart's deque | Counting and expiry never interleave. |

**Why a read-write lock in the store.** Single-cart swaps take the read lock, so they run in parallel (the map itself is concurrent). Only `replaceBoth` takes the write lock, so the two carts cannot change between its check and its write. In a database this is one transaction over two rows, with a version condition on each: `UPDATE carts ... WHERE id = ? AND version = ?` twice, or DynamoDB `TransactWriteItems` with two condition checks.

**Lock order.** No lock is held while calling another component, except the store's lock, which is held only around map operations. The coupon book's monitor, the customer's atomics and the catalogue's per-product `compute` call nothing else. There is no cycle, so there is no deadlock.

**What the stress test checks.** Eight threads do 200 random steps each: adds (some resent), removals, saves and moves, codes, quantity changes from the version just read, and pricing. Afterwards:
- the pen quantity equals the number of distinct pen taps, so resent taps were ignored;
- the limits hold;
- codes are unique and at most 5;
- no product is both in the cart and saved;
- the priced cart adds up.

## 16. Edge Cases and Cross-Questions

| # | Interviewer asks | Answer | Test |
|---|---|---|---|
| 1 | The same product added again? | One line; the quantities add up, the price seen is updated, and every change makes a new version. | `addingItemsRemembersThePriceAndMakesANewVersion` |
| 2 | Add 0 units, more than the per-order limit, more than the stock, a discontinued or unknown product, or a 51st product? | Refused with a reason; the cart is unchanged. | `addingChecksLimitsStockAndWhetherTheProductIsSold`, `catalogAndProducts` |
| 3 | The app sends one add 10 times at once? | Added once. | `aRetriedAddIsCountedOnce` |
| 4 | Phone and laptop add at the same moment? | Both kept: the loser applies its add again on the new version. | `addsFromSeveralDevicesAtOnceAreAllKept` |
| 5 | A quantity set on an out-of-date screen? | Refused with the current cart. | `settingAQuantityNeedsTheVersionTheShopperSaw` |
| 6 | Remove the same product or code twice? | The second request changes nothing. | `removingIsIdempotent` |
| 7 | Saved for later, then the price changed or stock ran low? | Out of the total while saved; moving it back checks stock and takes today's price. | `savedForLaterItemsLeaveTheTotalAndComeBackCheckedAgain` |
| 8 | Price changed, stock fell, product discontinued since it was added? | Today's price with a notice; low stock blocks checkout; discontinued lines are left out. | `pricesShowWhatChangedSinceItemsWereAdded` |
| 9 | Two offers on the same unit? | Never; the merchant's order decides which one. | `automaticOffersNeverDiscountAUnitTwice` |
| 10 | Which unit is free in "buy 2, get 1 free"? | The cheapest of each group of three, units sorted dearest first; leftover units can take another offer. | `buyTwoGetOneFreeMakesTheCheapestOfEachGroupFree` |
| 11 | A bundle with a product missing, or two complete sets? | Only complete sets get the discount, shared by the set's units in proportion to price. | `bundlesNeedEveryProductOfTheSet` |
| 12 | Is a category percentage rounded per unit or per line? Can it leak into another category? | Once per line, then spread over the units; other categories are untouched. | `categoryPercentOffRoundsOncePerLine` |
| 13 | An order discount bigger than the order? Several spend tiers? A cap? | Never more than the items; the highest tier reached; the cap holds. | `orderOfferRules` |
| 14 | A code that has expired, has not started, needs more spend, or needs sign-in? | Each gets its reason; the code starts working once the cart qualifies. | `couponsAreCheckedForDatesSpendAndSignIn` |
| 15 | First order only, once per customer, run out? | Checked per customer when pricing and again at checkout. | `couponEligibilityDependsOnTheCustomer` |
| 16 | Several codes: which ones apply? | The cheapest allowed mix, with reasons for the rest. | `theBestAllowedCombinationOfCouponsIsChosen` |
| 17 | An exclusive code? | Alone, without automatic offers, and only if it is cheaper. | `anExclusiveCouponStandsAloneAndOnlyWhenItSavesMore` |
| 18 | A percentage code on a big cart? | Stops at its cap. | `percentCodesStopAtTheirCap` |
| 19 | An item code and an automatic bundle on the same product? | The code gets only the units the bundle did not take. | `itemCodesOnlyDiscountUnitsNoAutomaticOfferTook` |
| 20 | Do the lines add up after rounding? An amount like 1.005? | Yes: largest-remainder split, tax per line on the net; more than two decimals are refused. | `orderOffersAreSharedOverLinesAndTaxedPerLine`, `allocationAddsUpExactly`, `moneyIsExactAndRoundsHalfUp`, `checkoutTurnsTheReviewedCartIntoAnOrder` |
| 21 | A guest signs in with a full cart: duplicates, limits, discontinued products, codes? | Quantities add up within limits; notices for cuts; codes carried over without duplicates. | `signingInMergesTheGuestCartWithinLimits` |
| 22 | Sign-in sent twice or from two tabs; the same guest cart merged into another account? | Merged once; nothing is added to the second account. | `aRetriedOrSimultaneousSignInMergesOnce` |
| 23 | Checkout as a guest, with an empty cart, after a change on another device, with stock short, or after a price change? | Each refused, saying what to review. | `checkoutRefusesWhatTheShopperDidNotReview` |
| 24 | The pay button pressed twice? | One order; the same key with a different request is refused. | `retriedCheckoutsPlaceOneOrder` |
| 25 | Checkout and an edit at the same moment? | Exactly the reviewed cart, or a refusal; never a mix. Stock taken by the loser is given back. | `checkoutRacingAnEditNeverOrdersUnreviewedItems` |
| 26 | The last unit, many buyers? | One order; the others are told it sold out; stock never goes negative; partial takes are given back. | `theLastUnitIsSoldOnlyOnce`, `stockIsTakenAllOrNothing`, `stockIsNeverOversold` |
| 27 | 30 shoppers, a code with 10 uses? | Exactly 10 get it; the others see the new total and can confirm it. | `aCouponWithLimitedUsesIsNeverOverRedeemed` |
| 28 | Abandoned carts? | Guest carts and closed carts are purged after 30 idle days; account carts and orders stay. | `idleCartsArePurged` |
| 29 | Someone guesses codes? | After 5 unknown codes in an hour, the cart must wait. | `tooManyUnknownCodesSlowDownGuessing` |
| 30 | An old tab edits a merged or checked-out cart? | Refused with a clear reason. | `closedCartsCannotBeChanged` |
| 31 | Can a write from an old version overwrite a newer cart, or a closed cart reopen? | No: the store swaps only from the version read (of 50 writers from one version, one wins), old values never change, and only an active cart moves. | `theStoreSwapsOnlyFromTheVersionThatWasRead`, `cartsAreImmutableValuesWithVersions`, `cartStatusMovesOnlyFromActive` |
| 32 | Everything at once? | The cart stays consistent. | `randomConcurrentShoppingKeepsTheCartConsistent` |

## 17. Scaling to Production

- **Cart storage.**
  - Use a key-value store keyed by cart id: DynamoDB, Cassandra with lightweight transactions, or a SQL row with a JSON column. The whole cart is one item: lines, saved items, codes and request ids, plus a version attribute for conditional writes.
  - Serve cart reads from a cache keyed by cart id and version. The cart badge is read on every page.
  - Give guest carts a TTL attribute, so expiry needs no sweep.
- **Merge.** Use a two-item transaction (DynamoDB `TransactWriteItems`, or one SQL transaction). Store the customer's active-cart pointer as its own item, written with a conditional put.
- **Pricing.** A stateless service that reads products and promotions from caches refreshed on change. Results can be cached by (cart id, cart version, catalogue version, promotions version). A stale cache is safe because checkout prices again and compares totals.
- **Coupon counters.** A conditional update: `UPDATE coupons SET used = used + 1 WHERE code = ? AND used < total_limit`. Per-customer use goes in a table keyed by (code, customer). Viral codes need sharded counters, or blocks of uses handed out to servers.
- **Stock.** A conditional decrement, `UPDATE stock SET on_hand = on_hand - ? WHERE sku = ? AND on_hand >= ?`. Better, an inventory service that reserves at checkout with a TTL until payment, then commits or releases (the e-commerce module).
- **Checkout across services.** An orchestrated saga with an outbox. The idempotency key is stored with the order under a unique constraint.
- **Flash sales.** The hot spots are a few stock and coupon counters. Use a virtual waiting room, per-SKU queues, and counters loaded into Redis and decremented atomically with Lua.
- **Security.**
  - Cart ids are random and unguessable; ids here are short only for readability.
  - The guest cart id lives in a signed, HttpOnly cookie.
  - Account carts are reachable only through the signed-in session.
  - Rate limits apply per IP and per account as well as per cart.
- **Observability.** Count refusals by reason. A jump in "Prices or offers changed" after a deploy points at a pricing bug; a jump in "This code has run out" means a code went viral.

## 18. Design Decisions and Trade-offs

No design is best in every setting. Each row records what this solution chose, what else was considered, why the choice fits these requirements, and what it costs or when the alternative wins.

### Carts and concurrency

| Decision | Chosen | Alternatives | Why | Cost / when the alternative wins |
|---|---|---|---|---|
| Concurrency control | Immutable cart with a version, compare-and-set | A lock per cart; last writer wins; a CRDT cart (an add-wins set) | No lock is held while a change is checked; the same scheme works on any store with conditional writes | Busy carts retry (rare: one shopper per cart). A CRDT wins for offline-first apps or carts written in several regions at once, the cart of the Dynamo paper, where availability matters more than exactness |
| Which edits retry on the server | Add, remove, save, move and code changes are applied again to the latest cart; a quantity needs the version seen | Every edit needs the version; every edit retries | "One more mug" means the same whatever else changed. A quantity was chosen looking at a screen, so applying it to a different cart could be wrong | The app must handle `StaleCartException` for quantity changes |
| Duplicate adds | The last 100 request ids, inside the cart | A separate idempotency table with a TTL; no dedup | Written in the same swap as the change, so they can never disagree; no second store | An add resent after 100 newer adds would apply again. A table keeps more history but needs a second write kept consistent with the first |
| Merge | Both carts in one atomic write; quantities add up within limits; the guest's price seen is kept | Keep only the account cart; keep only the guest cart; ask the shopper | The guest just chose these items, and adding up loses nothing. A repeated sign-in finds the guest cart `MERGED` | Adding up can surprise (2 phones plus 1 phone, capped at 2), so every cut gets a notice. Some shops ask instead |
| Stock in the cart | Checked when adding and pricing, taken at checkout | Reserve when adding, with a TTL | Most carts are abandoned; reserving at add lets idle carts hide stock from buyers | The last unit can go to someone else while it sits in your cart. Shops with tiny stock (tickets, limited drops) hold it at add or at checkout start with a short TTL, as the movie-ticket module holds seats |
| Cart lifetime | Guest carts 30 idle days; account carts never expire | One rule for all; shorter | Customers expect their cart to follow them across devices and weeks | Storage grows with accounts; a TTL index makes deletion cheap |

### Pricing and coupons

| Decision | Chosen | Alternatives | Why | Cost / when the alternative wins |
|---|---|---|---|---|
| Item offer stacking | Each unit gets at most one item offer, in the merchant's order | The best offer per unit (an optimiser); every offer stacks | Predictable, easy to explain, never discounts a unit twice | Not always the cheapest for the shopper: the merchant's order can leave a better offer unused. An assignment optimiser finds the best price but is hard to explain and slower |
| Order offers | One after another, on the running total; split by largest remainder | Each on the original total; no split | The split makes tax and refunds right; the running total never discounts more than is left | The order matters (a percentage after money off gives a different result), and the merchant decides it |
| Coupon combination | Price every allowed set (at most 31 for 5 codes) | Greedy, biggest saving first; apply in the order entered | Offers interact (caps, spend tiers, the free-delivery threshold after discounts), so only a full evaluation surely finds the cheapest | Up to 31 evaluations per pricing; the work doubles with each extra code. Shops cap the codes (here 5) or prune by kind |
| Stacking rules | One code per kind; an exclusive code alone, without automatic offers | Stacking groups and priorities set by the merchant; anything stacks | Simple rules shoppers understand, covering the common cases | Less flexible than the stacking groups of big promotion engines |
| Minimum spend | Measured after automatic item offers, before coupons | Before any offer; after every offer | Matches the items total the shopper sees, and does not depend on which other codes win, so reasons stay stable | An item code chosen in the same mix can bring the items below another code's minimum without that code dropping out |
| Tie between mixes | Fewer codes | The first found; more codes | Keeps once-per-customer codes for later | None worth noting |
| Checking codes when added | Only "exists" and "not ended" | The full check when added | The cart changes (items, sign-in), so the full check runs at every pricing | A code can sit in the cart unused; its reason says why |

### Checkout and money

| Decision | Chosen | Alternatives | Why | Cost / when the alternative wins |
|---|---|---|---|---|
| What the shopper confirms | The cart version and the total | Only the cart id | Proves they saw this exact cart and price; any change is refused with the new state | One more round trip when something changed |
| Scarce things at checkout | Claim the first order, count coupon uses, take stock, close the cart; undo on failure | A global lock; two-phase commit | Each claim is atomic on its own and undone on failure; no long lock | Intermediate states are visible for a moment: a rival can be refused for a coupon use or stock that is released just after |
| Taking stock | One atomic step per product, giving back on a shortage | A lock over all of the order's products (taken in sorted order); a database transaction | No lock spans products, so there is no deadlock | A rival can be refused for units given back a moment later. A transaction gives exact all-or-nothing visibility |
| Money | Cents in a `long`, half-up rounding | `BigDecimal` everywhere; banker's rounding; `double` | Exact, fast and simple; half up is what shoppers expect on receipts | Several currencies need a currency field and per-currency minor units; some tax rules round differently |
| Tax | Per line, on the net | On the order total | Lines have different rates, and refunds need each line's tax | Some countries tax per invoice; delivery tax is ignored here |

## 19. Interview Q&A

Follow-up questions an interviewer typically asks once the design is on the board. Try answering before reading the answer.

### Carts and concurrency

#### Q1. Why is a cart an immutable value with a version, rather than an object with a lock?

A cart is read far more often than it is written, and a write must first check the catalogue and the limits. With an immutable value, readers get a consistent snapshot without locking. A writer builds the next version on the side and swaps it in only if the stored version is still the one it read (`CartStore.replace`), so nothing is locked while the checks run. The same scheme maps directly onto real stores: `UPDATE carts SET body = ?, version = version + 1 WHERE id = ? AND version = ?`, a DynamoDB condition expression, or Redis `WATCH`/`MULTI`. A lock per cart works inside one JVM but not across many app servers. A database row lock would be held while the shopper thinks.

#### Q2. Two devices change the same cart at once. What happens?

Both read version 10, and the first swap wins and makes version 11. The second swap fails because the stored version is no longer 10. `CartService.change` then reads version 11 and applies its change again. An add is stored as a function ("one more mug"), not a value, so re-applying it is safe. It then swaps 11 to 12, and both changes are kept. The test sends 50 adds at once and gets quantity 50 at version 51. The retries are bounded (1,000 attempts): a pathological storm gets "Your cart is busy; please try again" instead of spinning forever.

#### Q3. Why does setting a quantity need the version the shopper saw, when adding does not?

An add means the same thing whatever else changed: one more mug. A quantity is an absolute value chosen while looking at a screen: "3 novels, given what I see". If another device changed the cart meanwhile, that choice may no longer make sense; the other device may already have set 3, or removed the line. So `updateQuantity` takes the version the screen showed. If the stored version differs, nothing changes, and `StaleCartException` carries the current cart for the app to show. This is the usual split: operations that commute are retried on the server, and the rest use an optimistic check with the client's version, like an HTTP `If-Match` with an ETag.

#### Q4. How do you stop a resent "add to cart" from adding twice?

Each tap carries a request id made by the app. The cart keeps its last 100 request ids, and an add writes its id in the same swap as the change. A resent tap finds its id and gets the cart back unchanged. Because the id and the change are one atomic write, the change can never be saved without the id. A separate idempotency table would need a transaction or an outbox to promise that. Ten copies of one tap sent at once add one unit. The limit: an id older than the last 100 is forgotten, but apps resend within seconds, so 100 is plenty.

#### Q5. How does the guest cart merge into the account cart, and what if sign-in is retried?

At sign-in the app calls `mergeGuestCart(guest, customer)`. The service reads both carts and folds the guest lines into the account cart:
- quantities add up, capped by the per-order limit and stock, but never below what the account cart already had;
- discontinued products are left out;
- saved items and codes carry over, up to 5 codes.

It also builds the guest cart's `MERGED` version. Both are written with `replaceBoth`, which checks both versions and writes both under the store's write lock, so either both change or neither does. If either cart changed in between, it reads them again and retries. A second sign-in (a retry, or a second tab) finds the guest cart `MERGED` and adds nothing; merging the same guest cart into another account adds nothing either. Every cut gets a notice, such as "Phone: 2 in your cart (at most 2 per order)".

#### Q6. How would you store carts in production?

As one item per cart in a key-value store: lines, saved items, codes and request ids together, plus a version for conditional writes. DynamoDB, Cassandra with lightweight transactions, or a SQL row with a JSON column all work. Carts are small (at most 50 lines), so one item avoids joins and makes the swap one conditional write. Reads are served from a cache keyed by cart id and version. Guest carts carry a TTL so they expire for free. The merge uses a two-item transaction. The customer's active-cart pointer is its own item, written with a conditional put.

### Pricing

#### Q7. How do you stop two offers from discounting the same unit?

Pricing works on units, not lines: 3 teas are 3 units. Item offers run in the merchant's order, and each can take only units nobody took; `Unit.take` throws if the unit is already taken. With "3 for 2 on groceries" first and "10% off groceries" second, the 3-for-2 takes three units and the 10% gets only the fourth. Put the 10% first and it takes every unit, leaving the 3-for-2 nothing. The order is the merchant's decision; the engine guarantees there is no double discount. Item coupons run after the automatic offers, on the units left.

#### Q8. How is an order discount split over the lines, and why bother?

An order offer is worked out on the items total after item offers, then split over the lines in proportion to their net amounts, by the largest-remainder method. Each share is rounded down to the cent, and the leftover cents go to the largest fractions. FIVEOFF on lines of 10.00, 12.00 and 20.00 gives 1.19, 1.43 and 2.38: exactly 5.00. It matters for three reasons:
- lines can have different tax rates and must be taxed on what was paid;
- a return refunds the line's net, not its shelf price;
- finance can report discounts per product.

#### Q9. Why compute tax per line, after discounts?

Most VAT and sales-tax rules tax what the customer actually pays. A 5.00 order discount spread over a mug (20%) and a book (0%) lowers the mug's taxable amount only by the mug's share. Taxing the order total at one rate is wrong whenever the rates differ. Rounding per line, half up, matches what receipts show. Some countries round per invoice instead; that would be a setting.

#### Q10. How do you handle rounding so the receipt adds up?

Money is a whole number of cents. Rounding happens only where a percentage is taken (line percent, order percent, tax), half up. Splits use the largest remainder, so the parts always add up to the whole. Totals are sums of rounded line amounts, so the receipt adds up line by line. `Money.of("1.005")` is refused rather than rounded quietly. Doubles are never used: 0.1 + 0.2 is not 0.3 in binary floating point.

### Coupons

#### Q11. Which coupons apply when a shopper enters several?

First, each code is checked on its own: dates, sign-in, first order, per-customer and total limits, minimum spend. Then every allowed set of the usable codes is priced in full. A set may hold at most one code of each kind (item, order, delivery), and an exclusive code only alone; an exclusive code also turns off the automatic offers. The lowest total wins. On a tie, the set with fewer codes wins, so a once-per-customer code is kept for later. On a 70.00 cart, SAVE10 (7.00) beats FIVEOFF (5.00). On a 30.00 cart, FIVEOFF plus FREESHIP beats SAVE10 (3.00).

#### Q12. Why try every combination instead of choosing greedily?

Offers interact:
- a percentage applies after a spend tier;
- a big discount can drop the order below the free-delivery threshold and add a fee;
- a cap limits a percentage code;
- an exclusive code removes the automatic offers.

A greedy rule such as "largest saving first" misses these. With at most 5 codes there are at most 31 sets, each priced in microseconds, so a full search is cheap and exact. If many more codes were allowed, you would prune: keep the best code of each kind, then combine. Or cap the codes, as most shops do.

#### Q13. How do you tell the shopper why a code did not apply?

Every code in the cart ends up either in `appliedCoupons` or in `rejectedCoupons` with a reason. Codes that cannot be used get their eligibility reason, such as "This code has expired", "Add 20.00 more to use this code (minimum 30.00)" or "Sign in to use this code". Valid codes that lost get one of three:
- "Cannot be combined with SAVE10": the chosen mix has a code of the same kind, or an exclusive one;
- "Your other offers save more": an exclusive code that lost;
- "Gives no extra saving on this cart": for example, free delivery when delivery is already free.

Shoppers stop contacting support when they can see why.

#### Q14. When is a coupon checked: when it is added, or when the cart is priced?

Both, in different ways. When it is added, only "does it exist and has it ended" is checked, so a typo fails at once. Everything else is checked every time the cart is priced, because the cart changes: a guest signs in, items are removed below the minimum, a limited code runs out. A code can sit in the cart unused, with its reason, and start working once the cart qualifies. Checkout prices once more and counts the use atomically.

#### Q15. How do you stop a coupon with 10 uses from being used 11 times?

Pricing only reads the counters, so 30 shoppers can all see the code as available. The decision happens at checkout. `CouponBook.redeem` checks and increments the counts under one monitor, per order, idempotently. The 11th redeem gets "LIMITED has run out". Checkout then releases everything it claimed and answers with `PriceChangedException`, carrying the new total (29.00 instead of 24.20). The shopper confirms it and checks out. The test runs 30 checkouts at once and exactly 10 get the code. In production this becomes a conditional update (`... SET used = used + 1 WHERE code = ? AND used < total_limit`) or an atomic decrement in Redis. Viral codes get sharded counters, or blocks of uses handed out to servers.

#### Q16. How do you enforce "first order only" when two checkouts race?

Pricing reads `customer.hasOrdered()`, which leaves a gap. Two checkouts could both see "no order yet". So could a checkout and a new cart priced while the first order is still being placed. Checkout closes the gap with `claimFirstOrder(orderId)`, a compare-and-set from null to the order id, so only one order can be the first. A first-order code on a checkout that did not win the claim is refused with the new total. If the winning checkout fails later, the claim is released. `hasOrdered()` is already true while a claim is held, so new pricing stops offering the code at once.

#### Q17. How do you stop people from guessing codes?

Unknown codes are counted per cart over a sliding hour. After 5, every code attempt on that cart is refused with "Too many invalid codes; please try again later" until the window passes; other carts are unaffected. Attackers can make new guest carts, so production also limits per account, per IP and per device at the edge. It also uses long random codes for valuable offers, and binds single-use codes to an account.

### Checkout

#### Q18. The price changed between the cart page and the pay button. What happens?

The app sends the cart version and the total the shopper saw, and checkout prices the cart again. If the total differs, checkout refuses with `PriceChangedException` and the new priced cart, and the app asks the shopper to confirm the new total. The cause can be a price change, a code that ended at midnight or a code that ran out. The shopper is never charged a total they did not see. If the cart itself changed, for example on another device, the version check refuses with `StaleCartException` and the current cart.

#### Q19. How do you make checkout safe to retry?

The app sends an idempotency key with each checkout attempt. The first request stores a claim holding a `CompletableFuture`. A retry with the same key and the same request waits for that future and gets the same order. The same key with a different request is refused. A refused attempt is not remembered, so the shopper can fix the cart and try again. Even without the key, a second checkout of the same cart fails: the cart was closed by compare-and-set and the version moved on. Coupon redemption is also idempotent per order id.

#### Q20. Checkout fails halfway. How do you undo what was done?

Checkout is a small saga: claim the first order, count each coupon use, take stock, close the cart. Each step is atomic on its own. If a step fails, the finished ones are undone: stock is given back, coupon uses are released, the first-order claim is released. A failed checkout leaves nothing behind. The tests check coupon counts and stock after refused checkouts, including a checkout that loses to an edit after it has already taken stock. Across services this becomes an orchestrated saga with an outbox, and the order service then reserves the payment.

#### Q21. Two shoppers buy the last unit. Who gets it?

Both carts can hold the phone, because adding reserves nothing. At checkout, each calls `Catalog.take`. It takes each product in one atomic step, and only if enough is on hand. One shopper wins. The other gets "Please review your cart: Phone is out of stock", and any products already taken for that order are given back. The test runs 10 buyers for 1 phone: one order, stock 0, and the tea taken by the losers is returned. In production: `UPDATE stock SET on_hand = on_hand - ? WHERE sku = ? AND on_hand >= ?`, or a reservation in the inventory service.

#### Q22. Why not reserve stock when the item is added to the cart?

Most carts are abandoned, often around 70% in retail, and carts live for weeks. Reserving at add would hide stock from people ready to buy and invite hoarding bots. So the cart shows stock as advice, and checkout takes it. Where stock is tiny and demand spikes, such as concert tickets or limited drops, hold stock at add or at checkout start, with a short TTL and a visible countdown. The movie-ticket module does this with seat holds.

### Scale and extensions

#### Q23. How does this scale to millions of carts and a flash sale?

Carts shard by cart id. The only write that spans two carts is the merge, and both carts belong to one shopper. Pricing is stateless and reads cached products and promotions. In a flash sale, the hot spots are a few stock and coupon counters. The usual remedies:
- shard the counters, or hand out blocks of units to servers;
- queue checkouts per hot product;
- put a waiting room in front;
- serve cart reads from a cache.

Price and promotion changes publish events that invalidate cached prices. The version and total check at checkout makes a stale cache harmless.

#### Q24. How would you add several currencies, or gift cards?

`Money` gets a currency and a per-currency minor unit: the yen has none and some currencies have three. Prices are set per currency, never converted while pricing, and offers are defined in the cart's currency. Gift cards are a way to pay, not a discount. They apply after tax, so unlike coupons they do not lower the taxable amount. They need their own balance ledger with holds and idempotent captures.

#### Q25. How would a returns flow use the line shares?

The order stores each line's subtotal, discount share, net and tax. Returning one of three teas refunds a third of the tea line's net plus its tax, not the shelf price. A return can break an offer, for example 3 for 2 with one returned. You can then refund the net share (simple, and supported by this design), or price the remaining items again and claw back the lost discount (exact, but harsher). Either way, the stored shares make the refund computable.

## 20. Complexity

| Operation | Time |
|---|---|
| Add, remove, save, move, codes | O(L) to copy the cart (L ≤ 50 lines) per attempt; extra attempts happen only when one cart is contended |
| Pricing | O(U log U) per evaluation (U = units, sorted by item offers), times up to 2^k − 1 evaluations for k ≤ 5 usable codes (31) |
| Merge | O(guest lines + account lines) per attempt |
| Checkout | One pricing, O(k) coupon redeems, O(L) stock takes, one swap |
| Purge | O(carts) scan here; O(1) per cart with a TTL in production |
| Memory | O(carts × L + 100 request ids per cart + orders + idempotency keys) |

## 21. Interview Plan (60-90 min)

| Minutes | Focus |
|---|---|
| 0-8 | Clarify: guests and accounts, offers and coupon rules, stacking, stock, several devices, retries. |
| 8-18 | Entities and class diagram; cart state machine. |
| 18-35 | Pricing pipeline: units, item offers in order, order offers and the split, delivery, tax; money and rounding. |
| 35-48 | Coupons: eligibility reasons, one per kind, exclusive codes, choosing the best mix. |
| 48-60 | Concurrency: versioned carts and compare-and-set, server retries versus stale versions, request ids, the merge in one write. |
| 60-75 | Checkout: version and total confirmed, claims and undo, coupon limits, the last unit, idempotency keys. |
| 75-90 | Scaling: storage with conditional writes, cached prices, hot counters in flash sales, reservations, returns. |

## 22. Project Structure and How to Run

```
shopping-cart-system/
├── src/main/java/com/lld/shoppingcart/
│   ├── ShoppingCartDemo.java, CartException.java
│   ├── cart/       CartService, Cart (with Draft), CartLine, CartStatus, Owner, CartStore, CartSettings,
│   │               MergeResult, StaleCartException
│   ├── pricing/    PricingEngine, Promotion, ItemPromotion, OrderPromotion, FreeShipping, CategoryPercentOff,
│   │               BuyXGetYFree, BundleAmountOff, OrderPercentOff, OrderAmountOff, SpendThresholdOff, Unit,
│   │               ShippingPolicy, PricedCart, PricedLine, AppliedOffer
│   ├── coupon/     Coupon, CouponBook
│   ├── checkout/   CheckoutService, CheckoutRequest, Order, PriceChangedException
│   ├── catalog/    Catalog
│   └── model/      Money, Product, TaxCategory, Customer
└── src/test/java/com/lld/shoppingcart/
    ├── support/MutableClock.java
    ├── ComponentsTest.java     (money, splits, cart values, the store, each offer type, order offers, coupon counts,
    │                            first order, stock)
    └── ShoppingCartTest.java   (editing, retries, devices, price notices, offers, codes, best mix, merge,
                                 checkout races, coupon rush, purge, stress)
```

```bash
mvn -pl shopping-cart-system test
mvn -q -pl shopping-cart-system compile exec:java
```
