# <span style="color:hsl(339,80%,58%)">Parking Lot System: follow-up questions</span>

What an interviewer tends to ask after the explanation in [README.md](README.md). The last column of the first table names the test that shows the answer.

---

<a id="table-of-contents"></a>
## <a name="h-00-table-of-contents"><img src="images/icons/heading/FOLLOW-UPS/00-table-of-contents.svg" height="36" align="middle" alt="Table of contents"></a>

1. [Edge cases](#1-edge-cases)
2. [Design choices and their price](#2-design-choices-and-their-price)
3. [Questions and answers](#3-questions-and-answers)

---

<a id="1-edge-cases"></a>
## 1. <a name="h-01-edge-cases"><img src="images/icons/heading/FOLLOW-UPS/01-edge-cases.svg" height="36" align="middle" alt="Edge cases"></a>

<img src="images/tables/FOLLOW-UPS/edge-cases.webp" width="822" alt="Table: Edge cases (all small bays are taken?, only compact bays are free and a truck comes?, a car with the same plate is already inside?, the driver presses &quot;pay&quot; twice?, the card is declined?, the card provider …)">

<details><summary>Table as text (to search, copy and use the links)</summary>

<!-- title: Edge cases -->
| What if... | Then | Test |
|---|---|---|
| all small bays are taken? | A motorcycle gets the next larger one | `motorcycleTakesSmallestFittingSpotFirst` |
| only compact bays are free and a truck comes? | It is turned away | `truckIsRejectedWhenNoLargeSpotIsFree` |
| a car with the same plate is already inside? | Refused. Plates are compared without case and outer spaces | `sameVehicleCannotEnterTwice` |
| the driver presses "pay" twice? | One charge, the same receipt | `checkoutChargesPerStartedHourAndIsIdempotent` |
| the card is declined? | The ticket is active again, and another card or cash works | `declinedPaymentKeepsTicketActiveSoDriverCanRetry` |
| the card provider doesn't answer, and the driver wants to pay cash? | The card charge is sent again first. If it went through, that is the receipt | `anUnansweredChargeIsNotTakenTwice` |
| the ticket is lost? | The car is found by its plate and pays the normal fee, but at least 500.00 | `lostTicketPaysAtLeastTheFlatPenalty` |
| prices change while cars are inside? | They pay the prices from their entry | `tariffChangeOnlyAffectsCarsThatEnterAfterIt` |
| a bay needs repair while a car is in it? | The car stays. When it leaves, the bay doesn't become free | `outOfServiceSpotIsSkippedUntilRepaired` |
| a car stays for 26 hours? | 10 hours for the first day, plus 2 | `appliesDailyCapPerTwentyFourHourBlock` |
| the driver turns around within 10 minutes? | Free, and the card provider isn't asked | `staysWithinGracePeriodAreFree` |
| the clocks change at night? | Nothing happens. All times are `Instant`s, not local time | |

</details>

**What the model leaves out:**

- With surge pricing, the price can change between `quote` and `checkout`, because other cars leave or a new hour starts. A real exit would hold the shown price for a few minutes.
- When one plate is scanned at two gates, the loser holds a bay for a moment. If it was the last one, a third car could be turned away just then.
- Paid tickets stay in memory for ever.

<a id="2-design-choices-and-their-price"></a>
## 2. <a name="h-02-design-choices-and-their-price"><img src="images/icons/heading/FOLLOW-UPS/02-design-choices-and-their-price.svg" height="36" align="middle" alt="Design choices and their price"></a>

<img src="images/tables/FOLLOW-UPS/design-choices-and-their-price.webp" width="860" alt="Table: Design choices and their price (A sorted set of free bays per floor and size, Counters next to the sets, The system assigns a bay, A claimed bay is given back if the plate is already inside, Send the …)">

<details><summary>Table as text (to search, copy and use the links)</summary>

<!-- title: Design choices and their price -->
| Choice | Instead of | Why | The price |
|---|---|---|---|
| A sorted set of free bays per floor and size | one lock around `park` | Gates don't wait for each other | Harder to explain. For one small lot, use the lock |
| Counters next to the sets | counting the set | Counting a skip list walks through all of it | Two things to keep in step. The counter changes only when the set really did |
| The system assigns a bay | drivers park anywhere, the gate only counts | Can keep large bays for trucks, and can find a car | Needs signs, and sensors for those who don't follow them |
| A claimed bay is given back if the plate is already inside | lock the plate first | No second lock | The bay is taken for a moment |
| Send the unanswered charge again | cancel it and start over | The provider needs only one call, `pay` | While the provider is down, the driver can't pay in another way. An attendant has to open the barrier |
| `BigDecimal` with two decimals | `double` | 0.1 + 0.2 is not 0.3 in a `double` | None |

</details>

`LeastOccupiedFloorStrategy` is the second allocation rule. It spreads cars over the floors, so the ground floor doesn't jam.

<a id="3-questions-and-answers"></a>
## 3. <a name="h-03-questions-and-answers"><img src="images/icons/heading/FOLLOW-UPS/03-questions-and-answers.svg" height="36" align="middle" alt="Questions and answers"></a>

**Which design patterns are in here?**

- **Strategy:** `SpotAllocationStrategy`, `PricingStrategy` and `PaymentProcessor`, the three rules that differ between lots.
- **Decorator:** `SurgePricingDecorator` wraps any price list. A weekend price or a member discount would work the same way.
- **Observer:** `ParkingEventListener`, used by `DisplayBoard`. An error in a listener is logged and doesn't stop the gate.
- **Builder:** `ParkingLot.builder(...)`, because most of the parts have a sensible default.
- **Not a singleton**, though many sample answers use one. A second lot, or a second test, would share its state.

**`pollFirst()` is atomic. Why does the bay also check who is in it?**
Bays go back on the list after an exit and after a repair. If a bay ever got there by mistake, `tryOccupy` would still refuse the second car. And `release` checks the vehicle, so an exit can't free someone else's bay.

**Why not a `PriorityQueue` for the free bays?**
It isn't safe for several threads. `PriorityBlockingQueue` is, but every gate waits for its one lock, and taking out a particular bay for a repair means looking through the whole queue. The skip list is sorted, and both steps are quick.

**Why isn't a declined payment remembered under the key?**
The key is the ticket id. If the provider stored "declined", a second card could never pay for this ticket.

**How would you add reservations?**
A reserved bay leaves the free list, just like a claimed one, and belongs to the plate that booked it. A timer puts it back if nobody comes.

**How would you add monthly passes, or a discount from a shop?**
As further decorators around the price list. `ParkingLot` doesn't change.

**How would you charge for electricity?**
As a separate session with its own meter, added to the receipt. Time and energy are different prices.

**What would you leave out for one gate and 50 bays?**
The sorted sets, the price versions and the decorator. A list, a `synchronized` method and one hourly rate do the job.
