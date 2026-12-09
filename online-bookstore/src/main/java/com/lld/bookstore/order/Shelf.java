package com.lld.bookstore.order;

import com.lld.bookstore.model.Isbn;

import java.util.ArrayDeque;
import java.util.Deque;

/**
 * Everything about one edition's stock and release, guarded by the shelf's own lock. Digital editions have a shelf
 * too, for their release state and preorders, but never any copies.
 */
final class Shelf {

    final Isbn isbn;
    int onHand;
    int reserved;
    int received;
    int shipped;
    /** Released and its preorders processed. Volatile so the release job can find shelves without locking each. */
    volatile boolean onSale;
    /** Withdrawn from sale: no line may start waiting for it. Guarded by the shelf lock. */
    boolean closed;
    /** Paid lines waiting for copies, served strictly in order. */
    final Deque<OrderLine> waiting = new ArrayDeque<>();
    /** Preorder lines in the order they were placed. */
    final Deque<OrderLine> preorders = new ArrayDeque<>();

    Shelf(Isbn isbn, boolean onSale) {
        this.isbn = isbn;
        this.onSale = onSale;
    }

    int available() {
        return onHand - reserved;
    }
}
