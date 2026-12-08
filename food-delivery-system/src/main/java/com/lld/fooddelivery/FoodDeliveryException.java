package com.lld.fooddelivery;

/** A request that breaks a business rule. The message is written for the person who made the request. */
public class FoodDeliveryException extends RuntimeException {

    public FoodDeliveryException(String message) {
        super(message);
    }
}
