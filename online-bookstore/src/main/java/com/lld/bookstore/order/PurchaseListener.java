package com.lld.bookstore.order;

import java.time.Instant;
import java.util.Collection;

/** Told when a customer has paid for works. Called outside every order and stock lock; must not call back into orders. */
public interface PurchaseListener {

    /** @param workIds the works paid for, editions folded into their work */
    void purchased(String customerId, Collection<String> workIds, Instant at);
}
