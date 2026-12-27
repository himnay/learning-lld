# <span style="color:hsl(339,80%,58%)">E-commerce Website: follow-up questions</span>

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

**Checkout and payment**

<img src="images/tables/FOLLOW-UPS/edge-cases.webp" width="860" alt="Table: Edge cases (the card is declined?, the provider placed the hold, but its answer was lost?, the provider never answers?, the stock is sold while the payment is unclear?, the server crashes after holding the …)">

<details><summary>Table as text (to search, copy and use the links)</summary>

<!-- title: Edge cases -->
| What if... | Then | Test |
|---|---|---|
| the card is declined? | The stock is free again at once. A retry with the same key gets the same answer | `aDeclinedCardReleasesTheStock` |
| the provider placed the hold, but its answer was lost? | `PENDING`, then asked again with the same key. There is still one hold | `aPaymentInDoubtIsAskedAgainWithTheSameKey` |
| the provider never answers? | After three attempts the stock is free. The hold is released when the provider is back | `aSilentProviderIsGivenUp` |
| the stock is sold while the payment is unclear? | The checkout fails and the hold on the card is released | `stockThatSoldOutWhilePayingFailsTheCheckout` |
| the server crashes after holding the stock? | It is undone, and the shopper is told | `aCrashAfterReservingIsUndone` |
| the server crashes after the approval? | The order is placed: one order, one hold | `aCrashAfterAuthorizingIsFinished` |
| the hold on the stock has run out, but the cleanup hasn't run? | It still counts, because nobody else could have taken the units | `holdsExpireLazily` |
| a price changed after the shopper looked? | Higher: refused, with the new prices. Lower: the lower price counts. Placed orders keep theirs | `pricesAreCheckedAgain` |

</details>

**Parcels, cancellations and returns**

<img src="images/tables/FOLLOW-UPS/what-if-then-test.webp" width="860" alt="Table: What if..., Then, Test (no warehouse has everything?, who pays shipping on a split order?, the customer cancels a part?, the packer can't find an item?, the hold on the card has run out when the parcel ships?, …)">

<details><summary>Table as text (to search, copy and use the links)</summary>

| What if... | Then | Test |
|---|---|---|
| no warehouse has everything? | The order is split, and each parcel is charged when it ships | `ordersShipFromTheFewestWarehouses`, `aSplitOrderIsChargedPerParcel` |
| who pays shipping on a split order? | It is charged once, with the first parcel | `theShippingFeeIsChargedOnce` |
| the customer cancels a part? | Units come off the last parcel first and go back on sale | `partOfAnOrderCanBeCancelled` |
| the packer can't find an item? | It is written off and sent from another warehouse. If there is none, it is cancelled and never charged | `aMissingItemIsSentFromElsewhere`, `aMissingItemThatIsNowhereIsCancelled` |
| the hold on the card has run out when the parcel ships? | The amount is recorded as owed, and the customer is asked for a new card | `aFailedChargeIsRecorded` |
| the customer returns something that was never paid for? | No refund. It is taken off what they owe | `aReturnOfAnUnpaidParcelIsForgiven` |
| a damaged item comes back and is scanned twice? | Refunded once, not put back on sale | `aDamagedReturnIsRefundedNotRestocked` |

</details>

**Flash sale**

<img src="images/tables/FOLLOW-UPS/what-if-then-test-2.webp" width="700" alt="Table: What if..., Then, Test (400 buyers want 50 units?, one customer taps ten times?, somebody claims a unit and doesn't buy?, the payment takes longer than five minutes?, the sale ends with claims open?)">

<details><summary>Table as text (to search, copy and use the links)</summary>

| What if... | Then | Test |
|---|---|---|
| 400 buyers want 50 units? | Exactly 50 claims | `aFlashSaleNeverOversells` |
| one customer taps ten times? | One unit. A `TokenBucket` allows three tries and then one a second, and a limit per customer stops the rest | `oneCustomerGetsOneUnitHoweverOftenTheyTap` |
| somebody claims a unit and doesn't buy? | After five minutes it goes to the next buyer | `anAbandonedClaimComesBack` |
| the payment takes longer than five minutes? | The claim can't expire while it is being checked out | `aClaimInCheckoutCannotExpire` |
| the sale ends with claims open? | Units nobody claimed go back on normal sale at once, the others when their claims expire | `theEndOfTheSaleReturnsUnits` |

</details>

**Events**

<img src="images/tables/FOLLOW-UPS/what-if-then-test-3.webp" width="700" alt="Table: What if..., Then, Test (the message bus is down?, the relay crashes after sending?, one event is refused?)">

<details><summary>Table as text (to search, copy and use the links)</summary>

| What if... | Then | Test |
|---|---|---|
| the message bus is down? | Events wait in the outbox and go out in order later | `aBusOutageDelaysButLosesNothing` |
| the relay crashes after sending? | It sends again; every inbox drops the copy | `aRepublishedEventIsHandledOnce` |
| one event is refused? | Only the later events of the same order wait | `theRelayKeepsEachAggregateInOrder` |

</details>

**What the model leaves out:**

- Everything is in memory, and finished checkouts, reservations and claims are never deleted.
- A shopper who presses the button again while the payment is `PENDING` uses up one of the three attempts.
- If the provider is silent just when an email is due, the email waits too: one bus serves all consumers. With Kafka, each has its own position.
- Money that is owed after a failed charge is recorded, but never collected.

<a id="2-design-choices-and-their-price"></a>
## 2. <a name="h-02-design-choices-and-their-price"><img src="images/icons/heading/FOLLOW-UPS/02-design-choices-and-their-price.svg" height="36" align="middle" alt="Design choices and their price"></a>

<img src="images/tables/FOLLOW-UPS/design-choices-and-their-price.webp" width="860" alt="Table: Design choices and their price (Hold stock at checkout, A cleanup job ends holds, One lock per product, A saga run by one service, Authorize now, charge at shipping, Fewest parcels, Outbox and inbox, Claims …)">

<details><summary>Table as text (to search, copy and use the links)</summary>

<!-- title: Design choices and their price -->
| Choice | Instead of | Why | The price |
|---|---|---|---|
| Hold stock at checkout | In the cart, or after payment | Nobody pays for something that is gone | Unpaid carts block stock for up to 15 minutes. For concert seats, holding in the cart is right |
| A cleanup job ends holds | Checking the time on every read | Only one place ends a hold, under the lock | Stock comes back a little late |
| One lock per product | One lock for everything, or versions with retry | All or nothing is easy to see, and other products sell in parallel | Buyers of a hot product queue |
| A saga run by one service | Services that react to each other's events | The whole flow and its state are in one place | That service knows all the others |
| Authorize now, charge at shipping | Charge at checkout | Cancelling costs nothing, and only what ships is paid | The hold can run out before the last parcel |
| Fewest parcels | The nearest warehouse | Cheaper, and things arrive together | It may take longer. Real shops also look at carrier prices and promised dates |
| Outbox and inbox | Sending straight to the bus | A change and its event can't be separated | Delay, a table to clean up, and one more job |
| Claims before checkout | Everyone goes to checkout | Only winners reach the slow part | Two steps, and claims that must expire |
| A counter in eight slots | One `AtomicInteger` | Fewer threads change the same number | The total isn't exact while people are buying |
| Free shipping stays free after a cancellation | Working it out again | No surprise fee | A shopper can use it to avoid the fee |

</details>

**What it costs to run.** A checkout is one reservation and one call to the provider. Finding the fewest warehouses takes 2^W steps for W warehouses, which is why it stops at 12. A claim takes constant time. The cleanup jobs walk over all reservations and claims; a database would use an index on the expiry time.

<a id="3-questions-and-answers"></a>
## 3. <a name="h-03-questions-and-answers"><img src="images/icons/heading/FOLLOW-UPS/03-questions-and-answers.svg" height="36" align="middle" alt="Questions and answers"></a>

### Which design patterns are in here?

- **Saga:** `CheckoutService` runs the steps and undoes them in `compensate`.
- **Strategy:** `AllocationStrategy` chooses the warehouses, with `FewestShipments` and `NearestFirst`.
- **Outbox and inbox:** `Outbox` keeps a change and its event together, and `Inbox` drops copies.
- **State machine:** `SagaState`, `ShipmentStatus` and the others are checked before each change, so a parcel that is being packed can't be cancelled.
- **Facade and builder:** `Shop` is the one entrance, and `Shop.Builder` puts the parts together, also with replaced parts for tests.

### Why not a transaction over both systems?

Two-phase commit would need the card provider to take part, and card providers don't. It would also keep the stock locked while a remote system thinks. The saga keeps each step short and says for each one how to undo it.

### How do you release a hold when you never received its number?

Send the same authorization request again, with the same key. If the provider placed the hold, it answers with its number, and the shop releases it. If it never saw the first request, it places a hold now, which is released right away. Until the provider answers, the checkout stays in `COMPENSATING`, but the stock is already back on sale.

### Why is the approval the point of no return?

Before it, everything can be undone for free. After it, only steps inside the shop are left, and they can be repeated until they work. So a refund is never needed to undo a checkout. The one exception is stock that was sold while the payment was unclear, and there too it is enough to release the hold.

### Is trying the biggest warehouse first good enough?

Not always. One warehouse has A, B, C and D, the second A, C and E, the third B, D and F, and the order needs A to F. The simple rule takes the first one, because it covers four, and then still needs both others: three parcels. The second and third alone would do. `theExactSearchBeatsGreedy` shows this case. The simple rule is never worse than the best answer by more than a factor of about ln(n), for n units.

### Why can't the event go to Kafka right after the commit?

The server can crash between the two. Then the order exists, but no one ever charges for its parcels. The other way round, an event could go out for an order that was never saved. With the outbox, both are written in one step, and the relay repeats the sending until it works.

### If a consumer crashes after charging, is the customer charged again?

No. The event comes again, because the inbox hadn't recorded it. But the key of the charge is made from the parcel's number, `capture-O-1001-S1`, so the provider returns its first answer. An email has no such protection and may arrive twice.

### What would you add next?

A new authorization before a late parcel ships; orders for products that are not in stock yet; a fraud check as one more step of the saga between `RESERVED` and `AUTHORIZING`; and a choice of warehouses that keeps the promised delivery date.
