package com.lld.bookstore.order;

/** The processor's answer to a charge. */
public record Charge(String id, boolean approved, String declineReason) {
}
