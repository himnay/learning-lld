package com.lld.ecommerce.checkout;

/**
 * Called each time a saga records a step. A seam for fault injection: tests throw here to make the server "crash"
 * right after a step was recorded, then check that a retry or the recovery job finishes the job.
 */
@FunctionalInterface
public interface SagaHooks {

    SagaHooks NONE = (state, checkoutId) -> {
    };

    void reached(SagaState state, String checkoutId);
}
