package com.lld.splitwise.split;

import com.lld.splitwise.model.Money;
import com.lld.splitwise.model.Split;
import com.lld.splitwise.model.SplitInput;
import com.lld.splitwise.model.SplitType;

import java.util.List;

/** Strategy pattern: turns a total and participant inputs into exact per-user amounts. */
public interface SplitStrategy {

    SplitType type();

    /** @throws InvalidSplitException if the inputs are inconsistent with the total */
    List<Split> split(Money total, List<SplitInput> participants);
}
