package com.lld.elevator;

import com.lld.elevator.controller.ElevatorController;
import com.lld.elevator.core.ElevatorCar;
import com.lld.elevator.core.ElevatorListener;
import com.lld.elevator.dispatch.EtaDispatchStrategy;
import com.lld.elevator.model.Direction;

import java.util.List;
import java.util.stream.IntStream;

public final class ElevatorSystemDemo {

    public static void main(String[] args) {
        List<ElevatorCar> cars = IntStream.rangeClosed(1, 3)
                .mapToObj(id -> new ElevatorCar(id, 0, 15, (id - 1) * 7, 8, 2))
                .toList();
        ElevatorController controller = new ElevatorController(cars, new EtaDispatchStrategy());
        cars.forEach(car -> car.addListener(new ElevatorListener() {
            @Override
            public void onDoorsOpened(int carId, int floor) {
                System.out.println("    car " + carId + " opens doors at floor " + floor);
            }
        }));

        System.out.println("Start: " + cars);
        System.out.println("Hall call: floor 5 UP -> car " + controller.requestElevator(5, Direction.UP).orElseThrow().id());
        System.out.println("Hall call: floor 12 DOWN -> car " + controller.requestElevator(12, Direction.DOWN).orElseThrow().id());
        System.out.println("Same button again -> car " + controller.requestElevator(12, Direction.DOWN).orElseThrow().id());

        for (int tick = 1; tick <= 40 && !controller.isIdle(); tick++) {
            controller.step();
            if (tick == 4) {
                System.out.println("  t=4: passenger in car 1 presses 9, car 2 goes into maintenance");
                controller.selectFloor(1, 9);
                controller.takeOutOfService(2);
            }
        }
        System.out.println("Idle: " + controller.isIdle() + " -> " + cars);
    }
}
