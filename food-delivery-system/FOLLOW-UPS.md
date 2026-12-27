# <span style="color:hsl(339,80%,58%)">Food Delivery System: follow-up questions</span>

What an interviewer tends to ask after the explanation in [README.md](README.md). The last column of the first tables names the test that shows the answer.

---

<a id="table-of-contents"></a>
## <a name="h-00-table-of-contents"><img src="images/icons/heading/FOLLOW-UPS/00-table-of-contents.svg" height="36" align="middle" alt="Table of contents"></a>

1. [Edge cases](#1-edge-cases)
2. [Design choices and their price](#2-design-choices-and-their-price)
3. [Questions and answers](#3-questions-and-answers)

---

<a id="1-edge-cases"></a>
## 1. <a name="h-01-edge-cases"><img src="images/icons/heading/FOLLOW-UPS/01-edge-cases.svg" height="36" align="middle" alt="Edge cases"></a>

**Search, cart and checkout**

<img src="images/tables/FOLLOW-UPS/edge-cases.webp" width="860" alt="Table: Edge cases (a restaurant is closed, paused or too far away?, it is open from 18:00 to 02:00?, the customer adds a dish from another restaurant?, a price changes after checkout?, a dish is added to the cart …)">

<details><summary>Table as text (to search, copy and use the links)</summary>

<!-- title: Edge cases -->
| What if... | Then | Test |
|---|---|---|
| a restaurant is closed, paused or too far away? | It isn't listed | `searchListsOnlyOpenRestaurantsThatDeliverHereFastestFirst` |
| it is open from 18:00 to 02:00? | The hours may pass midnight and count in the restaurant's own time zone | `openingHoursCanSpanMidnightInTheRestaurantsTimeZone` |
| the customer adds a dish from another restaurant? | Refused, unless they start a new cart | `cartHoldsDishesFromOneRestaurantAndEnforcesQuantityRules` |
| a price changes after checkout? | The quote still counts until it expires | `checkoutQuoteItemisesThePriceAndLocksItUntilItExpires` |
| a dish is added to the cart after checkout? | It isn't part of the order and stays in the cart | `dishesAddedAfterCheckoutAreNotOrderedAndStayInTheCart` |
| someone opens two checkouts with a first-order coupon? | It works once | `aFirstOrderCouponWorksOnce` |

</details>

**Placing the order and paying**

<img src="images/tables/FOLLOW-UPS/what-if-then-test.webp" width="719" alt="Table: What if..., Then, Test (the customer taps five times?, the card is declined?, the app uses an old key for a new checkout after a failure?, the provider is down at delivery?, the provider's answer to a …)">

<details><summary>Table as text (to search, copy and use the links)</summary>

| What if... | Then | Test |
|---|---|---|
| the customer taps five times? | One order, one hold | `retriedPlacementCreatesOneOrderAndOneCardAuthorisation` |
| the card is declined? | Dishes, coupon and quote are given back | `declinedPaymentGivesBackTheCouponAndTheStockAndTheSameCheckoutCanBeRetried` |
| the app uses an old key for a new checkout after a failure? | The new checkout gets its own hold with its own amount | `aNewCheckoutGetsItsOwnCardHold` |
| the provider is down at delivery? | The order is delivered, and the payment is sent again later | `aPaymentOutageNeverBlocksADeliveryTheCaptureIsRetriedUntilItSucceeds` |
| the provider's answer to a cancellation is lost? | The order is cancelled, and the same request is sent again | `aCancellationStandsWhenTheProviderDoesNotAnswer` |
| the answer to a refund is lost? | Sent again with the same key. The customer gets the money once | `aRefundWhoseAnswerWasLostIsPaidOnce` |
| one payment or push message fails in the timer? | The other orders are still handled | `oneFailureDoesNotStopTheTimer` |

</details>

**Restaurant and partner**

<img src="images/tables/FOLLOW-UPS/what-if-then-test-2.webp" width="977" alt="Table: What if..., Then, Test (the restaurant never answers?, partners decline or don't answer?, the partner has a flat tyre?, someone who declined is free when the order is handed back?, a partner goes offline with …)">

<details><summary>Table as text (to search, copy and use the links)</summary>

| What if... | Then | Test |
|---|---|---|
| the restaurant never answers? | Rejected after five minutes, and the customer pays nothing | `aRestaurantThatDoesNotRespondInTimeIsAutoRejectedAndTheCustomerPaysNothing` |
| partners decline or don't answer? | The next one is asked, and nobody twice | `declinedAndUnansweredOffersMoveToTheNextPartnerAndNeverComeBackToTheSameOne` |
| the partner has a flat tyre? | Before pickup they hand the order back, and someone else gets it | `aPartnerWhoCannotMakeItHandsTheOrderBackBeforePickupAndSomeoneElseGetsIt` |
| someone who declined is free when the order is handed back? | They are still not asked again | `aDeclineIsRememberedAfterAHandBack` |
| a partner goes offline with an open offer? | The offer goes to the next one. With an order in hand they can't go offline | `aPartnerGoingOfflineWithAnOpenOfferPassesItToTheNextPartner` |
| the order is cancelled while a partner has it? | The offer is withdrawn or the partner is free again | `cancellingOrRejectingAnOrderWithdrawsItsOfferAndFreesItsPartner` |
| the wrong partner or restaurant sends an update? | Refused | `onlyTheAssignedPartnerCanPickUpOnlyOnceTheFoodIsReadyAndOnlyTheRightRestaurantUpdatesIt` |

</details>

**After the delivery**

<img src="images/tables/FOLLOW-UPS/what-if-then-test-3.webp" width="860" alt="Table: What if..., Then, Test (the customer keeps the tracking page open?, a dish is missing and a coupon was used?, they report it before the card was charged?, they rate twice?)">

<details><summary>Table as text (to search, copy and use the links)</summary>

| What if... | Then | Test |
|---|---|---|
| the customer keeps the tracking page open? | They see the partner only until the order is over | `trackingHidesThePartnerOnceTheOrderIsOver` |
| a dish is missing and a coupon was used? | They get back what they paid for it, with tax, once per portion and within two hours | `missingDishesAreRefundedAtWhatWasPaidForThemOnceAndOnlySoonAfterDelivery` |
| they report it before the card was charged? | "Please try again shortly". Otherwise the refund would be limited to zero | `aMissingItemClaimRacingTheDeliveryIsEitherRefusedOrRefundedInFullNeverSwallowed` |
| they rate twice? | Refused | `ratingsAreAcceptedOncePerDeliveredOrderAndUpdateBothAverages` |

</details>

**What the model leaves out:**

- Everything is in memory. Finished orders and request keys are never deleted.
- An order that nobody wants to deliver waits until the customer cancels, and they pay the normal fee. A real service raises the partner's pay, and then cancels for free.
- A partner who has accepted and then does nothing keeps the order. A real service watches the location and takes the order away.
- A payment that the provider never confirms is sent again for ever, and only the log shows it. A real service alerts a person after some tries.
- If the answer to `authorize` is lost and the customer gives up, the hold stays until the bank drops it, usually after some days.

<a id="2-design-choices-and-their-price"></a>
## 2. <a name="h-02-design-choices-and-their-price"><img src="images/icons/heading/FOLLOW-UPS/02-design-choices-and-their-price.svg" height="36" align="middle" alt="Design choices and their price"></a>

<img src="images/tables/FOLLOW-UPS/design-choices-and-their-price.webp" width="860" alt="Table: Design choices and their price (Fixed price for five minutes, Hold, then take, Status first, money after it, Payments under the order's lock, One partner at a time, Look for a partner when the restaurant …)">

<details><summary>Table as text (to search, copy and use the links)</summary>

<!-- title: Design choices and their price -->
| Choice | Instead of | Why | The price |
|---|---|---|---|
| Fixed price for five minutes | Calculating again at placement | The customer pays what they saw | The company pays if the fee rises in between |
| Hold, then take | Charging at once and refunding | Every ending is one request | Some ways to pay know no holds |
| Status first, money after it | Ending the order only when the provider has answered | A lost answer never leaves an order half cancelled | For a moment the order is over and the money isn't settled |
| Payments under the order's lock | Outside it, with one more state | Simple, and two threads never send the same payment at once | A slow provider blocks this one order |
| One partner at a time | Offering to many, the first one wins | Fair, and nobody taps for nothing | Slower if many decline |
| Look for a partner when the restaurant accepts | At placement, or shortly before the food is ready | Simple, and enough time to find someone | A partner may wait at the counter |
| Reserve dishes at placement | At checkout | Forgotten carts block nothing | The last portion can be gone between checkout and placement |
| Compare-and-set for partners | A lock per partner | Nothing is locked while candidates are ranked | A loser has to try the next one |
| A grid of equal cells | Geohash, quadtree or H3 | About 120 lines | Wasteful where a city is dense and the country is empty |
| Extra fee in steps, at most double | A smooth curve | Doesn't change with every refresh, and is easy to explain | Reacts late to a sudden rush |

</details>

**What it costs to run.** A search looks at the restaurants or partners in the cells nearby. Placing an order looks at each dish once. `processTimeouts` and the first-order check go through all orders; a database would use an index.

<a id="3-questions-and-answers"></a>
## 3. <a name="h-03-questions-and-answers"><img src="images/icons/heading/FOLLOW-UPS/03-questions-and-answers.svg" height="36" align="middle" alt="Questions and answers"></a>

### Which design patterns are in here?

- **Facade:** `FoodDeliveryService` gives three apps one entrance. Dispatch, coupons and payments stay behind it.
- **Strategy:** `AssignmentStrategy` ranks the partners, with `NearestPartnerStrategy` and `BalancedAssignmentStrategy`, so each city can choose.
- **Observer:** apps hear about orders and offers through `OrderListener` and `OfferListener`; the core doesn't know who listens.
- **State machine,** in its small form: a table in `OrderStatus` instead of a class per state. One check in `moveTo` is enough, because the states differ only in which moves they allow.
- **Builder:** `Coupon.builder` keeps a coupon with many optional rules readable.

Left out on purpose: a class hierarchy for discounts. `DiscountRule` is a sealed interface with three records and one `switch`, and the compiler reports a forgotten case.

### How is the higher delivery fee calculated?

`SurgePolicy` divides the orders that have no partner yet by the free partners within 3 km of the restaurant. Up to 0.5 the fee is normal, up to 1 it is 125%, up to 2 it is 150%, and above that 200%.

### Why does the coupon come off before the tax?

The customer pays tax on what they really pay. It also matters for refunds: a missing dish gives back its share of the discounted food, plus the tax on that. With 5.00 off 21.50, a curry of 9.50 gives back 7.29 and 0.36 tax.

### When is a coupon used up?

`evaluate` checks the rules at checkout but counts nothing. `redeem` checks the limits again and counts when the order is placed. If the order ends without a charge, `release` gives the use back. Both know the order's id, so a repeated call changes nothing.

### Does a rejected order put the dishes back?

Yes, and so does cancelling before the restaurant has accepted. After that the food is being cooked, and the portion is gone.

### How is the arrival time calculated?

The food has to be ready and the partner has to be there. The later of the two counts, plus the ride to the customer. After pickup it is only the ride from where the partner is now. A ride is the straight line times 1.3, at 20 km/h. Real services use a route planner and learn from past rides.

### Could two threads wait for each other forever?

No. A thread may take the order's lock and then the monitor of its search for a partner, never the other way round. Offers are sent out after both are released, so an app that accepts at once causes no trouble.

### How would you let a partner carry two orders?

`PartnerState` gets a list of orders instead of one, still swapped by compare-and-set. Partners with one order become candidates if the second comes from the same restaurant or lies on the way, and the first customer doesn't wait much longer.

### How would you add orders for later?

Take the order and hold the money shortly before the kitchen has to start, not days ahead, because holds run out. Until then the order is a plan that can be cancelled for free. A delayed message starts the normal flow.
