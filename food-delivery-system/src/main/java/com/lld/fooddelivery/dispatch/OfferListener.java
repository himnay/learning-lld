package com.lld.fooddelivery.dispatch;

/** Delivers offers to partner apps (push notification in production). Called without any lock held. */
@FunctionalInterface
public interface OfferListener {

    void onOffer(Offer offer);

    static OfferListener none() {
        return offer -> { };
    }
}
