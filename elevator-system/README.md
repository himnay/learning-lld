# Elevator System

> Design the controller for a bank of elevators: landing buttons (hall calls), buttons inside each car (car calls), a scheduling algorithm per car, a dispatcher that picks the best car, and safety modes (overload, door obstruction, maintenance, fire recall).

The interviewer looks for three things: a correct **per-car scheduling algorithm** (SCAN/LOOK), a **dispatch strategy** better than "closest car", and a clean answer to **concurrency** (buttons pressed from many threads while cars move).

---

## Table of Contents

1. [Problem Statement](#1-problem-statement)
2. [Clarifying Questions](#2-clarifying-questions)
3. [Requirements](#3-requirements)
4. [Use Case Diagram](#4-use-case-diagram)
5. [Core Entities](#5-core-entities)
6. [Class Diagram](#6-class-diagram)
7. [Sequence Diagram: Hall Call](#7-sequence-diagram-hall-call)
8. [State Machine Diagrams](#8-state-machine-diagrams)
9. [Activity Diagram: One Tick of LOOK](#9-activity-diagram-one-tick-of-look)
10. [Data Flow Diagram: Calls to Stops](#10-data-flow-diagram-calls-to-stops)
11. [Scheduling and Dispatch Algorithms](#11-scheduling-and-dispatch-algorithms)
12. [Design Patterns, Principles and Best Practices](#12-design-patterns-principles-and-best-practices)
13. [Concurrency and Thread Safety](#13-concurrency-and-thread-safety)
14. [Edge Cases and Cross-Questions](#14-edge-cases-and-cross-questions)
15. [Going to Production](#15-going-to-production)
16. [Design Decisions and Trade-offs](#16-design-decisions-and-trade-offs)
17. [Interview Q&A](#17-interview-qa)
    - [Q1. Why LOOK and not FCFS, SSTF or SCAN?](#q1-why-look-and-not-fcfs-sstf-or-scan)
    - [Q2. Can a request starve under LOOK?](#q2-can-a-request-starve-under-look)
    - [Q3. How do two `TreeSet`s implement LOOK?](#q3-how-do-two-treesets-implement-look)
    - [Q4. Why doesn't a car going up to 9 stop at 5 for a DOWN call?](#q4-why-doesnt-a-car-going-up-to-9-stop-at-5-for-a-down-call)
    - [Q5. Why simulate the car to compute an ETA instead of using a distance formula?](#q5-why-simulate-the-car-to-compute-an-eta-instead-of-using-a-distance-formula)
    - [Q6. The chosen car goes into maintenance right after it was scored. What happens?](#q6-the-chosen-car-goes-into-maintenance-right-after-it-was-scored-what-happens)
    - [Q7. How would you implement destination dispatch?](#q7-how-would-you-implement-destination-dispatch)
    - [Q8. How do you handle the morning rush?](#q8-how-do-you-handle-the-morning-rush)
    - [Q9. How would you optimise for energy instead of waiting time?](#q9-how-would-you-optimise-for-energy-instead-of-waiting-time)
    - [Q10. Buttons are pressed while the ticker moves the cars. How do you keep state consistent?](#q10-buttons-are-pressed-while-the-ticker-moves-the-cars-how-do-you-keep-state-consistent)
    - [Q11. Why simulate time with ticks?](#q11-why-simulate-time-with-ticks)
    - [Q12. Why an enum with a switch instead of the State pattern?](#q12-why-an-enum-with-a-switch-instead-of-the-state-pattern)
    - [Q13. What changes for a 100-floor building?](#q13-what-changes-for-a-100-floor-building)
    - [Q14. How would you add a VIP or service mode?](#q14-how-would-you-add-a-vip-or-service-mode)
    - [Q15. The group controller crashes. Do the elevators stop?](#q15-the-group-controller-crashes-do-the-elevators-stop)
    - [Q16. How do you test elevator logic without real time?](#q16-how-do-you-test-elevator-logic-without-real-time)
18. [Complexity](#18-complexity)
19. [Interview Plan (60-90 min)](#19-interview-plan-60-90-min)
20. [Project Structure and How to Run](#20-project-structure-and-how-to-run)

---

## 1. Problem Statement

A building has floors `0..N` and several elevator cars. On each landing there are UP/DOWN buttons; inside each car there is a button per floor. The system decides which car answers each landing call and in which order each car visits its stops, while handling capacity limits, door safety, cars going out of service and fire emergencies.

## 2. Clarifying Questions

| Question | Assumption |
|---|---|
| How many cars and floors? Do all cars serve all floors? | Configurable; a car may serve a floor range (express cars). |
| Is time continuous? | Modelled as discrete ticks: one floor per tick, doors open for N ticks. Deterministic and testable. |
| Do we know passengers' destinations at the landing? | No (classic two-button landing). Destination dispatch is an extension. |
| Capacity? | Load counter per car; full cars are skipped; overload keeps doors open. |
| Failure modes? | Maintenance mode, door obstruction, fire-service recall. |
| What if no car can take a call? | Queue it and retry every tick. |

## 3. Requirements

**Functional**
- Hall calls (floor + direction) and car calls (destination).
- Per-car scheduling with LOOK; never pick up a passenger going the opposite way mid-sweep.
- Dispatcher chooses the car with the lowest estimated arrival time.
- Duplicate button presses are idempotent.
- Maintenance mode re-dispatches the car's calls; fire recall sends all cars to the lobby.
- Overload and door-obstruction handling.

**Non-functional**
- Thread-safe: buttons pressed from any thread while the ticker moves cars.
- No starvation: every call is served within a bounded time.
- Deterministic and testable; algorithms are swappable (Strategy).

**Out of scope:** motor control physics, acceleration profiles, multiple banks with sky lobbies.

## 4. Use Case Diagram

```mermaid
flowchart LR
    passenger(["Passenger"])
    tech(["Technician"])
    alarm(["Fire Alarm Panel"])
    clock(["Ticker"])
    subgraph system ["Elevator System"]
        uc1(["Call elevator from landing"])
        uc2(["Choose destination in car"])
        uc3(["Hold doors open"])
        uc4(["Take car out of service / back in"])
        uc5(["Fire-service recall"])
        uc6(["Advance one tick"])
    end
    passenger --> uc1
    passenger --> uc2
    passenger --> uc3
    tech --> uc4
    alarm --> uc5
    clock --> uc6
```

## 5. Core Entities

| Entity | Responsibility |
|---|---|
| `HallCall` (record) | Landing button: floor + UP/DOWN. |
| `Direction`, `ElevatorStatus` | Enums for travel direction and car state. |
| `LookStops` | Pure LOOK state: floor, direction, `upStops`, `downStops`, and `tick()`. Shared by the real car and ETA simulation. |
| `ElevatorCar` | Owns a `LookStops`, doors, load, pending hall calls; thread-safe via `ReentrantLock`. |
| `DispatchStrategy` | `EtaDispatchStrategy` (LOOK-aware nearest car), `RoundRobinStrategy` (baseline). |
| `ElevatorController` | Building-level: dispatch, dedup, unassigned queue, maintenance, fire recall. |
| `ElevatorSimulation` | Runs `controller.step()` on a scheduled thread. |
| `ElevatorListener` | Observer for displays, lanterns, logs, tests. |

## 6. Class Diagram

```mermaid
classDiagram
    direction LR
    class ElevatorController {
        -List~ElevatorCar~ cars
        -Deque~HallCall~ unassigned
        +requestElevator(floor, direction) Optional
        +selectFloor(carId, floor)
        +step()
        +takeOutOfService(carId)
        +activateFireRecall(lobby)
    }
    class ElevatorCar {
        -ReentrantLock lock
        -LookStops stops
        -ElevatorStatus status
        -int load
        +assignHallCall(HallCall)
        +addCarCall(floor)
        +step()
        +estimateTicksTo(HallCall) int
        +holdDoorsOpen()
        +enterMaintenance() List
        +emergencyRecall(lobby) List
    }
    class LookStops {
        -int floor
        -Direction direction
        -TreeSet upStops
        -TreeSet downStops
        +tick() TickResult
        +copy() LookStops
    }
    class DispatchStrategy {
        <<interface>>
        +select(cars, call) Optional
    }
    class ElevatorListener {
        <<interface>>
        +onFloorChanged(carId, floor, direction)
        +onDoorsOpened(carId, floor)
    }
    class HallCall {
        <<record>>
        +int floor
        +Direction direction
    }
    ElevatorController "1" o-- "1..*" ElevatorCar
    ElevatorController --> DispatchStrategy
    ElevatorController ..> HallCall
    ElevatorCar *-- LookStops
    ElevatorCar --> ElevatorListener
    DispatchStrategy <|.. EtaDispatchStrategy
    DispatchStrategy <|.. RoundRobinStrategy
    ElevatorSimulation --> ElevatorController
```

## 7. Sequence Diagram: Hall Call

```mermaid
sequenceDiagram
    actor P as Passenger
    participant C as ElevatorController
    participant D as EtaDispatchStrategy
    participant A as Car 1
    participant B as Car 2
    participant T as Ticker
    P->>C: requestElevator(5, UP)
    C->>A: hasPendingHallCall(5 UP)?
    C->>B: hasPendingHallCall(5 UP)?
    C->>D: select([A, B], 5 UP)
    D->>A: estimateTicksTo(5 UP)
    Note over A: simulate LOOK on a copy of its stops
    A-->>D: 2 ticks
    D->>B: estimateTicksTo(5 UP)
    B-->>D: 4 ticks
    D-->>C: Car 1
    C->>A: assignHallCall(5 UP)
    C-->>P: Car 1 (lantern lights)
    loop every tick
        T->>C: step()
        C->>A: step() (move one floor or run door timer)
    end
    A-)P: onDoorsOpened(1, 5)
```

## 8. State Machine Diagrams

### Car

```mermaid
stateDiagram-v2
    [*] --> IDLE
    IDLE --> MOVING_UP : stops above
    IDLE --> MOVING_DOWN : stops below
    IDLE --> DOORS_OPEN : call at current floor, or door button
    MOVING_UP --> MOVING_UP : no stop at this floor
    MOVING_DOWN --> MOVING_DOWN : no stop at this floor
    MOVING_UP --> DOORS_OPEN : LOOK stop rule
    MOVING_DOWN --> DOORS_OPEN : LOOK stop rule
    DOORS_OPEN --> DOORS_OPEN : overload, door sensor, or fire recall at lobby
    DOORS_OPEN --> IDLE : timer elapsed
    IDLE --> MAINTENANCE : takeOutOfService
    MOVING_UP --> MAINTENANCE : takeOutOfService
    MOVING_DOWN --> MAINTENANCE : takeOutOfService
    MAINTENANCE --> IDLE : returnToService
```

### Fire-service recall (per car)

```mermaid
stateDiagram-v2
    [*] --> NORMAL
    NORMAL --> TO_LOBBY : activateFireRecall, car away from the lobby
    NORMAL --> PARKED_DOORS_OPEN : activateFireRecall, car already at the lobby
    TO_LOBBY --> PARKED_DOORS_OPEN : reaches the lobby, doors open and stay open
    TO_LOBBY --> NORMAL : clearFireRecall
    PARKED_DOORS_OPEN --> NORMAL : clearFireRecall
```

NORMAL is the car state machine above. On recall the controller drops every queued hall call and each car clears its stops; a car with its doors open closes them at the next tick and heads down. While recall is active, hall buttons and car buttons are refused. A car in maintenance does not move.

## 9. Activity Diagram: One Tick of LOOK

```mermaid
flowchart TD
    start(["step()"]) --> status{"Status?"}
    status -- MAINTENANCE --> park(["Do nothing"])
    status -- DOORS_OPEN --> timer{"Door timer elapsed?"}
    timer -- no --> dec(["Decrement timer"])
    timer -- yes --> overload{"Overloaded, or recalled at lobby?"}
    overload -- yes --> stay(["Keep doors open"])
    overload -- no --> close(["Close doors: IDLE"])
    status -- IDLE or MOVING --> here{"Idle with a stop at this floor?"}
    here -- yes --> open1["Serve it"] --> openDoors(["Open doors"])
    here -- no --> dir{"Stops ahead in current direction?"}
    dir -- yes --> move["Move one floor ahead"]
    dir -- no --> other{"Stops behind?"}
    other -- yes --> reverse["Reverse and move one floor"]
    other -- no --> idle(["IDLE, direction cleared"])
    move --> rule{"Up-stop here, or down-stop with nothing above (turning point)?"}
    reverse --> rule
    rule -- yes --> serve["Remove served stops and hall calls"] --> openDoors
    rule -- no --> next(["Continue next tick"])
```

## 10. Data Flow Diagram: Calls to Stops

How button presses become stops, and how each car's movement feeds back into the next dispatch decision.

```mermaid
flowchart LR
    hall([Hall buttons: floor, direction]) --> request["ElevatorController.requestElevator"]
    recall[("Fire recall flag")] -- "refuse while active" --> request
    request --> dispatch["DispatchStrategy: ETA from each car simulating its LOOK route"]
    cars[("Car state: floor, direction, stops, load, in service")] --> dispatch
    dispatch -- "chosen car" --> pending[("Car's pending hall calls")]
    dispatch -- "no car can take it" --> unassigned[("Unassigned calls, retried every tick")]
    unassigned --> dispatch
    carbuttons([Car buttons: floor]) --> select["ElevatorController.selectFloor"]
    select --> stops[("LookStops: stops above and below")]
    pending --> stops
    sensors([Load and door sensors]) -- "load, obstruction" --> step
    tick([Simulation tick]) --> step["ElevatorCar.step: move a floor, open or close doors"]
    stops --> step
    step -- "new floor, direction, doors" --> cars
    step -- "onFloorChanged, onDoorsOpened" --> displays["Floor displays and lanterns"]
```

- Dispatch reads each car's live state, so an assignment always reflects where the cars are now.
- A hall call that no car can serve (every car full, in maintenance or recalled) waits in the unassigned queue instead of being lost.

## 11. Scheduling and Dispatch Algorithms

**Per car: LOOK** (the practical version of SCAN). Keep moving while there is any stop ahead; reverse only when nothing is left ahead. Two ordered sets make it O(log n):
- `upStops`: car calls above the car plus UP hall calls.
- `downStops`: car calls below the car plus DOWN hall calls.
- Moving up at floor `f`: stop if `f` is in `upStops`, or `f` is in `downStops` and nothing is above (turning point). Moving down is symmetric.

So a passenger at floor 5 going DOWN is not picked up while the car goes up to 9; the car serves 9 first, then 5. That is exactly what the tests assert.

| Algorithm | Behaviour | Problem |
|---|---|---|
| FCFS | Serve in press order | Zig-zags; very inefficient. |
| SSTF (shortest seek) | Nearest stop next | Starves far floors. |
| SCAN | Sweep end to end | Travels to the top/bottom even when empty. |
| **LOOK** | Sweep only as far as the last stop | Bounded wait, no wasted travel. Used here. |

**Dispatcher: ETA, not distance.** `EtaDispatchStrategy` asks each car `estimateTicksTo(call)`. The car copies its `LookStops`, adds the call, and runs the same `tick()` the real car uses, counting moves and door time until the call is served. Because it is the same code, the estimate cannot drift from reality (`estimatedArrivalMatchesActualArrival` asserts equality). A car two floors away that is moving away with stops queued correctly loses to an idle car six floors away.

**Starvation bound:** under LOOK any stop is reached within at most two sweeps, i.e. O(2·F) moves plus door time for stops in between, no matter how many new calls arrive.

## 12. Design Patterns, Principles and Best Practices

### Design patterns

| Pattern | Where | Why it fits here |
|---|---|---|
| **Strategy** | `DispatchStrategy` (`EtaDispatchStrategy`, `RoundRobinStrategy`) | Buildings tune dispatch differently (ETA, zoning, destination dispatch); the controller does not change. |
| **State (enum-driven)** | `ElevatorStatus` with a `switch` in `step()` | Each mode (idle, moving, doors open, maintenance, fire recall) has its own tick behaviour in one visible place. |
| **Observer** | `ElevatorListener` | Displays, lanterns and tests watch arrivals and door events without coupling. |
| **Functional core, imperative shell** | `LookStops` (pure scheduling) inside `ElevatorCar` (locks, doors, load), driven by `ElevatorSimulation` (time) | The algorithm is testable without threads and reusable for estimation. |
| **Simulation by copy (prototype)** | `estimateTicksTo` copies `LookStops` and runs the real tick | The ETA runs exactly the code the car will run, so it cannot drift from reality. |
| **Facade** | `ElevatorController` | Landing and car panels talk to one object. |
| **Command (production)** | Motor and door commands | The hardware layer receives `MoveUp`, `OpenDoors` commands; see the production section. |

### Principles

| Principle | How it shows up | Why |
|---|---|---|
| **Single responsibility** | `LookStops` decides where to go, `ElevatorCar` handles doors, load and thread safety, `ElevatorController` decides which car, `ElevatorSimulation` drives time. | Each concern is tested and changed alone. |
| **Open/closed** | New dispatch policy = new `DispatchStrategy`; new mode = new `ElevatorStatus` case. | Building-specific tuning without editing the car. |
| **Liskov substitution** | Every strategy returns a car that can serve the floor, or nothing. | The controller treats all strategies the same. |
| **Interface segregation** | `ElevatorListener` methods are `default`. | Observers implement only the events they display. |
| **Dependency inversion** | `ElevatorController` depends on `DispatchStrategy`, not on ETA code. | Strategies are swapped per building and in tests. |
| **DRY / single source of truth** | The ETA reuses `tick()` instead of a second formula. | Two implementations of the same rules always drift apart. |
| **Separation of policy and mechanism** | LOOK (policy) lives in `LookStops`; doors, load and motion (mechanism) live in the car. | Scheduling changes never touch safety-related code. |
| **Fail fast** | Invalid floors, floors no car serves, and hall calls to a car in maintenance throw. | Errors surface at the button press, not as a car that never arrives. |

### Best practices

| Practice | Where | Why |
|---|---|---|
| Deterministic time (ticks) | `step()`, `ElevatorSimulation` | Tests replay exact sequences; the real-time ticker is a thin wrapper. |
| Callbacks fired after unlocking | `ElevatorCar` | A listener that calls back into the controller cannot deadlock. |
| Fixed lock order | Controller, then car | No lock cycles. |
| A ticker that survives exceptions | `ElevatorSimulation` catches and logs | `scheduleAtFixedRate` silently cancels all future ticks after one uncaught exception. |
| Idempotent buttons | Hall-call registry | Pressing a lit button ten times changes nothing. |
| Behaviour-level tests | Car calls 5, 2, 8 are served 2, 5, 8 | Tests read like the specification and survive refactoring. |
| Concurrency stress test | 60 virtual threads press buttons while the ticker runs every millisecond | Proves every request is served and the building ends idle. |

## 13. Concurrency and Thread Safety

| Concern | Solution |
|---|---|
| Buttons and ticker touch the same car | Every public `ElevatorCar` method holds the car's `ReentrantLock`. |
| Dispatch reads several cars, then assigns | Controller methods are `synchronized`; scoring reads each car under its own lock. A slightly stale score only makes a choice less optimal, never incorrect. |
| Chosen car goes into maintenance between scoring and assignment | `assignHallCall` throws `IllegalStateException`; dispatcher removes that car and picks the next best. |
| Deadlock | Lock order is always controller, then car. Listener callbacks are collected under the car lock and fired after unlocking, so a listener calling the controller cannot deadlock. |
| Ticker dies on an exception | `ElevatorSimulation` catches and logs; otherwise `scheduleAtFixedRate` silently stops all future ticks. |

`concurrentButtonPressesWhileRunningAreAllServed`: 60 virtual threads press landing and car buttons while the ticker runs every millisecond; the test asserts every requested floor got a door opening and the building ends idle.

## 14. Edge Cases and Cross-Questions

| # | Interviewer asks | Answer | Code / test |
|---|---|---|---|
| 1 | Call from the floor where an idle car is waiting. | Doors open immediately; no stop is queued. | `hallCallAtTheIdleCarsFloorOpensDoorsImmediately` |
| 2 | Same floor, but the car (doors open) is heading the other way with passengers. | Not hijacked: the call is queued and served on the return trip. | `hallCallAtCurrentFloorDoesNotHijackACarHeadingTheOtherWay` |
| 3 | Passenger presses the floor the car is passing right now. | Too late to brake: queued for the way back. | `passengerChoosingTheFloorBeingPassedIsServedOnTheWayBack` |
| 4 | Car calls 5, 2, 8 pressed in that order. | LOOK order 2, 5, 8. | `servesCarCallsInSweepOrderNotPressOrder` |
| 5 | DOWN call at 5 while the car goes up to 9. | Served after 9, on the way down. | `oppositeDirectionHallCallIsServedOnTheWayBack` |
| 6 | Nearest car is moving away. | ETA dispatch includes direction and queued stops. | `etaDispatchBeatsRawDistance` |
| 7 | How accurate is the ETA? | Exact under the model: same engine as the car. | `estimatedArrivalMatchesActualArrival` |
| 8 | Someone presses the landing button 10 times. | Idempotent: returns the car already assigned. | `pressingTheSameHallButtonTwiceReturnsTheAssignedCar` |
| 9 | All cars are full or out of service. | Call is queued and retried every tick. | `callsAreQueuedWhenNoCarCanTakeThemAndServedLater`, `fullCarIsSkippedForHallCalls` |
| 10 | A car breaks down with calls assigned. | `enterMaintenance` returns its hall calls; the controller re-dispatches them. Passengers inside are let out at the current floor. | `maintenanceHandsPendingHallCallsToAnotherCar` |
| 11 | Car is overloaded. | Doors refuse to close until the load drops. | `overloadAndDoorSensorKeepDoorsOpen` |
| 12 | Someone blocks the door / presses door-open. | `holdDoorsOpen` resets the door timer. | `overloadAndDoorSensorKeepDoorsOpen` |
| 13 | Fire alarm. | All cars drop calls, go to the lobby, park with doors open; buttons disabled until cleared. | `fireRecallSendsEveryCarToTheLobbyWithDoorsOpen` |
| 14 | Express car serves only floors 20-40. | `servesFloor`; ETA is infinite for floors outside the range; controller rejects floors nobody serves. | `ElevatorCar.estimateTicksTo`, `rejectsInvalidInput` |
| 15 | Can a far-away call starve? | No: LOOK reaches any stop within two sweeps. | Section 11 |
| 16 | A listener calls the controller from its callback. | Events fire after the car lock is released. | `ElevatorCar.fire` |
| 17 | Morning rush: everyone at the lobby going up. | Park idle cars at the lobby, zoning (cars 1-2 serve low floors, 3-4 high), or destination dispatch. New `DispatchStrategy` plus an idle-parking policy. | Extension |
| 18 | Prank: all buttons pressed in an empty car. | Clear car calls when the load sensor says empty, or double-press to cancel. | Extension |
| 19 | Assigned car gets delayed (overload at a floor). | Periodically re-score open hall calls and move them if another car is much faster. | Extension |
| 20 | Power failure or car stuck between floors. | Hardware safety: brakes engage; battery rescue drives to the nearest floor and opens doors. Software marks the car out of service. | Section 15 |
| 21 | Why ticks and not real time? | Deterministic tests and exact ETA. A real controller is event-driven by floor sensors, but the decisions (when to stop, where to go) are the same. | `ElevatorSimulation` |

## 15. Going to Production

An elevator controller is an embedded, safety-critical system, not a web service. What changes:

- **Hardware abstraction:** the car sends commands (`MoveUp`, `Stop`, `OpenDoors`) to a motor/door controller (Command pattern) and reacts to sensor events (`FloorReached`, `DoorBlocked`, `WeightChanged`). `step()` becomes an event handler.
- **Safety interlocks live in hardware** (doors cannot open while moving, overspeed governor). Software never overrides them.
- **Group controller** per bank runs dispatch; each car controller can keep serving its own car calls if the group controller dies (graceful degradation).
- **Destination dispatch** panels at the lobby: passengers enter destinations, the dispatcher groups passengers by destination, cutting stops per trip.
- **Telemetry:** wait-time and travel-time percentiles feed tuning of the dispatch cost function; simulations with recorded traffic validate changes before deployment.

## 16. Design Decisions and Trade-offs

No design is best in every setting. Each row records what this solution chose, what else was considered, why the choice fits these requirements, and what it costs or when the alternative wins.

### Scheduling and dispatch

| Decision | Chosen | Alternatives | Why | Cost / when the alternative wins |
|---|---|---|---|---|
| Per-car scheduling | LOOK with two `TreeSet`s | FCFS; SSTF; SCAN | Bounded wait (two sweeps), no zig-zag, no travel to empty ends | Not optimal for total travel time; destination dispatch beats it at rush hour |
| Dispatch cost | Simulated ETA using the car's own engine | Raw distance; weighted cost formula; round robin | Exact under the model; accounts for direction and queued stops | O(F log S) per car per call; with hundreds of cars an approximate formula is cheaper |
| Assignment timing | Assign at press (car is committed) | Late assignment: re-evaluate until a car arrives | Simple; the lantern can show which car is coming | Conditions change (overload, door holds); extension: periodic re-scoring |
| No car available | Queue the call and retry every tick | Reject the call | A lit button must eventually be answered | The queue grows during outages |
| Same-floor call while the car heads the other way | Queued for the return trip | Open doors anyway | Passengers inside keep their direction | The waiting passenger waits longer |
| Floor being passed | Served on the way back | Emergency stop | A car cannot brake instantly | Longer trip for that passenger |

### Time, state and concurrency

| Decision | Chosen | Alternatives | Why | Cost / when the alternative wins |
|---|---|---|---|---|
| Time model | Discrete ticks | Thread per car with sleeps; event-driven sensor callbacks | Deterministic tests and exact ETA | Ticks quantise time; a real controller is driven by floor-sensor events |
| Car state | Enum + `switch` in `step()` | State pattern, one class per state | Few states with small behaviour; all transitions visible together | Unwieldy as modes multiply; then move to State classes |
| Locking | One `ReentrantLock` per car + `synchronized` controller | One global lock; actor per car with a mailbox | Cars move independently; dispatch is rare compared with ticks | Needs a fixed lock order; actors remove locks but make synchronous tests harder |
| Listener timing | Fired after the lock is released | Fired inside the lock | No deadlock if a listener calls back | Events arrive just after the state change |
| Dispatch reads | Each car read under its own lock, no global snapshot | Freeze all cars while scoring | No stop-the-world pause | A slightly stale score can pick a less optimal car, never an incorrect one |

### Safety modes

| Decision | Chosen | Alternatives | Why | Cost / when the alternative wins |
|---|---|---|---|---|
| Breakdown with assigned calls | Car hands its hall calls back for re-dispatch; passengers leave at the current floor | Finish calls first; drop the calls | No call is lost | Passengers inside need another car |
| Fire alarm | Drop all calls, go to the lobby, park with doors open | Keep serving | Matches fire-service recall rules | The building is unusable until the alarm clears |
| Overload | Doors refuse to close | Warn only | Safety first | Someone has to step out |

## 17. Interview Q&A

Follow-up questions an interviewer typically asks once the design is on the board. Try answering before reading the answer.

### Scheduling

#### Q1. Why LOOK and not FCFS, SSTF or SCAN?

FCFS zig-zags across the building. SSTF (nearest stop first) is efficient but starves far floors while nearby calls keep coming. SCAN sweeps to the top and bottom even when nobody is there. LOOK sweeps only as far as the last request in the current direction, which bounds waiting and avoids wasted travel.

#### Q2. Can a request starve under LOOK?

No. A car serves everything ahead in its direction before reversing, so any stop is reached within two sweeps: O(2F) moves plus door time for stops in between, however many new calls arrive.

#### Q3. How do two `TreeSet`s implement LOOK?

`upStops` holds car calls above the car plus UP hall calls; `downStops` holds car calls below plus DOWN hall calls. Moving up, the car stops at a floor in `upStops`, or at a floor in `downStops` when nothing is above (the turning point). `ceiling` and `floor` lookups make each decision O(log S).

#### Q4. Why doesn't a car going up to 9 stop at 5 for a DOWN call?

That passenger wants to go down; picking them up now would carry them up first. The DOWN call is served on the way back, after the car reaches 9.

### Dispatch

#### Q5. Why simulate the car to compute an ETA instead of using a distance formula?

Distance ignores direction and queued stops: a car two floors away moving away with five stops queued is slower than an idle car six floors away. A formula that models this duplicates the scheduling rules and drifts from them. Copying `LookStops` and running the real `tick()` matches actual behaviour exactly, and a test asserts it.

#### Q6. The chosen car goes into maintenance right after it was scored. What happens?

`assignHallCall` throws `IllegalStateException`; the dispatcher drops that car and picks the next best. If no car can take the call, it waits in the unassigned queue and is retried every tick.

#### Q7. How would you implement destination dispatch?

Passengers enter their destination at the lobby panel. The dispatcher groups passengers with the same or nearby destinations into one car, minimising stops per trip, and tells each passenger which car to take. It is a new `DispatchStrategy` plus a new input (a call with a destination instead of a direction).

#### Q8. How do you handle the morning rush?

Park idle cars at the lobby, zone the building (cars 1-2 serve floors 1-20, cars 3-4 serve 21-40), or switch to destination dispatch. All are strategies selected by time of day.

#### Q9. How would you optimise for energy instead of waiting time?

Change the cost function: prefer a car already moving in the right direction, penalise waking an idle car or long empty trips, and accept slightly longer waits. A pluggable cost is exactly why dispatch is a strategy.

### Concurrency and time

#### Q10. Buttons are pressed while the ticker moves the cars. How do you keep state consistent?

Every public `ElevatorCar` method takes the car's lock; the controller is `synchronized` and only takes a car lock while holding its own (fixed order). Listener callbacks are collected under the car lock and fired after unlocking.

#### Q11. Why simulate time with ticks?

Determinism: tests assert exact stop orders and arrival times, and the ETA comes from running the same engine forward. A production controller is event-driven by floor sensors, but its decisions (stop here or not, which direction next) are the same.

#### Q12. Why an enum with a switch instead of the State pattern?

Five small states fit in one method, and seeing all transitions together makes the rules easy to review. If modes multiply (VIP service, earthquake mode) and each gains real behaviour, State classes become the better structure.

### Extensions and testing

#### Q13. What changes for a 100-floor building?

Zoning with express cars and sky lobbies (transfer floors), destination dispatch per zone, and cars that only serve their zone (`servesFloor`). The ETA for an unreachable floor is infinite, so dispatch skips those cars automatically.

#### Q14. How would you add a VIP or service mode?

A new status (for example `INDEPENDENT_SERVICE`) in which the car ignores hall calls and answers only its own panel. Dispatch skips it like a car in maintenance.

#### Q15. The group controller crashes. Do the elevators stop?

They should not: each car controller keeps serving its own car calls (degraded mode) while a standby group controller takes over hall-call dispatch.

#### Q16. How do you test elevator logic without real time?

Drive `step()` manually and assert observable behaviour: the order of door openings, arrival ticks, and an idle building at the end. A stress test runs the real ticker every millisecond while 60 virtual threads press buttons, then checks every requested floor was served.

## 18. Complexity

| Operation | Time |
|---|---|
| Add stop / serve stop | O(log S) (`TreeSet`) |
| `step()` per car | O(log S) |
| `estimateTicksTo` | O(F · log S) simulation |
| Dispatch one hall call | O(C · F · log S) for C cars |
| Memory | O(C · F) |

## 19. Interview Plan (60-90 min)

| Minutes | Focus |
|---|---|
| 0-5 | Clarify: number of cars, floor ranges, capacity, failure modes. |
| 5-12 | Requirements; hall call vs car call. |
| 12-25 | Entities and class diagram; state machine of a car. |
| 25-45 | Code LOOK (`LookStops.tick`) and `ElevatorCar.step`. |
| 45-60 | Dispatcher: why distance is wrong, ETA by simulation; dedup and unassigned queue. |
| 60-75 | Concurrency: locks, lock order, listeners outside locks. |
| 75-90 | Edge cases: maintenance, overload, door sensor, fire recall, rush hour, starvation. |

## 20. Project Structure and How to Run

```
elevator-system/
├── src/main/java/com/lld/elevator/
│   ├── ElevatorSystemDemo.java
│   ├── model/       Direction, ElevatorStatus, HallCall
│   ├── core/        LookStops, ElevatorCar, ElevatorListener
│   ├── dispatch/    DispatchStrategy, EtaDispatchStrategy, RoundRobinStrategy
│   └── controller/  ElevatorController, ElevatorSimulation
└── src/test/java/com/lld/elevator/
    └── ElevatorSystemTest.java   LOOK order, dispatch, ETA accuracy, maintenance, overload, fire recall, concurrency
```

```bash
mvn -pl elevator-system test
mvn -q -pl elevator-system compile exec:java
```
