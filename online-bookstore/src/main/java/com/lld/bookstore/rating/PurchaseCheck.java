package com.lld.bookstore.rating;

/** Answers whether a customer has paid for any edition of a work: such reviews carry a "verified purchase" badge. */
@FunctionalInterface
public interface PurchaseCheck {

    boolean hasBought(String customerId, String workId);
}
