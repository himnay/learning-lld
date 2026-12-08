package com.lld.elevator.dispatch;

import com.lld.elevator.core.ElevatorCar;
import com.lld.elevator.model.HallCall;

import java.util.List;
import java.util.Optional;

/** Strategy pattern: which car answers a hall call. Empty means "no car can take it right now". */
@FunctionalInterface
public interface DispatchStrategy {

    Optional<ElevatorCar> select(List<ElevatorCar> candidates, HallCall call);
}
