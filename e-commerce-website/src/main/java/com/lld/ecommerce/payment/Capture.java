package com.lld.ecommerce.payment;

/** The provider's answer to a request to take money from a hold. */
public record Capture(boolean succeeded, String id, String reason) {

    public static Capture success(String id) {
        return new Capture(true, id, null);
    }

    public static Capture failure(String reason) {
        return new Capture(false, null, reason);
    }
}
