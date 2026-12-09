package com.lld.ecommerce.inventory;

import com.lld.ecommerce.CommerceException;

/** The sweeper took a hold's stock back before the hold was committed. */
public final class ReservationExpiredException extends CommerceException {

    public ReservationExpiredException(String id) {
        super("The hold " + id + " expired and its stock was given back");
    }
}
