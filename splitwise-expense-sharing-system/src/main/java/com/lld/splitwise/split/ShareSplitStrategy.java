package com.lld.splitwise.split;

import com.lld.splitwise.model.Money;
import com.lld.splitwise.model.Split;
import com.lld.splitwise.model.SplitInput;
import com.lld.splitwise.model.SplitType;

import java.math.BigDecimal;
import java.util.List;

/** Weights such as 2:1:1. Also covers itemised bills (weights = what each person ordered). */
public final class ShareSplitStrategy extends AbstractSplitStrategy {

    @Override
    public SplitType type() {
        return SplitType.SHARE;
    }

    @Override
    protected List<Split> doSplit(Money total, List<SplitInput> participants) {
        List<BigDecimal> weights = participants.stream().map(AbstractSplitStrategy::requirePositiveValue).toList();
        return zip(participants, total.allocate(weights));
    }
}
