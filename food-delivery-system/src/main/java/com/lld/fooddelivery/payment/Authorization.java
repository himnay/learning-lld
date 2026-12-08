package com.lld.fooddelivery.payment;

import com.lld.fooddelivery.model.Money;

public record Authorization(String id, Money amount, boolean approved, String declineReason) { }
