package com.lld.fooddelivery.order;

/** Observer of order events. Called after the order's lock is released; failures are logged, not rethrown. */
@FunctionalInterface
public interface OrderListener {

    void onEvent(OrderEvent event);
}
