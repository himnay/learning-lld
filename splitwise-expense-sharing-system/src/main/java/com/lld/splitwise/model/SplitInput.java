package com.lld.splitwise.model;

import java.math.BigDecimal;
import java.util.Objects;

/**
 * One participant in a split request. {@code value} means: ignored for EQUAL, an amount for
 * EXACT, a percentage for PERCENT, a weight for SHARE.
 */
public record SplitInput(String userId, BigDecimal value) {

    public SplitInput {
        Objects.requireNonNull(userId, "userId");
    }

    public static SplitInput of(String userId) {
        return new SplitInput(userId, null);
    }

    public static SplitInput of(String userId, String value) {
        return new SplitInput(userId, new BigDecimal(value));
    }
}
