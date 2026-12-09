package com.lld.ecommerce.payment;

/** The provider's answer to a request for a hold on the card. */
public record Authorization(boolean approved, String id, String reason) {

    public static Authorization approve(String id) {
        return new Authorization(true, id, null);
    }

    public static Authorization decline(String reason) {
        return new Authorization(false, null, reason);
    }
}
