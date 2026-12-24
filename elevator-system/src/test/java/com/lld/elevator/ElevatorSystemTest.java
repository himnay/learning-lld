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
        // Given
        ElevatorController controller = new ElevatorController(List.of(car(1, 0)), new EtaDispatchStrategy());
        controller.selectFloor(1, 5);
        controller.selectFloor(1, 2);
        controller.selectFloor(1, 8);

        // When
        runUntilIdle(controller);

        // Then
        assertThat(recorder.doors(1)).containsExactly(2, 5, 8);
    }

    @Test
    @DisplayName("Opposite direction hall call is served on the way back")
    void oppositeDirectionHallCallIsServedOnTheWayBack() {
        // Given
        ElevatorController controller = new ElevatorController(List.of(car(1, 0)), new EtaDispatchStrategy());
        controller.selectFloor(1, 9);
        controller.step();
        controller.requestElevator(5, Direction.DOWN);

        // When
        runUntilIdle(controller);

        // Then
        assertThat(recorder.doors(1)).containsExactly(9, 5);
    }

    @Test
    @DisplayName("Same direction hall call is picked up on the way")
    void sameDirectionHallCallIsPickedUpOnTheWay() {
        // Given
        ElevatorController controller = new ElevatorController(List.of(car(1, 0)), new EtaDispatchStrategy());
        controller.selectFloor(1, 9);
        controller.step();
        controller.requestElevator(5, Direction.UP);

        // When
        runUntilIdle(controller);

        // Then
        assertThat(recorder.doors(1)).containsExactly(5, 9);
    }

    @Test
    @DisplayName("Topmost down call is the turning point")
    void topmostDownCallIsTheTurningPoint() {
        // Given
        ElevatorCar car = car(1, 0);
        ElevatorController controller = new ElevatorController(List.of(car), new EtaDispatchStrategy());
        controller.requestElevator(7, Direction.DOWN);

        // When
        for (int i = 0; i < 7; i++) {
            controller.step();
        }

        // Then
        assertThat(recorder.doors(1)).containsExactly(7);
        assertThat(car.direction()).isEqualTo(Direction.DOWN);
    }

    @Test
    @DisplayName("ETA dispatch beats raw distance")
    void etaDispatchBeatsRawDistance() {
        // Given
        ElevatorCar a = car(1, 2);
        ElevatorCar b = car(2, 9);
        ElevatorController controller = new ElevatorController(List.of(a, b), new EtaDispatchStrategy());
        controller.selectFloor(1, 10);
        controller.step(); // A now at 3, moving up

        // When / Then
        assertThat(controller.requestElevator(5, Direction.UP).orElseThrow()).isSameAs(a);   // on A's way
        assertThat(controller.requestElevator(2, Direction.DOWN).orElseThrow()).isSameAs(b); // A must go to 10 first
    }

    @Test
    @DisplayName("Estimated arrival matches actual arrival")
    void estimatedArrivalMatchesActualArrival() {
        // Given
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

        // When
        while (!recorder.doors(1).contains(5)) {
            controller.step();
            ticks++;
        }

        // Then
        assertThat(estimate).isEqualTo(11).isEqualTo(ticks);
    }

    @Test
    @DisplayName("Pressing the same hall button twice returns the assigned car")
    void pressingTheSameHallButtonTwiceReturnsTheAssignedCar() {
        // Given
        ElevatorController controller = new ElevatorController(List.of(car(1, 0), car(2, 10)), new RoundRobinStrategy());

        // When
        ElevatorCar first = controller.requestElevator(6, Direction.UP).orElseThrow();

        // Then
        assertThat(controller.requestElevator(6, Direction.UP).orElseThrow()).isSameAs(first);
    }

    @Test
    @DisplayName("Hall call at the idle car's floor opens doors immediately")
    void hallCallAtTheIdleCarsFloorOpensDoorsImmediately() {
        // Given
        ElevatorCar car = car(1, 4);
        ElevatorController controller = new ElevatorController(List.of(car), new EtaDispatchStrategy());

        // When
        controller.requestElevator(4, Direction.UP);

        // Then
        assertThat(car.status()).isEqualTo(ElevatorStatus.DOORS_OPEN);
        assertThat(recorder.doors(1)).containsExactly(4);
    }

    @Test
    @DisplayName("Hall call at current floor does not hijack a car heading the other way")
    void hallCallAtCurrentFloorDoesNotHijackACarHeadingTheOtherWay() {
        // Given
        ElevatorController controller = new ElevatorController(List.of(car(1, 0)), new EtaDispatchStrategy());
        controller.selectFloor(1, 5);
        controller.selectFloor(1, 9);
        while (!recorder.doors(1).contains(5)) {
            controller.step(); // doors now open at 5, still heading up to 9
        }

        controller.requestElevator(5, Direction.DOWN);

        // When
        runUntilIdle(controller);

        // Then
        assertThat(recorder.doors(1)).containsExactly(5, 9, 5);
    }

    @Test
    @DisplayName("Passenger choosing the floor being passed is served on the way back")
    void passengerChoosingTheFloorBeingPassedIsServedOnTheWayBack() {
        // Given
        ElevatorCar car = car(1, 0);
        ElevatorController controller = new ElevatorController(List.of(car), new EtaDispatchStrategy());
        controller.selectFloor(1, 8);
        controller.step();
        controller.step(); // passing floor 2, moving up

        controller.selectFloor(1, 2);

        // When
        runUntilIdle(controller);

        // Then
        assertThat(recorder.doors(1)).containsExactly(8, 2);
    }

    @Test
    @DisplayName("Maintenance hands pending hall calls to another car")
    void maintenanceHandsPendingHallCallsToAnotherCar() {
        // Given
        ElevatorCar a = car(1, 0);
        ElevatorCar b = car(2, 10);
        ElevatorController controller = new ElevatorController(List.of(a, b), new EtaDispatchStrategy());
        assertThat(controller.requestElevator(3, Direction.UP).orElseThrow()).isSameAs(a);

        // When
        controller.takeOutOfService(1);
        runUntilIdle(controller);

        // Then
        assertThat(recorder.doors(2)).containsExactly(3);
        assertThat(recorder.doors(1)).isEmpty();
        assertThatThrownBy(() -> controller.selectFloor(1, 4)).isInstanceOf(IllegalStateException.class);
    }

    @Test
    @DisplayName("Calls are queued when no car can take them and served later")
    void callsAreQueuedWhenNoCarCanTakeThemAndServedLater() {
        // Given
        ElevatorController controller = new ElevatorController(List.of(car(1, 0)), new EtaDispatchStrategy());
        controller.takeOutOfService(1);

        // When / Then
        assertThat(controller.requestElevator(4, Direction.UP)).isEmpty();

        // When
        controller.step();

        // Then
        assertThat(controller.unassignedCount()).isEqualTo(1);

        // When
        controller.returnToService(1);
        runUntilIdle(controller);

        // Then
        assertThat(recorder.doors(1)).containsExactly(4);
    }

    @Test
    @DisplayName("Full car is skipped for hall calls")
    void fullCarIsSkippedForHallCalls() {
        // Given
        ElevatorCar full = car(1, 5);
        ElevatorCar empty = car(2, 0);
        full.updateLoad(8);
        ElevatorController controller = new ElevatorController(List.of(full, empty), new EtaDispatchStrategy());

        // When / Then
        assertThat(controller.requestElevator(5, Direction.UP).orElseThrow()).isSameAs(empty);
    }

    @Test
    @DisplayName("Overload and door sensor keep doors open")
    void overloadAndDoorSensorKeepDoorsOpen() {
        // Given
        ElevatorCar car = car(1, 0);
        ElevatorController controller = new ElevatorController(List.of(car), new EtaDispatchStrategy());
        controller.selectFloor(1, 0); // doors open here
        car.updateLoad(9);            // one passenger too many

        // When
        for (int i = 0; i < 10; i++) {
            controller.step();
        }

        // Then
        assertThat(car.status()).isEqualTo(ElevatorStatus.DOORS_OPEN);

        // When
        car.updateLoad(-2);
        for (int i = 0; i < 4; i++) {
            car.holdDoorsOpen(); // someone keeps blocking the door
            controller.step();
        }

        // Then
        assertThat(car.status()).isEqualTo(ElevatorStatus.DOORS_OPEN);

        // When
        controller.step();
        controller.step();

        // Then
        assertThat(car.status()).isEqualTo(ElevatorStatus.IDLE);
    }

    @Test
    @DisplayName("Fire recall sends every car to the lobby with doors open")
    void fireRecallSendsEveryCarToTheLobbyWithDoorsOpen() {
        // Given
        ElevatorCar a = car(1, 6);
        ElevatorCar b = car(2, 9);
        ElevatorController controller = new ElevatorController(List.of(a, b), new EtaDispatchStrategy());
        controller.selectFloor(1, 10);
        controller.requestElevator(3, Direction.UP);

        // When
        controller.activateFireRecall(0);
        for (int i = 0; i < 30; i++) {
            controller.step();
        }

        // Then
        assertThat(List.of(a, b)).allSatisfy(car -> {
            assertThat(car.currentFloor()).isZero();
            assertThat(car.status()).isEqualTo(ElevatorStatus.DOORS_OPEN);
        });
        assertThatThrownBy(() -> controller.requestElevator(4, Direction.UP)).isInstanceOf(IllegalStateException.class);
        assertThatThrownBy(() -> controller.selectFloor(1, 4)).isInstanceOf(IllegalStateException.class);

        // When
        controller.clearFireRecall();
        controller.requestElevator(4, Direction.DOWN);
        runUntilIdle(controller);

        // Then
        assertThat(recorder.allFloors()).contains(4);
    }

    @Test
    @DisplayName("Fire recall also reaches the cars listed after an express car that skips the lobby")
    void fireRecallStopsAnExpressCarAtItsNearestFloor() {
        // Given
        ElevatorCar express = new ElevatorCar(1, 5, 10, 8, 8, 2);
        ElevatorCar local = car(2, 9);
        ElevatorController controller = new ElevatorController(List.of(express, local), new EtaDispatchStrategy());

        // When
        controller.activateFireRecall(0);
        for (int i = 0; i < 15; i++) {
            controller.step();
        }

        // Then
        assertThat(express.currentFloor()).isEqualTo(5);
        assertThat(local.currentFloor()).isZero();
        assertThat(List.of(express, local)).allMatch(car -> car.status() == ElevatorStatus.DOORS_OPEN);
        assertThatThrownBy(() -> controller.activateFireRecall(99)).isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    @DisplayName("Rejects invalid input")
    void rejectsInvalidInput() {
        // Given
        ElevatorController controller = new ElevatorController(List.of(car(1, 0)), new EtaDispatchStrategy());

        // When / Then
        assertThatThrownBy(() -> controller.requestElevator(11, Direction.UP)).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> controller.selectFloor(1, -1)).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> new HallCall(3, Direction.IDLE)).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> controller.selectFloor(9, 3)).isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    @DisplayName("Concurrent button presses while running are all served")
    void concurrentButtonPressesWhileRunningAreAllServed() throws Exception {
        // Given
        List<ElevatorCar> cars = List.of(car(1, 0), car(2, 5), car(3, 10));
        ElevatorController controller = new ElevatorController(cars, new EtaDispatchStrategy());
        Set<Integer> requested = ConcurrentHashMap.newKeySet();

        // When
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

        // Then
        assertThat(controller.isIdle()).isTrue();
        assertThat(recorder.allFloors()).containsAll(requested);
    }
}
