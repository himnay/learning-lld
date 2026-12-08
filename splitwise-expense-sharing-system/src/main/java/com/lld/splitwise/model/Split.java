package com.lld.splitwise.model;

import java.util.Objects;

/** Resolved share: {@code userId} owes {@code amount} of the expense. */
public record Split(String userId, Money amount) {

    public Split {
        Objects.requireNonNull(userId, "userId");
        Objects.requireNonNull(amount, "amount");
    }
}
