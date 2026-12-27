# <span style="color:hsl(339,80%,58%)">Shopping Cart System: follow-up questions</span>

What an interviewer tends to ask after the explanation in [README.md](README.md). The last column of the first table names the test that shows the answer.

---

<a id="table-of-contents"></a>
## <a name="h-00-table-of-contents"><img src="images/icons/heading/FOLLOW-UPS/00-table-of-contents.svg" height="36" align="middle" alt="Table of contents"></a>

1. [Edge cases](#1-edge-cases)
2. [Offers and codes by example](#2-offers-and-codes-by-example)
3. [Design choices and their price](#3-design-choices-and-their-price)
4. [Questions and answers](#4-questions-and-answers)

---

<a id="1-edge-cases"></a>
## 1. <a name="h-01-edge-cases"><img src="images/icons/heading/FOLLOW-UPS/01-edge-cases.svg" height="36" align="middle" alt="Edge cases"></a>

<img src="images/tables/FOLLOW-UPS/edge-cases.webp" width="671" alt="Table: Edge cases (In the cart, the quantity was set on an old screen?, a price changes while the product is in the cart?, a product is no longer sold?, fewer units are left than in the cart?, guest and account both …)">

<details><summary>Table as text (to search, copy and use the links)</summary>

<!-- title: Edge cases -->
| What if... | Then | Test |
|---|---|---|
| **In the cart** | | |
| the quantity was set on an old screen? | Refused, and the app gets the current cart | `settingAQuantityNeedsTheVersionTheShopperSaw` |
| a price changes while the product is in the cart? | The new price counts, with a message | `pricesShowWhatChangedSinceItemsWereAdded` |
| a product is no longer sold? | It isn't included, with a message. The rest can be bought | `pricesShowWhatChangedSinceItemsWereAdded` |
| fewer units are left than in the cart? | Checkout is blocked until the shopper lowers the quantity | `checkoutRefusesWhatTheShopperDidNotReview` |
| guest and account both have the product? | The quantities add up, but only to the limit per order and to the stock | `signingInMergesTheGuestCartWithinLimits` |
| a guest never comes back? | The cart is deleted after 30 days. Carts of customers stay | `idleCartsArePurged` |
| **Offers and codes** | | |
| two offers fit the same unit? | The first in the shop's order takes it | `automaticOffersNeverDiscountAUnitTwice` |
| the bundle is complete only once? | The other units pay the full price, or get another offer | `bundlesNeedEveryProductOfTheSet` |
| the discount is larger than the order? | It stops at the price of the items | `orderOfferRules` |
| the shopper enters a code before signing in? | It stays in the cart, with the reason "Sign in to use this code" | `couponsAreCheckedForDatesSpendAndSignIn` |
| someone guesses codes? | After 5 unknown codes this cart must wait an hour, even if 40 are sent at once | `tooManyUnknownCodesSlowDownGuessing`, `aBurstOfGuessesIsCountedOneByOne` |
| **At checkout** | | |
| the total has changed since the shopper saw it? | Nothing is ordered, and the new total is shown | `checkoutRefusesWhatTheShopperDidNotReview` |
| one product of five is out of stock? | The other four are given back | `stockIsTakenAllOrNothing` |
| a "first order only" code is used in two orders at once? | One order claims "first". A failed checkout gives that claim back | `customersClaimTheirFirstOrderOnce` |

</details>

**What the model leaves out:**

- Cart ids are short here (`G1`, `C2`) so you can read them. A guest's cart is found by its id alone, so a real id must be long and random. For customers, the layer above must check that the cart is theirs.
- The guess limit is per cart, and a new guest cart is free. A real shop also limits per account and address.
- Delivery isn't taxed, and there is one currency.
- Refused checkouts aren't remembered, but successful ones stay in memory for ever, with their keys.

<a id="2-offers-and-codes-by-example"></a>
## 2. <a name="h-02-offers-and-codes-by-example"><img src="images/icons/heading/FOLLOW-UPS/02-offers-and-codes-by-example.svg" height="36" align="middle" alt="Offers and codes by example"></a>

**One unit, one offer.** The cart has 2 coffees for 8.00 and 2 teas for 4.00. The shop has "buy 2 groceries, get 1 free" and "10% off groceries".

<img src="images/tables/FOLLOW-UPS/offers-and-codes-by-example.webp" width="700" alt="Table: Offers and codes by example (first &quot;buy 2, get 1&quot;, then 10%, first 10%, then &quot;buy 2, get 1&quot;)">

<details><summary>Table as text (to search, copy and use the links)</summary>

<!-- title: Offers and codes by example -->
| The shop's order | What happens | Saved |
|---|---|---|
| first "buy 2, get 1", then 10% | The units are sorted by price: 8, 8, 4, 4. The first three form a group, and its cheapest is free. The last tea gets 10% | 4.00 + 0.40 |
| first 10%, then "buy 2, get 1" | 10% takes all four units, and nothing is left for the second offer | 2.40 |

</details>

So the order is a decision of the shop, not of the program. Item codes come after the automatic offers and get the units that are left.

**The cheapest mix of codes.** SAVE10 is 10% off, FIVEOFF is 5.00 off, both on the order. FREESHIP removes the 5.00 for delivery, which is free from 50.00 anyway.

<img src="images/tables/FOLLOW-UPS/cart-used-not-used-and-why.webp" width="700" alt="Table: Cart, Used, Not used, and why (3 books and a mug, 70.00, 3 mugs, 30.00)">

<details><summary>Table as text (to search, copy and use the links)</summary>

| Cart | Used | Not used, and why |
|---|---|---|
| 3 books and a mug, 70.00 | SAVE10 (saves 7.00) | FIVEOFF: "Cannot be combined with SAVE10". FREESHIP: "Gives no extra saving on this cart" |
| 3 mugs, 30.00 | FIVEOFF and FREESHIP | SAVE10: "Cannot be combined with FIVEOFF". It would save only 3.00 |

</details>

If two mixes cost the same, the one with fewer codes wins, so the shopper keeps a code for next time.

**Minimum spend** is measured after the automatic item offers, but before any code. So one code can't make another one invalid, and the reasons shown to the shopper stay the same.

<a id="3-design-choices-and-their-price"></a>
## 3. <a name="h-03-design-choices-and-their-price"><img src="images/icons/heading/FOLLOW-UPS/03-design-choices-and-their-price.svg" height="36" align="middle" alt="Design choices and their price"></a>

<img src="images/tables/FOLLOW-UPS/design-choices-and-their-price.webp" width="860" alt="Table: Design choices and their price (Version check, Take stock at checkout, Price again on each look, The shopper confirms version and total, Try all combinations of codes, Offers in the shop's order, Undo steps)">

<details><summary>Table as text (to search, copy and use the links)</summary>

<!-- title: Design choices and their price -->
| Choice | Instead of | Why | The price |
|---|---|---|---|
| Version check | a lock per cart | Works across many servers, and nobody waits | Changes must be repeatable, or the shopper has to decide again |
| Take stock at checkout | reserve it in the cart | Most carts are never bought. Reservations would empty the shelves | The last unit can disappear from under a shopper |
| Price again on each look | store the total | Never out of date | More work per look. The result can be cached by cart version and price version |
| The shopper confirms version and total | take the current price silently | No surprise on the bill | One more click after a price change |
| Try all combinations of codes | the biggest discount first | Always the cheapest | Doubles with each code, so the number of codes has a limit |
| Offers in the shop's order | search the best offers for the shopper | Easy to predict and explain | Sometimes another order would be cheaper for the shopper |
| Undo steps | one lock around the whole checkout | Other checkouts go on | For a moment a unit looks sold that is given back right after |

</details>

<a id="4-questions-and-answers"></a>
## 4. <a name="h-04-questions-and-answers"><img src="images/icons/heading/FOLLOW-UPS/04-questions-and-answers.svg" height="36" align="middle" alt="Questions and answers"></a>

**Which design patterns are in here?**

- **Strategy:** `Promotion`. Each offer, such as `BuyXGetYFree` or `OrderPercentOff`, is one small class with its own rule. The engine only knows whether an offer is for items, the order or delivery.
- **Builder:** `Coupon.builder(...)`, because most coupons need only one or two of the rules.
- **Optimistic locking:** the version check in `CartStore.replace`.
- **Compensation**, the idea behind a saga: the undo list in `CheckoutService.placeOrder`.
- **Facade:** `CartService` hides the store, the prices and the codes from the apps.
- **No decorator for prices**, though it is a common answer. If each offer wraps the last price, no offer can see which units are already used, and nobody can compare two mixes of codes.

**Why must both carts change together at sign-in?**
If the products were added first and the guest cart closed second, a crash or a second sign-in in between would add them twice. `CartStore.replaceBoth` changes both or neither. In a database, that is one transaction.

**Why does the cart itself remember the ids of recent taps?**
The change and the id are then stored in one step. With two separate stores, a crash in between either loses the tap or counts it twice.

**When is a coupon counted as used?**
When the order is placed. Counting it when it is typed in would let abandoned carts use up the code.

**What does the shopper get back when one of three teas is returned?**
A third of what the tea line really cost, with its tax. The order stores each line's share of the discounts for this.

**How would you reserve stock for a few minutes, as ticket shops do?**
Take the stock at the start of the payment, with a time limit. A timer gives it back. The [movie ticket system](../movie-ticket-booking-system/README.md) in this repository works like that.

**How would you add a new kind of offer?**
If it discounts units or the whole order, it is a new class that implements `ItemPromotion` or `OrderPromotion`, plus its name in the `permits` list. The pricing steps stay the same.

**How would you add gift cards?**
As a way to pay, not as a discount. A gift card comes off after tax, while a coupon lowers the price that is taxed. It also needs its own balance, so that two orders can't spend the same money.

**What would you leave out in a 45-minute interview?**
Bundles, spend tiers, "save for later" and the limit on guessing. Keep the version check, the units and the checkout with its undo steps.
