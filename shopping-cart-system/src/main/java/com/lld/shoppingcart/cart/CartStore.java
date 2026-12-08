package com.lld.shoppingcart.cart;

import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.locks.ReentrantReadWriteLock;
import java.util.function.Predicate;

/**
 * Carts by id, written only by compare-and-set on the version: the in-memory form of
 * {@code UPDATE carts SET ... , version = version + 1 WHERE id = ? AND version = ?}.
 *
 * <p>Single-cart writes run in parallel (read lock). The rare write that must change two carts together (a
 * guest cart merged into a customer's cart) takes the write lock, which stands in for a database transaction:
 * either both carts change or neither does.
 */
public final class CartStore {

    private final ConcurrentHashMap<String, Cart> carts = new ConcurrentHashMap<>();
    private final ReentrantReadWriteLock transactions = new ReentrantReadWriteLock();

    public Optional<Cart> find(String cartId) {
        return Optional.ofNullable(carts.get(cartId));
    }

    public void insert(Cart cart) {
        if (carts.putIfAbsent(cart.id(), cart) != null) {
            throw new IllegalStateException("Cart " + cart.id() + " already exists");
        }
    }

    /** Stores {@code updated} if the stored cart still has {@code expected}'s version. */
    public boolean replace(Cart expected, Cart updated) {
        transactions.readLock().lock();
        try {
            return swap(expected, updated);
        } finally {
            transactions.readLock().unlock();
        }
    }

    /** Both swaps happen, or neither: the stored versions must match both expected carts. */
    public boolean replaceBoth(Cart expectedA, Cart updatedA, Cart expectedB, Cart updatedB) {
        transactions.writeLock().lock();
        try {
            if (!isCurrent(expectedA) || !isCurrent(expectedB)) {
                return false;
            }
            carts.put(updatedA.id(), updatedA);
            carts.put(updatedB.id(), updatedB);
            return true;
        } finally {
            transactions.writeLock().unlock();
        }
    }

    /** Deletes carts matching {@code test}, each only if it has not changed in the meantime. */
    public int removeIf(Predicate<Cart> test) {
        transactions.readLock().lock();
        try {
            int removed = 0;
            for (Cart cart : carts.values()) {
                if (test.test(cart) && carts.remove(cart.id(), cart)) {
                    removed++;
                }
            }
            return removed;
        } finally {
            transactions.readLock().unlock();
        }
    }

    /** Deletes a cart nobody else has seen yet (a fresh cart that lost a race to be some customer's cart). */
    public void delete(Cart cart) {
        transactions.readLock().lock();
        try {
            carts.remove(cart.id(), cart);
        } finally {
            transactions.readLock().unlock();
        }
    }

    private boolean isCurrent(Cart expected) {
        Cart current = carts.get(expected.id());
        return current != null && current.version() == expected.version();
    }

    private boolean swap(Cart expected, Cart updated) {
        boolean[] swapped = {false};
        carts.computeIfPresent(expected.id(), (id, current) -> {
            if (current.version() != expected.version()) {
                return current;
            }
            swapped[0] = true;
            return updated;
        });
        return swapped[0];
    }
}
