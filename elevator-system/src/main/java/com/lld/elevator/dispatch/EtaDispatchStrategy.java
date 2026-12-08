package com.lld.elevator.dispatch;

import com.lld.elevator.core.ElevatorCar;
import com.lld.elevator.model.HallCall;

import java.util.List;
import java.util.Optional;

/**
 * "Nearest car" done properly: the cost is the car's real arrival time under LOOK (it accounts for
 * direction, stops already queued and door time), not raw floor distance. A car two floors away
 * that is moving away with five stops queued loses to an idle car six floors away.
 * Full and out-of-service cars are skipped; ties go to the emptier car.
 */
public final class EtaDispatchStrategy implements DispatchStrategy {

    @Override
    public Optional<ElevatorCar> select(List<ElevatorCar> candidates, HallCall call) {
        ElevatorCar best = null;
        int bestEta = Integer.MAX_VALUE;
        for (ElevatorCar car : candidates) {
            if (!car.isInService() || car.isFull()) {
                continue;
            }
            int eta = car.estimateTicksTo(call);
            if (eta < bestEta || (eta == bestEta && eta != Integer.MAX_VALUE && car.load() < best.load())) {
                best = car;
                bestEta = eta;
            }
        }
        return bestEta == Integer.MAX_VALUE ? Optional.empty() : Optional.of(best);
    }
}
