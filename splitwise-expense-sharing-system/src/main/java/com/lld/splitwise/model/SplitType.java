package com.lld.splitwise.model;

public enum SplitType {
    /** Everyone pays the same; leftover cents go to the first participants (by user id). */
    EQUAL,
    /** Each participant's amount is given; must add up to the total. */
    EXACT,
    /** Percentages; must add up to exactly 100. */
    PERCENT,
    /** Weights such as 2:1:1 (e.g. a couple counts twice). */
    SHARE
}
