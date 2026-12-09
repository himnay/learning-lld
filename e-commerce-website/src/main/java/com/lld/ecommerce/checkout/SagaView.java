package com.lld.ecommerce.checkout;

import java.util.List;

/** A checkout's saga log: where it is, what happened, and how it ended. */
public record SagaView(String checkoutId, SagaState state, List<String> history, String orderId, String failure,
                       int authorizationAttempts) {

    public SagaView {
        history = List.copyOf(history);
    }
}
