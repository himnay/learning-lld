# <span style="color:hsl(201,80%,58%)">Elevator System</span>

Design the controller for a group of elevators: people press buttons, and the system decides which car comes and in which order each car stops.

**The design in one breath:** each car follows a simple rule called LOOK: keep going while there is a stop ahead, then turn round. When someone presses a landing button, the controller asks every car "when would you get here?" and picks the earliest. Each car has its own lock, so buttons and movement never corrupt each other.

This page is the explanation you can give aloud. The questions that usually come next are in [FOLLOW-UPS.md](FOLLOW-UPS.md).

---

<a id="table-of-contents"></a>
## <a name="h-00-table-of-contents"><img src="images/icons/heading/README/00-table-of-contents.svg" height="36" align="middle" alt="Table of contents"></a>

1. [Requirements](#1-requirements)
2. [The main objects](#2-the-main-objects)
3. [The decisions that matter](#3-the-decisions-that-matter)
4. [How a request flows](#4-how-a-request-flows)
5. [When two users act at once](#5-when-two-users-act-at-once)
6. [What changes at scale](#6-what-changes-at-scale)
7. [Run it](#7-run-it)

---

<a id="1-requirements"></a>
## 1. <a name="h-01-requirements"><img src="images/icons/heading/README/01-requirements.svg" height="36" align="middle" alt="Requirements"></a>

There are two kinds of button, and the whole design rests on the difference:

- a **hall call** comes from a landing: "I am on floor 5 and want to go UP". The system chooses the car.
- a **car call** comes from inside a car: "take me to floor 9". The car is already fixed.

The system must:

- serve every call, however many new ones arrive;
- not stop for someone who wants to go down while the car is on its way up;
- treat ten presses of a lit button as one call;
- skip full cars, and keep the doors open while a car is overloaded or something blocks the door;
- pass a broken car's hall calls to another car;
- on a fire alarm, send every car to the lobby and leave its doors open.

Assumptions to agree on first: a landing has only UP and DOWN buttons, so the destination is unknown until the passenger is inside. A car may serve only some floors (an express car). Motors, acceleration and several separate groups of cars are out of scope.

<a id="2-the-main-objects"></a>
## 2. <a name="h-02-the-main-objects"><img src="images/icons/heading/README/02-the-main-objects.svg" height="36" align="middle" alt="The main objects"></a>

```mermaid
classDiagram
    class ElevatorController {
        -List~ElevatorCar~ cars
        -Deque~HallCall~ unassigned
        +requestElevator(floor, direction) Optional~ElevatorCar~
        +selectFloor(carId, floor)
        +step()
        +takeOutOfService(carId)
        +activateFireRecall(lobbyFloor)
    }
    class DispatchStrategy {
        <<interface>>
        +select(candidates, call) Optional~ElevatorCar~
    }
    class ElevatorCar {
        -ElevatorStatus status
        -Set~HallCall~ pendingHallCalls
        -int load
        +assignHallCall(call)
        +addCarCall(floor)
        +estimateTicksTo(call) int
        +step()
    }
    class LookStops {
        -int floor
        -Direction direction
        -NavigableSet~Integer~ upStops
        -NavigableSet~Integer~ downStops
        +tick() TickResult
        +copy() LookStops
    }
    ElevatorController --> DispatchStrategy : asks which car
    ElevatorController o-- ElevatorCar
    ElevatorCar *-- LookStops
    DispatchStrategy <|.. EtaDispatchStrategy
    DispatchStrategy <|.. RoundRobinStrategy
```

- `ElevatorController` is the building. It chooses a car for each hall call and remembers calls that no car can take yet.
- `ElevatorCar` is one car: doors, load, and a lock around all of it.
- `LookStops` only answers "where next, and do I stop here?". It knows nothing about locks, doors or passengers.
- `DispatchStrategy` picks the car. `EtaDispatchStrategy` is the real one; `RoundRobinStrategy` ignores positions and is there for contrast.

Two helpers stand outside the diagram. `ElevatorSimulation` calls `step()` on a timer, and `ElevatorListener` tells floor displays what happened.

Time moves in **ticks**. One `step()` moves a car by one floor or counts down its door timer. That makes every run repeatable, so the tests can check exact stop orders and arrival times.

<a id="3-the-decisions-that-matter"></a>
## 3. <a name="h-03-the-decisions-that-matter"><img src="images/icons/heading/README/03-the-decisions-that-matter.svg" height="36" align="middle" alt="The decisions that matter"></a>

### In which order does a car stop? LOOK

A car keeps going while there is any stop ahead of it, and turns round when there is none. It holds two sorted sets:

- `upStops`: floors to stop at on the way up. These are car calls above the car and UP hall calls.
- `downStops`: floors to stop at on the way down. These are car calls below the car and DOWN hall calls.

Going up, the car stops at a floor if it is in `upStops`, or if it is in `downStops` and nothing is above. The second case is the turning point: the car went up only to fetch someone who wants to go down. Going down is the mirror image.

Example: a car on its way from 0 to 9 gets a DOWN call from floor 5. It passes 5, stops at 9, and stops at 5 on the way back. An UP call from 5 would have been picked up on the way.

| Rule | Why not |
|---|---|
| First come, first served | The car zig-zags through the building |
| Nearest stop first | Someone far away can wait forever |
| SCAN: always sweep to the top and bottom | Travels to empty floors |
| **LOOK**: sweep only to the last stop | Used here: no wasted travel, and each stop is reached within about two sweeps |

### Which car answers a hall call? The one that would arrive first

Distance is a poor guide. A car two floors away that is leaving with five stops ahead loses to an idle car six floors away.

So `estimateTicksTo(call)` tries it out: the car copies its `LookStops`, adds the call to the copy, and runs `tick()` until the call is served, counting floors and door time. The real car moves with the same `tick()`, so there is no second formula that could disagree with it. The test `estimatedArrivalMatchesActualArrival` checks that both give the same number.

The estimate is exact only if nothing changes. New calls and blocked doors make the car later, and the call stays with the car first chosen.

<a id="4-how-a-request-flows"></a>
## 4. <a name="h-04-how-a-request-flows"><img src="images/icons/heading/README/04-how-a-request-flows.svg" height="36" align="middle" alt="How a request flows"></a>

Car A is at floor 3 on its way up to 10. Car B is idle at floor 9. Someone on floor 5 presses UP.

```mermaid
sequenceDiagram
    actor P as Passenger
    participant C as ElevatorController
    participant S as EtaDispatchStrategy
    participant A as Car A
    participant B as Car B
    P->>C: requestElevator(5, UP)
    Note over C: no car has this call yet
    C->>S: select([A, B], 5 UP)
    S->>A: estimateTicksTo(5 UP)
    A-->>S: 2
    S->>B: estimateTicksTo(5 UP)
    B-->>S: 4
    S-->>C: A
    C->>A: assignHallCall(5 UP)
    C-->>P: car A is coming
    loop each tick, until A is at floor 5
        C->>A: step()
    end
    A-->>P: onDoorsOpened(A, 5)
    P->>C: selectFloor(A, 8)
    C->>A: addCarCall(8)
```

If no car can take the call, because all are full or out of service, it goes into `unassigned` and is tried again after every tick.

`step()` does something different in each state of the car:

```mermaid
stateDiagram-v2
    [*] --> IDLE
    IDLE --> MOVING : a stop above or below
    IDLE --> DOORS_OPEN : call at this floor
    MOVING --> DOORS_OPEN : reached a stop
    DOORS_OPEN --> IDLE : door time is over
    IDLE --> MAINTENANCE : takeOutOfService
    MOVING --> MAINTENANCE : takeOutOfService
    DOORS_OPEN --> MAINTENANCE : takeOutOfService
    MAINTENANCE --> IDLE : returnToService
```

`MOVING` stands for the two values `MOVING_UP` and `MOVING_DOWN`. Doors open only from `IDLE` or on reaching a stop, and no path leads from `DOORS_OPEN` straight to `MOVING`. An overloaded car, a blocked door or a fire recall at the lobby simply keeps the car in `DOORS_OPEN`.

<a id="5-when-two-users-act-at-once"></a>
## 5. <a name="h-05-when-two-users-act-at-once"><img src="images/icons/heading/README/05-when-two-users-act-at-once.svg" height="36" align="middle" alt="When two users act at once"></a>

Buttons are pressed on many threads while the ticker moves the cars.

- **One car, several threads.** Every method of `ElevatorCar` that touches its state takes that car's lock. A press happens before or after a move, never halfway through.
- **Two people press the same landing button.** `requestElevator` is `synchronized`. The second press finds the call already pending and gets the same car back.
- **The chosen car breaks down between "2 ticks" and "you take it".** `assignHallCall` checks again under the car's lock and refuses. The controller drops that car from the list and asks for the next best.
- **Deadlock.** Locks are always taken in the order controller, then car. Listeners are called after the car's lock is released, so a listener may call the controller safely.

`concurrentButtonPressesWhileRunningAreAllServed` proves it: 60 virtual threads press buttons while the ticker runs every millisecond. Every requested floor gets its doors opened, and the building ends idle.

<a id="6-what-changes-at-scale"></a>
## 6. <a name="h-06-what-changes-at-scale"><img src="images/icons/heading/README/06-what-changes-at-scale.svg" height="36" align="middle" alt="What changes at scale"></a>

An elevator is a safety system in a building, not a web service, so "scale" means taller buildings and real hardware:

- **Events instead of ticks.** Floor sensors, door sensors and scales report what happened, and the car sends commands to the motor and doors. The LOOK decisions stay the same.
- **Safety in hardware.** Doors that can't open while moving, and the brakes, never depend on this software.
- **No single point of failure.** Each car has its own controller and keeps serving its car calls if the group controller dies. A standby takes over the hall calls.
- **Destination dispatch.** In a tall building, passengers enter their floor in the lobby, and people going to the same floor share a car. That cuts the stops per trip and beats LOOK at rush hour.
- **Zones.** Some cars serve only the upper floors. `servesFloor` already covers this.

<a id="7-run-it"></a>
## 7. <a name="h-07-run-it"><img src="images/icons/heading/README/07-run-it.svg" height="36" align="middle" alt="Run it"></a>

From the repository root:

```bash
mvn -pl elevator-system verify                      # build and test
mvn -q -pl elevator-system compile exec:java        # demo: 3 cars, 16 floors, one breakdown
```

Start reading at `LookStops.tick()`, then `ElevatorCar.step()`, then `ElevatorController.requestElevator()`. In an interview, write them in the same order: LOOK is the part you can't leave out.
