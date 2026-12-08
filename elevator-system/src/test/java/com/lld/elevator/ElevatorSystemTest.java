package com.lld.elevator;

import com.lld.elevator.controller.ElevatorController;
import com.lld.elevator.controller.ElevatorSimulation;
import com.lld.elevator.core.ElevatorCar;
import com.lld.elevator.core.ElevatorListener;
import com.lld.elevator.dispatch.EtaDispatchStrategy;
import com.lld.elevator.dispatch.RoundRobinStrategy;
import com.lld.elevator.model.Direction;
import com.lld.elevator.model.ElevatorStatus;
import com.lld.elevator.model.HallCall;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.time.Duration;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class ElevatorSystemTest {

    /** Records door openings per car, in order. */
    private static final class DoorRecorder implements ElevatorListener {
        private final Map<Integer, List<Integer>> doorsByCar = new ConcurrentHashMap<>();

        @Override
        public void onDoorsOpened(int carId, int floor) {
            doorsByCar.computeIfAbsent(carId, id -> Collections.synchronizedList(new ArrayList<>())).add(floor);
        }

        List<Integer> doors(int carId) {
            return doorsByCar.getOrDefault(carId, List.of());
        }

        Set<Integer> allFloors() {
            Set<Integer> floors = ConcurrentHashMap.newKeySet();
            doorsByCar.values().forEach(floors::addAll);
            return floors;
        }
    }

    private final DoorRecorder recorder = new DoorRecorder();

    private ElevatorCar car(int id, int startFloor) {
        ElevatorCar car = new ElevatorCar(id, 0, 10, startFloor, 8, 2);
        car.addListener(recorder);
        return car;
    }

    private static void runUntilIdle(ElevatorController controller) {
        for (int i = 0; i < 1_000 && !controller.isIdle(); i++) {
            controller.step();
        }
        assertThat(controller.isIdle()).as("controller should become idle").isTrue();
    }

    @Test
    @DisplayName("Serves car calls in sweep order, not press order")
    void servesCarCallsInSweepOrderNotPressOrder() {
        ElevatorController controller = new ElevatorController(List.of(car(1, 0)), new EtaDispatchStrategy());
        controller.selectFloor(1, 5);
        controller.selectFloor(1, 2);
        controller.selectFloor(1, 8);

        runUntilIdle(controller);

        assertThat(recorder.doors(1)).containsExactly(2, 5, 8);
    }

    @Test
    @DisplayName("Opposite direction hall call is served on the way back")
    void oppositeDirectionHallCallIsServedOnTheWayBack() {
        ElevatorController controller = new ElevatorController(List.of(car(1, 0)), new EtaDispatchStrategy());
        controller.selectFloor(1, 9);
        controller.step();
        controller.requestElevator(5, Direction.DOWN);

        runUntilIdle(controller);

        assertThat(recorder.doors(1)).containsExactly(9, 5);
    }

    @Test
    @DisplayName("Same direction hall call is picked up on the way")
    void sameDirectionHallCallIsPickedUpOnTheWay() {
        ElevatorController controller = new ElevatorController(List.of(car(1, 0)), new EtaDispatchStrategy());
        controller.selectFloor(1, 9);
        controller.step();
        controller.requestElevator(5, Direction.UP);

        runUntilIdle(controller);

        assertThat(recorder.doors(1)).containsExactly(5, 9);
    }

    @Test
    @DisplayName("Topmost down call is the turning point")
    void topmostDownCallIsTheTurningPoint() {
        ElevatorCar car = car(1, 0);
        ElevatorController controller = new ElevatorController(List.of(car), new EtaDispatchStrategy());
        controller.requestElevator(7, Direction.DOWN);

        for (int i = 0; i < 7; i++) {
            controller.step();
        }

        assertThat(recorder.doors(1)).containsExactly(7);
        assertThat(car.direction()).isEqualTo(Direction.DOWN);
    }

    @Test
    @DisplayName("ETA dispatch beats raw distance")
    void etaDispatchBeatsRawDistance() {
        ElevatorCar a = car(1, 2);
        ElevatorCar b = car(2, 9);
        ElevatorController controller = new ElevatorController(List.of(a, b), new EtaDispatchStrategy());
        controller.selectFloor(1, 10);
        controller.step(); // A now at 3, moving up

        assertThat(controller.requestElevator(5, Direction.UP).orElseThrow()).isSameAs(a);   // on A's way
        assertThat(controller.requestElevator(2, Direction.DOWN).orElseThrow()).isSameAs(b); // A must go to 10 first
    }

    @Test
    @DisplayName("Estimated arrival matches actual arrival")
    void estimatedArrivalMatchesActualArrival() {
        ElevatorCar car = car(1, 0);
        ElevatorController controller = new ElevatorController(List.of(car), new EtaDispatchStrategy());
        controller.selectFloor(1, 7);
        controller.selectFloor(1, 3);
        controller.step();
        controller.step();
        HallCall call = new HallCall(5, Direction.DOWN);

        int estimate = car.estimateTicksTo(call);
        car.assignHallCall(call);
        int ticks = 0;
        while (!recorder.doors(1).contains(5)) {
            controller.step();
            ticks++;
        }

        assertThat(estimate).isEqualTo(11).isEqualTo(ticks);
    }

    @Test
    @DisplayName("Pressing the same hall button twice returns the assigned car")
    void pressingTheSameHallButtonTwiceReturnsTheAssignedCar() {
        ElevatorController controller = new ElevatorController(List.of(car(1, 0), car(2, 10)), new RoundRobinStrategy());
        ElevatorCar first = controller.requestElevator(6, Direction.UP).orElseThrow();

        assertThat(controller.requestElevator(6, Direction.UP).orElseThrow()).isSameAs(first);
    }

    @Test
    @DisplayName("Hall call at the idle car's floor opens doors immediately")
    void hallCallAtTheIdleCarsFloorOpensDoorsImmediately() {
        ElevatorCar car = car(1, 4);
        ElevatorController controller = new ElevatorController(List.of(car), new EtaDispatchStrategy());

        controller.requestElevator(4, Direction.UP);

        assertThat(car.status()).isEqualTo(ElevatorStatus.DOORS_OPEN);
        assertThat(recorder.doors(1)).containsExactly(4);
    }

    @Test
    @DisplayName("Hall call at current floor does not hijack a car heading the other way")
    void hallCallAtCurrentFloorDoesNotHijackACarHeadingTheOtherWay() {
        ElevatorController controller = new ElevatorController(List.of(car(1, 0)), new EtaDispatchStrategy());
        controller.selectFloor(1, 5);
        controller.selectFloor(1, 9);
        while (!recorder.doors(1).contains(5)) {
            controller.step(); // doors now open at 5, still heading up to 9
        }

        controller.requestElevator(5, Direction.DOWN);
        runUntilIdle(controller);

        assertThat(recorder.doors(1)).containsExactly(5, 9, 5);
    }

    @Test
    @DisplayName("Passenger choosing the floor being passed is served on the way back")
    void passengerChoosingTheFloorBeingPassedIsServedOnTheWayBack() {
        ElevatorCar car = car(1, 0);
        ElevatorController controller = new ElevatorController(List.of(car), new EtaDispatchStrategy());
        controller.selectFloor(1, 8);
        controller.step();
        controller.step(); // passing floor 2, moving up

        controller.selectFloor(1, 2);
        runUntilIdle(controller);

        assertThat(recorder.doors(1)).containsExactly(8, 2);
    }

    @Test
    @DisplayName("Maintenance hands pending hall calls to another car")
    void maintenanceHandsPendingHallCallsToAnotherCar() {
        ElevatorCar a = car(1, 0);
        ElevatorCar b = car(2, 10);
        ElevatorController controller = new ElevatorController(List.of(a, b), new EtaDispatchStrategy());
        assertThat(controller.requestElevator(3, Direction.UP).orElseThrow()).isSameAs(a);

        controller.takeOutOfService(1);
        runUntilIdle(controller);

        assertThat(recorder.doors(2)).containsExactly(3);
        assertThat(recorder.doors(1)).isEmpty();
        assertThatThrownBy(() -> controller.selectFloor(1, 4)).isInstanceOf(IllegalStateException.class);
    }

    @Test
    @DisplayName("Calls are queued when no car can take them and served later")
    void callsAreQueuedWhenNoCarCanTakeThemAndServedLater() {
        ElevatorController controller = new ElevatorController(List.of(car(1, 0)), new EtaDispatchStrategy());
        controller.takeOutOfService(1);

        assertThat(controller.requestElevator(4, Direction.UP)).isEmpty();
        controller.step();
        assertThat(controller.unassignedCount()).isEqualTo(1);

        controller.returnToService(1);
        runUntilIdle(controller);
        assertThat(recorder.doors(1)).containsExactly(4);
    }

    @Test
    @DisplayName("Full car is skipped for hall calls")
    void fullCarIsSkippedForHallCalls() {
        ElevatorCar full = car(1, 5);
        ElevatorCar empty = car(2, 0);
        full.updateLoad(8);
        ElevatorController controller = new ElevatorController(List.of(full, empty), new EtaDispatchStrategy());

        assertThat(controller.requestElevator(5, Direction.UP).orElseThrow()).isSameAs(empty);
    }

    @Test
    @DisplayName("Overload and door sensor keep doors open")
    void overloadAndDoorSensorKeepDoorsOpen() {
        ElevatorCar car = car(1, 0);
        ElevatorController controller = new ElevatorController(List.of(car), new EtaDispatchStrategy());
        controller.selectFloor(1, 0); // doors open here
        car.updateLoad(9);            // one passenger too many

        for (int i = 0; i < 10; i++) {
            controller.step();
        }
        assertThat(car.status()).isEqualTo(ElevatorStatus.DOORS_OPEN);

        car.updateLoad(-2);
        for (int i = 0; i < 4; i++) {
            car.holdDoorsOpen(); // someone keeps blocking the door
            controller.step();
        }
        assertThat(car.status()).isEqualTo(ElevatorStatus.DOORS_OPEN);

        controller.step();
        controller.step();
        assertThat(car.status()).isEqualTo(ElevatorStatus.IDLE);
    }

    @Test
    @DisplayName("Fire recall sends every car to the lobby with doors open")
    void fireRecallSendsEveryCarToTheLobbyWithDoorsOpen() {
        ElevatorCar a = car(1, 6);
        ElevatorCar b = car(2, 9);
        ElevatorController controller = new ElevatorController(List.of(a, b), new EtaDispatchStrategy());
        controller.selectFloor(1, 10);
        controller.requestElevator(3, Direction.UP);

        controller.activateFireRecall(0);
        for (int i = 0; i < 30; i++) {
            controller.step();
        }

        assertThat(List.of(a, b)).allSatisfy(car -> {
            assertThat(car.currentFloor()).isZero();
            assertThat(car.status()).isEqualTo(ElevatorStatus.DOORS_OPEN);
        });
        assertThatThrownBy(() -> controller.requestElevator(4, Direction.UP)).isInstanceOf(IllegalStateException.class);
        assertThatThrownBy(() -> controller.selectFloor(1, 4)).isInstanceOf(IllegalStateException.class);

        controller.clearFireRecall();
        controller.requestElevator(4, Direction.DOWN);
        runUntilIdle(controller);
        assertThat(recorder.allFloors()).contains(4);
    }

    @Test
    @DisplayName("Rejects invalid input")
    void rejectsInvalidInput() {
        ElevatorController controller = new ElevatorController(List.of(car(1, 0)), new EtaDispatchStrategy());

        assertThatThrownBy(() -> controller.requestElevator(11, Direction.UP)).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> controller.selectFloor(1, -1)).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> new HallCall(3, Direction.IDLE)).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> controller.selectFloor(9, 3)).isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    @DisplayName("Concurrent button presses while running are all served")
    void concurrentButtonPressesWhileRunningAreAllServed() throws Exception {
        List<ElevatorCar> cars = List.of(car(1, 0), car(2, 5), car(3, 10));
        ElevatorController controller = new ElevatorController(cars, new EtaDispatchStrategy());
        Set<Integer> requested = ConcurrentHashMap.newKeySet();

        try (ElevatorSimulation ignored = new ElevatorSimulation(controller, Duration.ofMillis(1))) {
            try (ExecutorService people = Executors.newVirtualThreadPerTaskExecutor()) {
                for (int i = 0; i < 60; i++) {
                    int floor = (i * 7) % 11;
                    Direction direction = floor == 10 ? Direction.DOWN : floor == 0 ? Direction.UP
                            : (i % 2 == 0 ? Direction.UP : Direction.DOWN);
                    int carId = 1 + i % 3;
                    int destination = (i * 3) % 11;
                    people.submit(() -> {
                        controller.requestElevator(floor, direction);
                        controller.selectFloor(carId, destination);
                        requested.add(floor);
                        requested.add(destination);
                    });
                }
            }
            long deadline = System.nanoTime() + Duration.ofSeconds(10).toNanos();
            while (!controller.isIdle() && System.nanoTime() < deadline) {
                Thread.sleep(5);
            }
        }

        assertThat(controller.isIdle()).isTrue();
        assertThat(recorder.allFloors()).containsAll(requested);
    }
}
