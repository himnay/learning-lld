# <span style="color:hsl(201,80%,58%)">Shopping Cart System</span>

Design the cart of an online shop, from "add to cart" to the finished order, with offers, coupon codes and a cart that is open on several devices.

**The design in one breath:** a cart is a value that never changes. Each edit makes a new version, and it is stored only if nobody has stored another one since. The price is always worked out fresh, from today's prices and offers. At checkout the app sends the version and the total the shopper saw. If either is out of date, the shopper sees the new one and decides again. Coupon uses and stock are taken only at that moment, and given back if a later step fails.

This page is the explanation you can give aloud. The questions that usually come next are in [FOLLOW-UPS.md](FOLLOW-UPS.md).

---

<a id="table-of-contents"></a>
## <a name="h-00-table-of-contents"><img src="images/icons/heading/README/00-table-of-contents.svg" height="36" align="middle" alt="Table of contents"></a>

1. [Requirements](#1-requirements)
2. [The main objects](#2-the-main-objects)
3. [The decisions that matter](#3-the-decisions-that-matter)
4. [How a checkout flows](#4-how-a-checkout-flows)
5. [When two people or devices act at once](#5-when-two-people-or-devices-act-at-once)
6. [What changes at scale](#6-what-changes-at-scale)
7. [Run it](#7-run-it)

---

<a id="1-requirements"></a>
## 1. <a name="h-01-requirements"><img src="images/icons/heading/README/01-requirements.svg" height="36" align="middle" alt="Requirements"></a>

- **Edit:** add products, change quantities, remove, save for later. The same cart may be open on a phone and a laptop.
- **Price:** automatic offers first ("buy 2, get 1 free"), then coupon codes, delivery and tax. The shopper is told why a code doesn't apply.
- **Sign in:** a guest's cart is merged into the cart of the account.
- **Check out:** the cart becomes an order with a fixed price.
- **Never** charge a total the shopper hasn't seen, use a coupon more often than allowed, or sell a unit twice.

Assumptions to agree on first:

- Putting something in the cart doesn't reserve it. Stock is taken at checkout.
- Each unit gets at most one item offer. The shop decides the order of the offers.
- One coupon of each kind can be used: one for items, one for the whole order, one for delivery. An "exclusive" coupon stands alone.
- Payment and delivery belong to the order service that receives the order.

<a id="2-the-main-objects"></a>
## 2. <a name="h-02-the-main-objects"><img src="images/icons/heading/README/02-the-main-objects.svg" height="36" align="middle" alt="The main objects"></a>

```mermaid
classDiagram
    class CartService {
        +addItem(cartId, sku, quantity, requestId) Cart
        +updateQuantity(cartId, expectedVersion, sku, quantity) Cart
        +applyCoupon(cartId, code) Cart
        +mergeGuestCart(guestCartId, customerId) MergeResult
        +price(cartId) PricedCart
    }
    class CheckoutService {
        +checkout(request) Order
    }
    class Cart {
        version
        lines
        coupons
        status
    }
    class CartStore {
        +replace(expected, updated) boolean
        +replaceBoth(expectedA, updatedA, expectedB, updatedB) boolean
    }
    class PricingEngine {
        +price(cartId, cartVersion, items, codes, customer, now) PricedCart
    }
    class Promotion {
        <<interface>>
        +label() String
        +scope() Scope
    }
    class CouponBook {
        +redeem(coupon, customerId, orderId) Optional~String~
        +release(coupon, orderId)
    }
    class Catalog {
        +take(units) Optional~Shortage~
        +giveBack(units)
    }
    CheckoutService --> CartService
    CheckoutService --> CouponBook
    CheckoutService --> Catalog
    CartService --> CartStore
    CartService --> PricingEngine
    CartStore *-- Cart
    PricingEngine --> Promotion
```

- `Cart` is a record with products and quantities, coupon codes and a version number. It holds **no total**.
- `CartService` edits and prices carts. `CartStore` keeps them.
- `PricingEngine` turns products, offers and codes into a `PricedCart`. A `Promotion` is one offer, and a `Coupon` is a code that unlocks one.
- `CouponBook` counts how often each code was used. `Catalog` knows prices and stock.
- `CheckoutService` turns the cart into an `Order`.

<a id="3-the-decisions-that-matter"></a>
## 3. <a name="h-03-the-decisions-that-matter"><img src="images/icons/heading/README/03-the-decisions-that-matter.svg" height="36" align="middle" alt="The decisions that matter"></a>

### The cart stores what, not how much

If the cart stored prices, they would be wrong after the next price change. So it stores products and quantities, and every look at the cart prices it again. Each line also remembers the price the shopper saw when adding it. That is only used for a message, such as "Mug now costs 12.00 (was 10.00 when you added it)".

### A version instead of a lock

A phone and a laptop change the same cart. A lock on the cart would work in one process, but a web shop has many servers. So each change reads version 4, builds version 5, and stores it only if the cart **is still at version 4**. If it isn't, somebody else was faster.

What then depends on the change:

- **"Add one more"** means the same thing on any version. The server simply tries again on the new one, and both changes survive.
- **"Set the quantity to 3"** was decided while looking at a screen. If the cart has changed since, that decision may be wrong. The app gets a `StaleCartException` with the current cart and shows it.

### Offers work on units, in a fixed order

"Buy 2, get 1 free" on 4 mugs uses three of them. The fourth can still get "10% off". So pricing splits a line into units, and an offer that uses a unit **takes** it. No unit gets two item offers.

The steps are always the same:

1. item offers, unit by unit
2. order offers, such as "5.00 off", on what is left
3. delivery, free from a certain amount
4. tax, per line, on what the line really costs

### An order discount is split over the lines

Take 5.00 off a mug for 10.00, tea for 12.00 and a book for 20.00. The three have different tax rates, and the shopper may return only the tea. So each line needs its share: 1.19, 1.43 and 2.38. `Money.allocate` rounds each share down and gives the cents left over to the lines with the largest remainders. That way the shares always add up to exactly 5.00. All amounts are whole cents in a `long`.

### The best mix of codes is found by trying them all

The shopper enters up to 5 codes, and only some can be combined. Taking the biggest one first can be wrong: a code can push the order below the limit for free delivery. With 5 codes there are at most 31 combinations, so `PricingEngine` prices each allowed one and keeps the cheapest. For each code that isn't used, it says why.

<a id="4-how-a-checkout-flows"></a>
## 4. <a name="h-04-how-a-checkout-flows"><img src="images/icons/heading/README/04-how-a-checkout-flows.svg" height="36" align="middle" alt="How a checkout flows"></a>

```mermaid
sequenceDiagram
    actor S as Shopper
    participant K as CheckoutService
    participant C as CartService
    participant B as CouponBook
    participant G as Catalog
    S->>K: checkout(cart C1, version 4, total 24.20)
    K->>C: price(C1)
    C-->>K: version 4, total 24.20
    Note over K: same as the shopper saw
    K->>B: redeem(LIMITED)
    B-->>K: counted
    K->>G: take(2 mugs)
    G-->>K: taken
    Note over K: close C1, only if still version 4
    K-->>S: order O1001
```

Three things can go wrong on the way, and each has a clear answer:

- **The total has changed.** The shopper gets a `PriceChangedException` with the new price, and nothing is ordered.
- **The code was used up a moment ago**, or the last mug is gone. What was taken before is given back, in `CheckoutService.placeOrder` as a list of undo steps.
- **The cart was edited on another device** in the meantime. Closing it fails, because the version no longer matches, and everything is given back.

The order keeps its own copy of all prices, so later price changes don't touch it. The cart is then `CHECKED_OUT` and can't be changed. The customer's next visit starts a new one.

<a id="5-when-two-people-or-devices-act-at-once"></a>
## 5. <a name="h-05-when-two-people-or-devices-act-at-once"><img src="images/icons/heading/README/05-when-two-people-or-devices-act-at-once.svg" height="36" align="middle" alt="When two people or devices act at once"></a>

- **50 "add" taps on several devices.** All 50 are kept. The slower ones try again (`addsFromSeveralDevicesAtOnceAreAllKept`).
- **The app sends one tap twice.** Each tap has an id. The cart remembers the last 100 ids, and stores them in the same step as the change (`aRetriedAddIsCountedOnce`).
- **Ten shoppers, one phone.** `Catalog.take` checks and subtracts in one atomic step per product, so one gets it (`theLastUnitIsSoldOnlyOnce`).
- **60 shoppers, a code with 10 uses.** Exactly 10 get it. The others see the price without that code, and can really buy at that price (`theTotalShownAfterALostRaceCanBePaid`).
- **Checkout while the laptop adds something.** Either the order contains exactly what the shopper saw, or nothing is ordered (`checkoutRacingAnEditNeverOrdersUnreviewedItems`).
- **Two clicks on "Buy".** The request has a key, and the second one gets the first one's order (`retriedCheckoutsPlaceOneOrder`).
- **Two sign-ins at once.** The merge changes both carts together, so the guest's products are added once (`aRetriedOrSimultaneousSignInMergesOnce`).

<a id="6-what-changes-at-scale"></a>
## 6. <a name="h-06-what-changes-at-scale"><img src="images/icons/heading/README/06-what-changes-at-scale.svg" height="36" align="middle" alt="What changes at scale"></a>

- **Storage.** Carts go into a key-value store by cart id. The version check becomes a conditional write, which is a normal feature there. In SQL: `UPDATE carts SET ... WHERE id = ? AND version = ?`.
- **Stock and coupons** become conditional updates too: `UPDATE stock SET units = units - 2 WHERE sku = ? AND units >= 2`.
- **Checkout** then covers several services. The undo steps become a saga: each step has a counter-step, and the progress is written down, so a crash in the middle can be finished later.
- **Prices and offers** are read far more often than they change, so every server keeps a copy. An old copy does no harm to the shopper who checks out, as long as the checkout itself reads the current price.
- **A product everyone wants** makes one stock row very busy. Split it into several counters, or let the shoppers queue.

<a id="7-run-it"></a>
## 7. <a name="h-07-run-it"><img src="images/icons/heading/README/07-run-it.svg" height="36" align="middle" alt="Run it"></a>

From the repository root:

```bash
mvn -pl shopping-cart-system verify                      # build and test
mvn -q -pl shopping-cart-system compile exec:java        # demo: offers, codes, two devices, the last lamp
```

Start reading at `CartService.change()`, the loop behind most edits, then `PricingEngine.evaluate()` and `CheckoutService.placeOrder()`. In an interview, write the cart with its version, `addItem` and `checkout` first. One item offer and one order offer are enough to show the pricing steps.
