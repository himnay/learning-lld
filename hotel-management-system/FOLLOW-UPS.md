# <span style="color:hsl(339,80%,58%)">Hotel Management System: follow-up questions</span>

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

**Booking and paying**

<img src="images/tables/FOLLOW-UPS/edge-cases.webp" width="860" alt="Table: Edge cases (the guest never pays?, prices rise during those ten minutes?, the card is declined?, the provider charged, but its answer was lost?, someone holds a room for tonight and pays after the night …)">

<details><summary>Table as text (to search, copy and use the links)</summary>

<!-- title: Edge cases -->
| What if... | Then | Test |
|---|---|---|
| the guest never pays? | The hold expires after ten minutes, and the room is on sale again | `holdsExpireAndReleaseTheirRoom` |
| prices rise during those ten minutes? | The price of the hold counts | `aHoldLocksTheRoomAndPriceAndConfirmingGuaranteesIt` |
| the card is declined? | The booking stays on hold, and another card can confirm it | `aDeclinedCardKeepsTheHold` |
| the provider charged, but its answer was lost? | The charge is undone later. Another card works at once | `anUnansweredPrepaymentIsUndone`, `anotherCardWorksAfterAnUnansweredPayment` |
| someone holds a room for tonight and pays after the night audit? | Too late, that night is over. Nothing is charged | `aHoldForANightThatIsOverExpires` |
| a group needs three rooms and only two are left? | Nothing is held | `groupsAreHeldAllOrNothing` |
| a sold-out request is sent again later with the same key? | A refusal isn't remembered, so it can succeed | `refusedHoldsCanBeRetried` |

</details>

**Changing and cancelling**

<img src="images/tables/FOLLOW-UPS/what-if-then-test.webp" width="860" alt="Table: What if..., Then, Test (the guest cancels exactly 48 hours before arrival?, the provider doesn't answer during a cancellation?, the provider still hasn't confirmed a payment at night?, the mail server is down …)">

<details><summary>Table as text (to search, copy and use the links)</summary>

| What if... | Then | Test |
|---|---|---|
| the guest cancels exactly 48 hours before arrival? | Free. One second later it costs the first night | `cancellationsFollowTheRatePlansPolicy` |
| the provider doesn't answer during a cancellation? | The booking is cancelled, and the payment is sent again | `aCancellationStandsWhenTheProviderDoesNotAnswer` |
| the provider still hasn't confirmed a payment at night? | The report of the night audit says so | `theAuditReportsUnconfirmedPayments` |
| the mail server is down during a cancellation? | The booking is cancelled anyway, and its room is freed once | `aFailingMessageDoesNotFreeTheRoomTwice` |
| the new dates are full? | The booking and the card hold stay as they were | `changingDatesIsAtomic` |
| the guest's own booking makes the new dates look busy? | It isn't counted, so it doesn't raise its own price | `aDateChangeIsNotChargedForItsOwnDemand` |
| the answer to the new card hold is lost? | One hold is left on the card, not two | `anUnansweredDateChangeLeavesOneCardHold` |

</details>

**At the front desk**

<img src="images/tables/FOLLOW-UPS/what-if-then-test-2.webp" width="860" alt="Table: What if..., Then, Test (no room is clean yet?, no Double is free, but a Suite is?, the hotel sold too many rooms and everybody comes?, a guest waits all day and no room is freed?, a guest wants to stay …)">

<details><summary>Table as text (to search, copy and use the links)</summary>

| What if... | Then | Test |
|---|---|---|
| no room is clean yet? | The guest waits, and housekeeping cleans that type first | `arrivingGuestsWaitForTheFirstRoomHousekeepingFinishes` |
| no Double is free, but a Suite is? | Upgrade at the old price, if the Suite is free on every night | `freeUpgradesUseOnlySpareRoomsOfTheBetterType` |
| the hotel sold too many rooms and everybody comes? | The last to arrive goes to another hotel and pays nothing | `theLastArrivalIsRelocatedWhenTheHotelIsOversold` |
| a guest waits all day and no room is freed? | The night audit moves them to the other hotel | `guestsStillWaitingAtTheAuditAreRelocated` |
| a guest wants to stay longer? | Only if a real room is free. The overbooking allowance doesn't count, because this guest is sure to need the room | `extensionsNeedARealRoom` |
| a guest leaves early? | Flexible pays the nights used, at least one. Non-refundable pays for all | `earlyDepartures` |
| the check-out payment gets no answer and the guest then drinks a coffee? | They pay the new total, and the first attempt is undone | `checkOutWorksAfterAnUnansweredPayment` |

</details>

**At night**

<img src="images/tables/FOLLOW-UPS/what-if-then-test-3.webp" width="700" alt="Table: What if..., Then, Test (a guest doesn't come?, a guest should have left but is still there?, someone arrives at 1:30?, a repair takes longer than planned?)">

<details><summary>Table as text (to search, copy and use the links)</summary>

| What if... | Then | Test |
|---|---|---|
| a guest doesn't come? | They pay the first night, or the whole stay if non-refundable | `theNightAuditClosesTheDay` |
| a guest should have left but is still there? | The night is charged and counted as sold | `theNightAuditClosesTheDay` |
| someone arrives at 1:30? | They check in for the night that has begun | `theBusinessDateNotTheClockDecidesTheNight` |
| a repair takes longer than planned? | The audit adds a day | `outOfOrderRooms` |

</details>

**What the model leaves out:**

- Everything is in memory. Old bookings and request keys are never deleted.
- After a payment without an answer, the guest may see two charges on the card for a short time, until the first is given back.
- An upgraded guest who then stays longer pays the higher rate of the better room for the extra nights.
- Card holds never run out here. Real ones do.
- There is one currency and one tax rate.

<a id="2-design-choices-and-their-price"></a>
## 2. <a name="h-02-design-choices-and-their-price"><img src="images/icons/heading/FOLLOW-UPS/02-design-choices-and-their-price.svg" height="36" align="middle" alt="Design choices and their price"></a>

<img src="images/tables/FOLLOW-UPS/design-choices-and-their-price.webp" width="860" alt="Table: Design choices and their price (Count per type and night, One lock per type, Hold, then pay, Undo an unanswered payment, Give group rooms back if one type is full, Overbooking as a fixed percentage, Accessible …)">

<details><summary>Table as text (to search, copy and use the links)</summary>

<!-- title: Design choices and their price -->
| Choice | Instead of | Why | The price |
|---|---|---|---|
| Count per type and night | A calendar per room | A stay fits whenever every night has space | Can't promise room 305 |
| One lock per type | One for the hotel, or one per night | Easy to see that it is right, and types don't wait for each other | All bookings of one type take turns |
| Hold, then pay | Paying first | No paid booking without a room | A hold can block a room for ten minutes |
| Undo an unanswered payment | Asking until the answer comes | The guest can go on at once | Two charges for a short time |
| Give group rooms back if one type is full | Locking all types at once | Never more than one type lock | Others may see a room as taken for a moment |
| Overbooking as a fixed percentage | A forecast per night | Easy to explain | Wrong on unusual nights |
| Accessible rooms are their own type | A wish | A type is promised, a wish isn't | More types to manage |
| The last to arrive must move | The cheapest or shortest booking | Nobody has to leave a room | Not the best choice for income |
| The most urgent room is found when a cleaner asks | A sorted queue | The order changes all day as guests arrive | Looks at all bookings each time |
| Payments under the booking's lock | Outside it, with another state | Simple, and exactly one payment per step | A slow provider blocks this one booking |

</details>

**What it costs to run.** Holding a stay looks at each of its nights once. Search does that for every type and rate. The night audit goes through all bookings; a database would read only those of today.

<a id="3-questions-and-answers"></a>
## 3. <a name="h-03-questions-and-answers"><img src="images/icons/heading/FOLLOW-UPS/03-questions-and-answers.svg" height="36" align="middle" alt="Questions and answers"></a>

### Which design patterns are in here?

- **Facade:** `HotelService` is the one entrance for website, front desk and housekeeping.
- **Strategy:** a hotel chooses its `PricingRule`s and its `RoomAssigner`. `CancellationPolicy` is a strategy made of data: tiers with a penalty each.
- **Chain of rules:** `PricingEngine` passes the rate from one rule to the next. A new idea, such as a discount for early bookers, is one more class.
- **State machine,** in its small form: `BookingStatus.canMoveTo` lists the allowed moves, and `Room` does the same with compare-and-set.
- **Command:** a payment that isn't confirmed is kept as a `Runnable` and run again.

Left out on purpose: a class per booking state. The states differ in a few lines, and a `switch` shows them together.

### How is a price calculated?

Each night on its own, because one stay can mix a Tuesday and a Saturday. The base rate runs through the rules in order: season, weekend, demand, long stay. Then the discount of the rate comes off, and tax is added.

A Double for 100.00 on a Friday costs 120.00 with the weekend rule. If two of three Doubles are already sold, the demand rule adds 10%: 132.00. With 10% tax that is 145.20.

### Why is the tax rounded for each night?

The night audit charges one night at a time. If the tax were rounded on the total, the nights could add up to one cent more or less than the price the guest agreed to.

### Which time zone counts for the 48 hours?

The hotel's. The deadline is 48 hours before 15:00 on the day of arrival in the hotel's zone, wherever the guest is.

### Why sell more rooms than there are?

Some guests never come, and an empty room earns nothing. The hotel sells a few more, based on experience. When everybody does come, sending one guest to another hotel costs less than all the empty nights before.

### When does an upgrade not work?

When the better type has no real room to spare on some night of the stay. Without this check the guest would take the room of someone who paid for it. For the same reason the overbooking allowance isn't used here.

### Which room is cleaned first?

A type with waiting guests comes first, then a type with more arrivals today than clean rooms, then all others. Among equals, the room that has been dirty longest.

### What happens when a room breaks?

It must be empty first. Then one room less is on sale for the nights of the repair. If a night is now sold beyond the rooms, the staff gets a message and can act early. When it comes back, it is cleaned before the next guest.

### How would you let a guest book room 305?

Keep the counts, and add a calendar for each room with its promised stays. Such a booking takes one from the count and blocks the room. `checkIn` gives other guests only rooms without a promise. If the calendar is wrong, a wish is broken, but nothing is oversold.
