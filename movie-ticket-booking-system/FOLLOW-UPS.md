# <span style="color:hsl(339,80%,58%)">Movie Ticket Booking System: follow-up questions</span>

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

**Holding seats**

<img src="images/tables/FOLLOW-UPS/edge-cases.webp" width="860" alt="Table: Edge cases (100 users want the same seat?, one of three seats is gone?, the user closes the browser?, a seat doesn't exist, is chosen twice, or there are too many?, the show has started?)">

<details><summary>Table as text (to search, copy and use the links)</summary>

<!-- title: Edge cases -->
| What if... | Then | Test |
|---|---|---|
| 100 users want the same seat? | One gets it, and only one pays | `onlyOneOfManyConcurrentUsersGetsTheSameSeat` |
| one of three seats is gone? | The user gets none, and the other two stay free | `overlappingMultiSeatRequestsAreAllOrNothing`, `overlappingPairsAreSoldOnceAndNoSeatStaysBlocked` |
| the user closes the browser? | The seats are free again after eight minutes | `expiredHoldReleasesSeatAndCannotBeConfirmed`, `schedulerMarksStaleHoldsExpired` |
| a seat doesn't exist, is chosen twice, or there are too many? | Refused | `rejectsInvalidRequests` |
| the show has started? | Refused | `rejectsInvalidRequests` |

</details>

**Paying**

<img src="images/tables/FOLLOW-UPS/what-if-then-test.webp" width="860" alt="Table: What if..., Then, Test (the card is declined?, the user clicks &quot;Pay&quot; again after it worked?, the provider doesn't answer, and the user tries again?, the provider doesn't answer, and the user gives up?, the …)">

<details><summary>Table as text (to search, copy and use the links)</summary>

| What if... | Then | Test |
|---|---|---|
| the card is declined? | The hold stays, so the user can try again | `declinedPaymentKeepsHoldSoUserCanRetry` |
| the user clicks "Pay" again after it worked? | They get the same booking, with one charge | `confirmIsIdempotent` |
| the provider doesn't answer, and the user tries again? | One charge, because the key is the same | `payingAgainAfterALostAnswerChargesOnce` |
| the provider doesn't answer, and the user gives up? | The money goes back, if it was taken | `moneyTakenWithoutAnAnswerIsGivenBackWhenTheHoldRunsOut`, `moneyTakenWithoutAnAnswerIsGivenBackWhenTheUserCancels` |
| the hold runs out during the payment, and someone else buys the seat? | The booking is cancelled and the money goes back | `seatsLostDuringSlowPaymentAreRefunded` |

</details>

**Cancelling**

<img src="images/tables/FOLLOW-UPS/what-if-then-test-2.webp" width="700" alt="Table: What if..., Then, Test (the user cancels 3 hours before the show?, the provider is down at that moment?)">

<details><summary>Table as text (to search, copy and use the links)</summary>

| What if... | Then | Test |
|---|---|---|
| the user cancels 3 hours before the show? | Half of the money. The seats are free again | `cancellationRefundDependsOnLeadTime` |
| the provider is down at that moment? | The seats are free at once, the refund follows, and only once | `cancellingFreesTheSeatsAndTheRefundFollows`, `aRefundForLostSeatsIsSentLaterIfTheProviderIsDown` |

</details>

**What the model leaves out:**

- Everything is in memory. If the server stops in the middle of a payment, nobody finishes the booking. With a database, a job looks for bookings that stay in `PAYMENT_IN_PROGRESS`.
- A charge that reaches the provider *after* its refund would stay. Real providers let you cancel the payment itself, so that a late charge is refused.
- A refund that never gets through is sent again for ever. `retryRefunds` returns how many are open, and a real service would raise an alarm when that number stays up.
- Seats held just before the show starts can still be paid for a few minutes later.
- The cinema can't cancel a whole show. It would be a loop over its bookings with a full refund.

<a id="2-design-choices-and-their-price"></a>
## 2. <a name="h-02-design-choices-and-their-price"><img src="images/icons/heading/FOLLOW-UPS/02-design-choices-and-their-price.svg" height="36" align="middle" alt="Design choices and their price"></a>

<img src="images/tables/FOLLOW-UPS/design-choices-and-their-price.webp" width="700" alt="Table: Design choices and their price (Lock single seats, Hold while the user pays, A hold carries its end time, The show checks again when it sells, Fix the price when the seats are held, Refund, even if it is …)">

<details><summary>Table as text (to search, copy and use the links)</summary>

<!-- title: Design choices and their price -->
| Choice | Instead of | Why | The price |
|---|---|---|---|
| Lock single seats | Lock the whole show | Users who choose different seats don't wait for each other | Several seats need an order and a way back |
| Hold while the user pays | Check only at the end | Nobody types in a card number for a seat that is gone | A hold blocks a seat for up to eight minutes |
| A hold carries its end time | A timer for each hold | Correct even if the cleaning job is late | Old bookings look open until the job runs |
| The show checks again when it sells | Trust the hold | The hold can run out during the payment | Now and then someone gets a refund instead of a ticket |
| Fix the price when the seats are held | Calculate it at the payment | The user pays what they saw | A little income is lost when demand rises |
| Refund, even if it is unclear whether we charged | Ask the provider first | One call, and it is safe to repeat | The provider must know which key was charged |

</details>

**What it costs to run.** Holding and selling cost as much as the number of seats in the booking. Drawing the seat plan looks at every seat in the room, a few hundred at most. The cleaning job looks at all bookings; a database would use an index on the end time.

<a id="3-questions-and-answers"></a>
## 3. <a name="h-03-questions-and-answers"><img src="images/icons/heading/FOLLOW-UPS/03-questions-and-answers.svg" height="36" align="middle" alt="Questions and answers"></a>

### Which design patterns are in here?

- **Strategy:** `PricingStrategy` and `RefundPolicy`. Prices and refund rules change more often than the booking itself.
- **Decorator:** `DemandPricingDecorator` wraps another price rule and raises the result as the show fills up. A weekend price would be one more wrapper.
- **Observer:** `BookingEventListener` sends the e-ticket. If it fails, the booking still stands.
- **State machine,** in its small form: `BookingStatus` with a compare-and-set for each move.
- **Compensation,** the idea behind a *saga*: if a later step fails, the earlier one is undone by a new action. Here that is the refund.

Left out on purpose: a class for each state. There are five states and three methods that care about them, so an enum is easier to follow. There is no factory either, because each object is built in one place.

### Why sort the seats before locking them?

One user asks for A2 and A3, the other for A3 and A2. Without an order, each locks one seat, and both fail on the other. With an order both begin at A2. One wins and gets both seats.

### Why check again if the seats are already locked?

The lock can end while the user is still at the bank, and Redis can lose it. The hold makes conflicts rare. The check at the end makes them harmless.

### Can you do it with only a database?

Yes, with one row per show and seat:

```sql
UPDATE show_seat
   SET status = 'HELD', booking_id = :booking, hold_expires_at = now() + interval '8 minutes'
 WHERE show_id = :show
   AND seat_id = ANY(:seats)
   AND (status = 'FREE' OR (status = 'HELD' AND hold_expires_at < now()));
```

If the number of changed rows isn't the number of seats, roll back. This is enough for most cinemas. Redis is worth it when thousands of users hold seats at the same moment.

### How do you stop bots that hold every seat?

Limit the seats per booking and the open holds per user. Ask for a login, and slow down whoever holds again and again without paying. The short hold keeps the damage small.

### How would you sell tickets without seat numbers?

The seats become a number per show. A hold takes some away in one step, `UPDATE ... SET free = free - 2 WHERE free >= 2`, and gives them back when it ends. The rest stays the same.

### How do you stop single seats from being left over?

`holdSeats` gets one more rule: refuse a choice that leaves exactly one free seat between two taken ones. Drop the rule when the show is nearly full.

### How does the timetable find overlapping shows?

`CatalogService` keeps the shows of each room sorted by start time. A new show can only collide with the one before it or the one after it, so it compares just these two and adds the time for cleaning.
