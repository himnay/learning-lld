# <span style="color:hsl(339,80%,58%)">Elevator System: follow-up questions</span>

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

<img src="images/tables/FOLLOW-UPS/edge-cases.webp" width="757" alt="Table: Edge cases (the call comes from the floor where a car stands idle?, a car stands there with open doors, but its passengers go the other way?, a passenger presses the floor the car is just passing?, the car is …)">

<details><summary>Table as text (to search, copy and use the links)</summary>

<!-- title: Edge cases -->
| What if... | Then | Test |
|---|---|---|
| the call comes from the floor where a car stands idle? | The doors open at once | `hallCallAtTheIdleCarsFloorOpensDoorsImmediately` |
| a car stands there with open doors, but its passengers go the other way? | The call waits for the return trip | `hallCallAtCurrentFloorDoesNotHijackACarHeadingTheOtherWay` |
| a passenger presses the floor the car is just passing? | Too late to brake; served on the way back | `passengerChoosingTheFloorBeingPassedIsServedOnTheWayBack` |
| the car is overloaded? | The doors stay open until someone steps out | `overloadAndDoorSensorKeepDoorsOpen` |
| someone keeps blocking the door? | `holdDoorsOpen` restarts the door timer each time | `overloadAndDoorSensorKeepDoorsOpen` |
| all cars are full or out of service? | The call is queued and tried again every tick | `callsAreQueuedWhenNoCarCanTakeThemAndServedLater`, `fullCarIsSkippedForHallCalls` |
| a car breaks down with calls waiting? | Its hall calls go to other cars. Its car calls are dropped | `maintenanceHandsPendingHallCallsToAnotherCar` |
| there is a fire alarm? | All calls are dropped, the buttons stop working, and every car parks at the lobby with open doors | `fireRecallSendsEveryCarToTheLobbyWithDoorsOpen` |
| a car doesn't reach the lobby in a fire? | It goes to its own floor nearest to the lobby | `fireRecallStopsAnExpressCarAtItsNearestFloor` |
| nobody serves the requested floor? | The call is refused | `rejectsInvalidInput` |

</details>

**What the model leaves out:**

- A car taken out of service stops where it is, with its doors closed. A real one opens them, or first creeps to the nearest floor.
- A car that has filled up still stops for a hall call it accepted earlier.
- If UP and DOWN are both pressed at the floor where a car turns round, it answers both at once and then follows its remaining stops.
- Someone who presses a button at an open door again and again can hold the car. Real doors start closing slowly after a while and buzz.

<a id="2-design-choices-and-their-price"></a>
## 2. <a name="h-02-design-choices-and-their-price"><img src="images/icons/heading/FOLLOW-UPS/02-design-choices-and-their-price.svg" height="36" align="middle" alt="Design choices and their price"></a>

<img src="images/tables/FOLLOW-UPS/design-choices-and-their-price.webp" width="700" alt="Table: Design choices and their price (The car is fixed when the button is pressed, Time in ticks, An enum and a switch for the car's state, One lock per car, plus one for the controller, Cars are asked one after the …)">

<details><summary>Table as text (to search, copy and use the links)</summary>

<!-- title: Design choices and their price -->
| Choice | Instead of | Why | The price |
|---|---|---|---|
| The car is fixed when the button is pressed | choosing again until a car arrives | Simple, and the display can say which car is coming | A delayed car keeps the call. Checking open calls again now and then would fix it |
| Time in ticks | one sleeping thread per car | Exact, fast tests | Real cars are driven by sensor events |
| An enum and a `switch` for the car's state | one class per state | Few states with little behaviour, all visible in one place | With many special modes, state classes become clearer |
| One lock per car, plus one for the controller | one lock for the building | Cars move independently | Needs a fixed lock order |
| Cars are asked one after the other | freezing all cars while choosing | No pause for the building | An estimate can be a moment old: a slower choice, never a wrong one |
| Listeners are called after unlocking | calling them inside the lock | No deadlock when a listener calls back | The news arrives just after the change |

</details>

For `S` stops, `F` floors and `C` cars, adding a stop or making a move costs O(log S). An estimate costs O(F log S), and a dispatch O(C · F log S). That is nothing for a building; with hundreds of cars, a rough formula would be cheaper.

<a id="3-questions-and-answers"></a>
## 3. <a name="h-03-questions-and-answers"><img src="images/icons/heading/FOLLOW-UPS/03-questions-and-answers.svg" height="36" align="middle" alt="Questions and answers"></a>

**Which design patterns are in here?**

- **Strategy:** `DispatchStrategy` chooses the car, so a building can change the rule without touching the controller.
- **Observer:** displays and tests register an `ElevatorListener`; the car doesn't know them.
- **Facade:** the button panels talk only to `ElevatorController`.
- **State,** in its small form: the enum `ElevatorStatus` and a `switch` in `step()`.

**Can a call wait forever?**
No. A car finishes everything ahead before it turns, so it reaches any stop within about two sweeps, no matter what else is pressed on the way. The only open-ended waits are doors that people hold open and a building with no free car.

**How do you handle the morning rush?**
Send idle cars back to the lobby, give each car a zone (cars 1-2 for the low floors, 3-4 for the high ones), or use destination dispatch. Each is another `DispatchStrategy`, chosen by time of day; parking also needs a small rule for idle cars.

**How would you add destination dispatch?**
A call then carries a destination instead of a direction. The strategy puts people with the same or nearby destinations into one car and tells each person which car to take.

**How would you save energy instead of waiting time?**
Change what the strategy minimises: prefer a car that is already moving the right way, and add a cost for waking an idle car or for a long empty trip.

**How would you add a VIP or service mode?**
Add a status in which the car ignores hall calls and answers only its own panel. Dispatch skips it, as it skips a car in maintenance.

**What if a child presses every button and leaves?**
Clear the car calls when the scale says the car is empty, or let a second press cancel a call.

**What if the power fails or a car is stuck between floors?**
The brakes engage by themselves, and a battery takes the car to the nearest floor. The software only marks the car as out of service.

**Why does `ElevatorSimulation` catch every exception?**
A `ScheduledExecutorService` silently cancels a repeating task after its first uncaught exception. One bad tick would stop every elevator.

**How do you test this without real time?**
Call `step()` by hand and check what people would see: the order in which doors open, the tick at which a car arrives, and an idle building at the end. Only the stress test uses the real ticker.
