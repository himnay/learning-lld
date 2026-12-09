package com.lld.ecommerce.flashsale;

/** Where a flash-sale claim is in its life. */
public enum ClaimStatus {
    /** One unit is the customer's until the claim expires. */
    ACTIVE,
    /** A checkout is using the claim: it cannot expire until that checkout succeeds or gives it back. */
    CHECKING_OUT,
    /** The order is placed and the unit belongs to it. */
    SPENT,
    /** Nobody checked out in time: the unit went back to the sale (or to general stock once the sale ended). */
    EXPIRED;

    public String label() {
        return name().toLowerCase().replace('_', ' ');
    }
}
