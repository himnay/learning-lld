package com.lld.airline.flight;

/** How many seats a cabin may sell, knowing that some passengers never turn up. */
@FunctionalInterface
public interface OverbookingPolicy {

    int authorized(int capacity);

    static OverbookingPolicy none() {
        return capacity -> capacity;
    }

    static OverbookingPolicy extraSeats(int extra) {
        if (extra < 0) {
            throw new IllegalArgumentException("Extra seats cannot be negative");
        }
        return capacity -> capacity == 0 ? 0 : capacity + extra;
    }

    /**
     * Sells as many seats as possible while the chance that more passengers turn up than there are seats stays at or
     * below {@code maxRisk}, if each passenger turns up independently with probability {@code showRate}.
     */
    static OverbookingPolicy binomial(double showRate, double maxRisk) {
        if (!(showRate > 0 && showRate <= 1) || !(maxRisk >= 0 && maxRisk < 1)) {
            throw new IllegalArgumentException("The show rate must be in (0, 1] and the risk in [0, 1)");
        }
        return capacity -> {
            int sold = capacity;
            while (sold < 2 * capacity && oversaleRisk(sold + 1, capacity, showRate) <= maxRisk) {
                sold++;
            }
            return sold;
        };
    }

    /**
     * The chance that more than {@code capacity} of {@code sold} passengers turn up: the upper tail of a binomial
     * distribution. Works in logarithms so large flights do not underflow.
     */
    static double oversaleRisk(int sold, int capacity, double showRate) {
        if (sold <= capacity) {
            return 0;
        }
        if (showRate >= 1) {
            return 1;
        }
        double logP = sold * Math.log1p(-showRate);
        double logRatio = Math.log(showRate) - Math.log1p(-showRate);
        double tail = 0;
        for (int k = 0; k < sold; k++) {
            logP += Math.log(sold - k) - Math.log(k + 1) + logRatio;
            if (k + 1 > capacity) {
                tail += Math.exp(logP);
            }
        }
        return tail;
    }
}
