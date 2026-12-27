# <span style="color:hsl(339,80%,58%)">Ride-Sharing System: follow-up questions</span>

What an interviewer tends to ask after the explanation in [README.md](README.md). The last column of the first table names the test that shows the answer.

---

<a id="table-of-contents"></a>
## <a name="h-00-table-of-contents"><img src="images/icons/heading/FOLLOW-UPS/00-table-of-contents.svg" height="36" align="middle" alt="Table of contents"></a>

1. [Edge cases](#1-edge-cases)
2. [Prices and surge](#2-prices-and-surge)
3. [Design choices and their price](#3-design-choices-and-their-price)
4. [Questions and answers](#4-questions-and-answers)

---

<a id="1-edge-cases"></a>
## 1. <a name="h-01-edge-cases"><img src="images/icons/heading/FOLLOW-UPS/01-edge-cases.svg" height="36" align="middle" alt="Edge cases"></a>

<img src="images/tables/FOLLOW-UPS/edge-cases.webp" width="671" alt="Table: Edge cases (Matching, the nearest driver stands across a cell border?, nobody is free within 3 km?, nobody comes free in 3 minutes?, a driver has declined once?, a driver's phone was silent for 30 seconds?, …)">

<details><summary>Table as text (to search, copy and use the links)</summary>

<!-- title: Edge cases -->
| What if... | Then | Test |
|---|---|---|
| **Matching** | | |
| the nearest driver stands across a cell border? | Found, because the 8 neighbour cells are searched too | `neighboursCoverCellEdges` |
| nobody is free within 3 km? | The search widens to 6 km, then the ride waits for a driver to come free | `theSearchWidensWhenNobodyIsClose` |
| nobody comes free in 3 minutes? | The ride closes and the hold is released | `ridesWaitForDriversUntilTheMatchingDeadline` |
| a driver has declined once? | They aren't asked again for this ride | `offersGoToOneDriverAtATimeInOrderOfPickupTime` |
| a driver's phone was silent for 30 seconds? | No offers, and the driver goes offline | `outOfOrderAndStalePingsAreIgnored` |
| the phone dies on the way to the pickup? | After 2 minutes another driver gets the ride, at the same price | `aDriverWhoGoesSilentOnTheWayIsReplaced` |
| **Pickup and trip** | | |
| the wrong person gets in? | The trip needs the PIN of the right rider | `theTripStartsOnlyWithTheRidersPin` |
| the driver marks "arrived" from far away? | Refused beyond 250 m | `arrivalNeedsTheDriverAtThePickup` |
| the rider doesn't come? | After 5 minutes the driver may leave, and the rider pays the fee | `driversCanReportANoShowAfterWaiting` |
| the GPS jumps 20 km away for a moment? | A step faster than 150 km/h isn't counted | `aLongerTripIsRepricedFromTheGpsDistance` |
| old GPS points arrive late? | Ignored. A point must be newer than the last one from that phone | `outOfOrderAndStalePingsAreIgnored` |
| **Money** | | |
| the card is declined at the request? | No search and no hold. The same request works with another card | `aDeclinedCardStartsNoSearch` |
| the answer to the hold is lost? | Asking again finds the same hold, because its key is the quote | `aLostAnswerAtTheRequestLeavesOneCardHold` |
| the provider is down during a cancellation? | The ride is cancelled, the driver is free, the fee is taken later | `aCancellationStandsWhenTheProviderDoesNotAnswer` |
| the rider gets out early? | The price for the distance driven. The rest of the hold is released | `endingEarlyCostsLessAndReleasesTheRestOfTheHold` |
| the card declines the extra for a longer trip? | The rider owes it and can't book until it's paid | `aDeclinedExtraChargeBecomesABalanceToSettle` |
| the driver taps "complete" twice? | The same receipt, one charge | `driverRetriesAreIdempotent` |

</details>

**What the model leaves out:**

- The PIN has four digits, and nothing counts wrong tries. A real app would block the trip after a few.
- A driver who goes silent after arriving isn't replaced. The rider can cancel, but may pay the fee.
- If the answer to the hold is lost and the rider then gives up, or books again with a new quote, the first hold stays until the bank drops it.
- A payment the provider refuses for good would be sent again on every tick. In production it would go to a person after some tries.
- Finished rides and request keys stay in memory for ever.

<a id="2-prices-and-surge"></a>
## 2. <a name="h-02-prices-and-surge"><img src="images/icons/heading/FOLLOW-UPS/02-prices-and-surge.svg" height="36" align="middle" alt="Prices and surge"></a>

```
price = max(minimum, (base + km x rate + minutes x rate) x surge) + booking fee
```

**Surge** makes a ride dearer when many people want one, which also brings more drivers. It is measured per zone (a geohash cell of about 4 x 5 km) and ride type: requests in the last 10 minutes, divided by the drivers free now. From 1.5 requests per driver the factor is 1.3, from 2 it is 1.6, and from 3 it is 2.0, the highest. The booking fee isn't surged.

At factor 1.0, the prices for the same Economy quote of 6 km for 11.40 are:

<img src="images/tables/FOLLOW-UPS/at-factor-1-0-the-prices-for-the-same-economy-quot.webp" width="700" alt="Table: Prices for the same 6 km Economy quote of 11.40 at factor 1.0 (ends where quoted, the driver waited 5.5 minutes at the pickup, ends 2 km further, after 8.5 minutes, ends after 3 km and 3 minutes)">

<details><summary>Table as text (to search, copy and use the links)</summary>

<!-- title: Prices for the same 6 km Economy quote of 11.40 at factor 1.0 -->
| The trip | Price | On the card |
|---|---|---|
| ends where quoted | 11.40 | 11.40 from the hold |
| the driver waited 5.5 minutes at the pickup | 11.40 + 0.60 | 11.40 from the hold, 0.60 charged |
| ends 2 km further, after 8.5 minutes | 12.70 | 11.40 from the hold, 1.30 charged |
| ends after 3 km and 3 minutes | 6.60 | 6.60 from the hold, the rest released |

</details>

The first 2 minutes of waiting are free, then each full minute costs 0.20. The factor in the quote is kept, even if the trip is priced again.

<a id="3-design-choices-and-their-price"></a>
## 3. <a name="h-03-design-choices-and-their-price"><img src="images/icons/heading/FOLLOW-UPS/03-design-choices-and-their-price.svg" height="36" align="middle" alt="Design choices and their price"></a>

<img src="images/tables/FOLLOW-UPS/design-choices-and-their-price.webp" width="860" alt="Table: Design choices and their price (Geohash in a sorted map, One offer at a time, Compare-and-set for drivers, A lock per ride, Price fixed in the quote, Hold at the request, Send unanswered payments again, A …)">

<details><summary>Table as text (to search, copy and use the links)</summary>

<!-- title: Design choices and their price -->
| Choice | Instead of | Why | The price |
|---|---|---|---|
| Geohash in a sorted map | a quadtree, or H3 hexagons | A plain text that any database index can search | Cells are rectangles of very different sizes: searching 6 km looks at nine cells of 30 x 20 km. H3 fits circles better |
| One offer at a time | send to many, first one wins | A driver never taps in vain | Up to 15 seconds lost per driver who doesn't answer |
| Compare-and-set for drivers | a lock per driver | Losing rides move on without waiting | The status and the ride id must be one value |
| A lock per ride | compare-and-set there too | Several fields change together | A slow payment provider holds up this one ride |
| Price fixed in the quote | a meter | The rider knows what it costs | The company pays for detours and traffic jams |
| Hold at the request | charge at the end | No trip starts without money for it | Part of the rider's credit is blocked during the ride |
| Send unanswered payments again | refuse to end the ride | The driver can go on working | The receipt says "paid" before the money has arrived |
| A timer that looks at everything each second | one timer per offer | Simple, and running it twice does no harm | At scale, a queue sorted by due time |

</details>

<a id="4-questions-and-answers"></a>
## 4. <a name="h-04-questions-and-answers"><img src="images/icons/heading/FOLLOW-UPS/04-questions-and-answers.svg" height="36" align="middle" alt="Questions and answers"></a>

**Which design patterns are in here?**

- **State machine:** `RideStatus.canMoveTo` for rides. A driver's moves (`reserve`, `accept`, `startTrip`, `finishTrip`) are compare-and-set steps from one state to the next.
- **Strategy:** `DriverRanker`, an interface with one method, so another way to choose drivers is one lambda.
- **Facade:** `RideService` hides matching, prices and payments from the apps.
- **Ports for the outside world:** `PaymentGateway`, `Notifier` and the `Clock` are passed in. That's why the tests can lose an answer or let 3 minutes pass at once.
- **Not the State pattern** with a class per status. The statuses differ in what is allowed next, not in behaviour, so a small table is enough.

**How does the server decide whether a driver is still there, if phone clocks can be wrong?**
It uses two times. The phone's time only puts that phone's points in order. Whether a driver is "fresh" is decided by the server's own clock, when the point came in. Points more than 10 seconds in the future are ignored, or one wrong time stamp would block all later points.

**Why does the timer check the deadlines if `acceptOffer` checks them too?**
`acceptOffer` makes sure a late yes is refused, even if the timer is behind. The timer moves the offers on that nobody answers.

**Is taking the best driver for each ride the best result overall?**
Not always. Ride A may take the only driver near ride B, though A had another one a minute further away. Collecting requests for two seconds and solving them together (an assignment problem) is better in busy areas. In quiet areas it only adds waiting.

**How would you add shared rides?**
The driver's state would hold a list of stops instead of one ride id. A second rider is offered if the detour for the first stays small, for example under 10 minutes.

**How would you add scheduled rides?**
Store the ride with its pickup time, and start the search some minutes before. Take the hold then too, because banks drop holds after some days.

**What would you leave out in a 45-minute interview?**
Surge, ratings, the GPS distance and the extra charge. Keep the quote, one offer at a time, the reservation of the driver and the ride's states.
