package com.lld.notification.model;

/**
 * Weights drive the queue's smooth weighted round robin: when every priority has work, CRITICAL
 * gets 8 of every 15 slots and LOW still gets 1, so marketing never starves.
 */
public enum Priority {
    CRITICAL(8),
    HIGH(4),
    NORMAL(2),
    LOW(1);

    private final int weight;

    Priority(int weight) {
        this.weight = weight;
    }

    public int weight() {
        return weight;
    }
}
