package com.lld.splitwise.split;

import com.lld.splitwise.model.Money;
import com.lld.splitwise.model.Split;
import com.lld.splitwise.model.SplitInput;
import com.lld.splitwise.model.SplitType;

import java.util.List;

/** 100.00 / 3 = 33.34 + 33.33 + 33.33. */
public final class EqualSplitStrategy extends AbstractSplitStrategy {

    @Override
    public SplitType type() {
        return SplitType.EQUAL;
    }

    @Override
    protected List<Split> doSplit(Money total, List<SplitInput> participants) {
        return zip(participants, total.allocateEqually(participants.size()));
    }
}
