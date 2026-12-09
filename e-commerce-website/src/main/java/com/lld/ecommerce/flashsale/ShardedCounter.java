package com.lld.ecommerce.flashsale;

import java.util.concurrent.atomic.AtomicIntegerArray;

/**
 * A count of units spread over several counters, so that thousands of buyers at the same instant do not all fight
 * over one memory location (or one hot database row). Each take is a compare-and-set on one shard, so the total can
 * never go below zero; a buyer whose shard is empty tries the others before being told the sale is sold out.
 */
public final class ShardedCounter {

    private final AtomicIntegerArray shards;

    public ShardedCounter(int total, int shardCount) {
        if (total < 0 || shardCount <= 0) {
            throw new IllegalArgumentException("Need a total of at least 0 and at least one shard");
        }
        shards = new AtomicIntegerArray(shardCount);
        for (int i = 0; i < shardCount; i++) {
            shards.set(i, total / shardCount + (i < total % shardCount ? 1 : 0));
        }
    }

    /** Takes one unit, trying the shards round the ring from {@code start}. Returns the shard used, or -1 if all are empty. */
    public int tryTake(int start) {
        int n = shards.length();
        for (int i = 0; i < n; i++) {
            int shard = Math.floorMod(start + i, n);
            int left;
            while ((left = shards.get(shard)) > 0) {
                if (shards.compareAndSet(shard, left, left - 1)) {
                    return shard;
                }
            }
        }
        return -1;
    }

    public void giveBack(int shard) {
        shards.incrementAndGet(shard);
    }

    /** Empties every shard and returns what they held: the sale has closed. */
    public int drain() {
        int drained = 0;
        for (int i = 0; i < shards.length(); i++) {
            drained += shards.getAndSet(i, 0);
        }
        return drained;
    }

    /** The sum of the shards. Not a snapshot while others take units: exact only when quiet. */
    public int total() {
        int total = 0;
        for (int i = 0; i < shards.length(); i++) {
            total += shards.get(i);
        }
        return total;
    }

    /** A cheap check before any bookkeeping: true if every shard was empty when looked at. */
    public boolean isEmpty() {
        for (int i = 0; i < shards.length(); i++) {
            if (shards.get(i) > 0) {
                return false;
            }
        }
        return true;
    }

    public int shardCount() {
        return shards.length();
    }
}
