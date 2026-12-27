# <span style="color:hsl(339,80%,58%)">Airline Reservation System: follow-up questions</span>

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

**Fares and search**

<img src="images/tables/FOLLOW-UPS/edge-cases.webp" width="860" alt="Table: Edge cases (someone buys the most expensive class?, a cheap class has seats, but the flight leaves in 13 days?, the price rose after the search?, the second flight leaves 30 minutes after the first lands?, a …)">

<details><summary>Table as text (to search, copy and use the links)</summary>

<!-- title: Edge cases -->
| What if... | Then | Test |
|---|---|---|
| someone buys the most expensive class? | It takes a seat from the limits of its own class and those above. When few seats are left, the cheap classes close too | `fareClassesAreNested` |
| a cheap class has seats, but the flight leaves in 13 days? | Q is closed, 14 days ahead is the rule | `advancePurchaseClosesCheapClasses` |
| the price rose after the search? | Refused with the new price. The traveller can accept it with the same key | `aPriceRiseIsRefusedUntilAccepted` |
| the second flight leaves 30 minutes after the first lands? | Not offered if the airport needs 50 minutes to change planes | `connectionsRespectTheirLimits`, `aTripMustConnect` |
| a flight crosses the date line? | It may land "before" it left in local time. All rules compare instants, so nothing breaks | `timesAreInstantsAcrossTimeZones` |

</details>

**Payment and refunds**

<img src="images/tables/FOLLOW-UPS/what-if-then-test.webp" width="860" alt="Table: What if..., Then, Test (the provider charged, but its answer was lost?, the approval arrives after check-in has closed?, the provider doesn't answer a refund?, the airline cancels the flight during the …)">

<details><summary>Table as text (to search, copy and use the links)</summary>

| What if... | Then | Test |
|---|---|---|
| the provider charged, but its answer was lost? | The same key is sent again, and the provider repeats its first answer. One charge | `anUnansweredPaymentIsRetriedWithTheSameKey` |
| the approval arrives after check-in has closed? | The traveller can't fly any more: the booking expires and the charge is refunded | `aPaymentConfirmedTooLateIsRefunded` |
| the provider doesn't answer a refund? | It stays owed, and the next sweep sends it again with the same key | `anUnansweredRefundIsSentAgain`, `aFailedRefundDoesNotStrandTheOthers` |
| the airline cancels the flight during the payment? | Moved and ticketed on another flight, or refunded | `aCancellationDuringPaymentMovesTheTripOrRefunds` |
| the traveller cancels a cheap ticket? | Everything back within 24 hours of booking, if the trip is at least 7 days away. After that only the taxes | `refundsFollowTheFareRules` |
| the traveller cancels just after the airline did? | Everything back for the whole trip, whatever the fare | `cancellingACancelledFlightRefundsEverything` |
| the trip has been flown? | It can't be cancelled | `aFlownTripCannotBeCancelled` |

</details>

**People and seats**

<img src="images/tables/FOLLOW-UPS/what-if-then-test-2.webp" width="700" alt="Table: What if..., Then, Test (a baby turns two during the trip?, the aircraft may carry two babies and a third wants to come?, a child, or an adult with a baby, picks an exit row?, a new aircraft turns someone's row …)">

<details><summary>Table as text (to search, copy and use the links)</summary>

| What if... | Then | Test |
|---|---|---|
| a baby turns two during the trip? | On the lap on the way out, a child's fare and a seat on the way home | `anInfantWhoTurnsTwoNeedsASeatHome` |
| the aircraft may carry two babies and a third wants to come? | Refused, even if there are seats | `lapInfantsCountAgainstTheInfantLimit` |
| a child, or an adult with a baby, picks an exit row? | Refused | `seatSelectionFollowsTheRules` |
| a new aircraft turns someone's row into an exit row? | The seat is taken back. Whoever has checked in gets a new one at once | `aNewExitRowGivesUpItsSeats` |
| a family has no seats at check-in? | Side by side if possible, then in one row, then wherever there is room | `seatsGoSideBySideWhenTheyCan`, `checkInSeatsTheFamilyTogether` |

</details>

**Waitlist, gate and disruptions**

<img src="images/tables/FOLLOW-UPS/what-if-then-test-3.webp" width="860" alt="Table: What if..., Then, Test (two people wait for the same class?, someone waits for a trip of two flights and only one has room?, the class a traveller waits for stops selling?, a passenger misses the first …)">

<details><summary>Table as text (to search, copy and use the links)</summary>

| What if... | Then | Test |
|---|---|---|
| two people wait for the same class? | The higher status first, then whoever asked first. The winner has 24 hours to pay | `theWaitlistClearsBestStatusFirst` |
| someone waits for a trip of two flights and only one has room? | Nothing is sold until both have room | `aWaitlistedConnectionClearsOnlyWhenEveryFlightHasRoom` |
| the class a traveller waits for stops selling? | The request ends, and the traveller is told | `aWaitlistRequestEndsWhenItsClassStopsSelling` |
| a passenger misses the first flight? | The later flights are given up, and their seats go to the waitlist | `noShowsLoseTheirOnwardFlights` |
| someone is refused at the gate and there is no later flight? | All money back, and the compensation | `deniedWithNoLaterFlightIsRefunded` |
| the first of two flights is cancelled? | The rest of the journey is planned again. The second flight may stay, with its seat and check-in, even if it is full | `rebookingKeepsAFullOnwardFlight` |
| the outbound flight of a round trip is cancelled? | Only the way out is replaced | `aRoundTripKeepsItsReturn` |
| a smaller aircraft has too few seats? | Nobody is taken off days early. The gate settles it, after those who don't turn up | `aSmallerAircraftTakesAwaySeats` |

</details>

**What the model leaves out:**

- Everything is in memory. Finished bookings and request keys are never deleted.
- A payment that stays unanswered holds its seats until the provider is back. A real system stops asking after a few tries and lets someone look at it.
- Between a seat coming free and the waitlist being served, a new buyer can take it.
- A ticket the airline has moved to another flight follows its old refund rule if the traveller then cancels. Many airlines refund it in full.
- Compensation and vouchers are recorded on the booking, but not paid out.
- At the gate, seated passengers are not asked to swap. A child can be left without a seat while only exit rows are free.
- There is one currency.

<a id="2-design-choices-and-their-price"></a>
## 2. <a name="h-02-design-choices-and-their-price"><img src="images/icons/heading/FOLLOW-UPS/02-design-choices-and-their-price.svg" height="36" align="middle" alt="Design choices and their price"></a>

<img src="images/tables/FOLLOW-UPS/design-choices-and-their-price.webp" width="860" alt="Table: Design choices and their price (One lock per flight and one per booking, Hold for 20 minutes, Nested limits, One class for the whole party, No lock while the card is charged, Keep the seats if the provider is …)">

<details><summary>Table as text (to search, copy and use the links)</summary>

<!-- title: Design choices and their price -->
| Choice | Instead of | Why | The price |
|---|---|---|---|
| One lock per flight and one per booking | One lock for everything, or versions with retry | Flights sell in parallel, and "all or none" is easy to see | Locks must always be taken in the same order |
| Hold for 20 minutes | Paying first, or long holds | Time to pay without losing the seat | Bots can block seats. Real sites limit holds per person and card |
| Nested limits | A separate number of seats per class | A higher fare is never refused while a lower one is sold | It is only as good as the limits |
| One class for the whole party | Splitting the party over classes | One fare and one set of rules | Two people pay K although one Q seat is left |
| No lock while the card is charged | Keeping the lock | A slow provider blocks nobody | One more state, and the answer can come too late |
| Keep the seats if the provider is silent | Letting them go, or assuming "no" | Exactly one charge, and no paid trip is lost | The seats are blocked while the provider is down |
| Waitlist: skip a party that is too big | Strict order | Seats don't stay empty | A small party can pass a bigger one |
| Rebook the best customers first | The best plan for everyone together | Simple and easy to explain | A family may be refunded, and a single traveller behind them still fits |
| Whole bookings at the gate | Single passengers | Families are never split | A big party can be refused together |
| Seats are optional until check-in | Choosing when booking | Fewer seats to move when the aircraft changes | Whoever checks in late gets what is left |

</details>

**What it costs to run.** Booking looks at each class of each flight once. Search follows every flight that connects, which grows quickly with each stop, so it ends after two. Closing the gate goes through the bookings of one flight. The sweeper goes through all bookings; a database would use an index on `holdUntil`.

<a id="3-questions-and-answers"></a>
## 3. <a name="h-03-questions-and-answers"><img src="images/icons/heading/FOLLOW-UPS/03-questions-and-answers.svg" height="36" align="middle" alt="Questions and answers"></a>

### Which design patterns are in here?

- **Facade:** `ReservationService`, `DepartureControl` and `DisruptionService` give travellers, the airport and operations one simple entrance each.
- **Strategy:** `SeatRule` lets one search serve normal sales, the waitlist and rebooking. `OverbookingPolicy` can differ per flight.
- **State machine:** each change checks `BookingStatus`, `CouponStatus` or `FlightStatus` first, so paying twice or closing a gate twice is refused or harmless.
- **Builder and factory methods:** `AircraftType.builder()` describes a seat map row by row. `Segment.priced` and `Segment.rebooked` are the two ways a segment comes into being.

### Why can't two operations wait for each other forever?

Because everybody takes locks in the same order: bookings by their locator, then flights by their id, and never a booking while holding a flight. Two threads can only block each other forever if each holds what the other wants, and with one order that can't happen. Work that starts from a flight, like closing the gate, needs the bookings first. So it reads the passenger list, releases the flight, and then locks in the usual order.

### How do you choose the number of extra seats?

Treat each passenger as a coin that shows "comes" nine times out of ten. The number who come then follows a binomial distribution. `OverbookingPolicy.binomial` raises the number of seats sold until the chance of too many passengers would pass the limit:

<img src="images/tables/FOLLOW-UPS/how-do-you-choose-the-number-of-extra-seats.webp" width="700" alt="Table: How do you choose the number of extra seats? (16, 30, 180)">

<details><summary>Table as text (to search, copy and use the links)</summary>

<!-- title: How do you choose the number of extra seats? -->
| Seats | Sells | Chance of too many | With one more |
|---|---|---|---|
| 16 | 16 | 0% | 16.7% |
| 30 | 31 | 3.8% | 15.6% |
| 180 | 193 | 4.5% | 7.3% |

</details>

A big plane can sell more, because the share of people who turn up varies less. Groups come or stay away together, which this model doesn't see.

### Who is refused at the gate, and what do they get?

Parties without a seat are ordered by status, then by the fare they paid, then by who checked in first. The last one is refused. The compensation follows the style of the European rule (EU 261/2004): 250.00 up to 1,500 km, 400.00 up to 3,500 km and 600.00 beyond that. It is halved if the new flight arrives within 2, 3 or 4 hours of the old one. Volunteers get a fixed voucher of 300.00.

### Why do passengers from a cancelled flight get seats that a normal sale would refuse?

They have paid, and the airline let them down. So `SeatRule.protection` offers any empty seat, whatever the limits of the classes say. But it counts real seats only, not the extra ones of overbooking, or the next gate would have the same problem.

### How does the search know which flights connect?

`FlightCatalog` keeps the departures of each airport sorted by time. After a flight lands, the search asks for departures between "landing plus the time to change planes" and "landing plus six hours". It stops after two stops, after 36 hours, or at an airport it has already seen. A full flight is dropped as soon as it is reached, with everything behind it.

### Which trips do you show first?

The cheapest first. `ConnectionSearch.bestOptions` can also drop every trip that another one beats: at least as cheap, as fast and with as few stops, and better in one of them. What is left are the real choices: the cheap one with a long wait, the direct one that costs more. Nobody has to decide how much an hour is worth.

### Why does missing the first flight cancel the rest?

Someone who isn't in Chicago can't take the flight from Chicago, so the seat can go to somebody else. The return flight is cancelled too. That is the usual rule, and it stops people from buying a cheap longer trip and using only part of it.

### How would you let a traveller change the flight?

Like `rebook`, but with the normal sale rule and a price. Hold the new seats while keeping the old ones, charge the difference, and release the old seats only after the payment. If the card is declined, the traveller still has the original flights.

### How are booking codes and ticket numbers made?

A booking code has six random characters from an alphabet without I, L, O, 0 and 1, so nobody misreads it. That gives about 887 million codes. Real sites also ask for the last name, because a code alone could be guessed. A ticket number ends with a check digit, the serial number modulo 7, which catches most typing mistakes.
