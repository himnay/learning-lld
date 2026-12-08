package com.lld.splitwise.split;

import com.lld.splitwise.model.Money;
import com.lld.splitwise.model.Split;
import com.lld.splitwise.model.SplitInput;
import com.lld.splitwise.model.SplitType;

import java.util.List;

public final class ExactSplitStrategy extends AbstractSplitStrategy {

    @Override
    public SplitType type() {
        return SplitType.EXACT;
    }

    @Override
    protected List<Split> doSplit(Money total, List<SplitInput> participants) {
        List<Split> splits = participants.stream()
                .map(p -> new Split(p.userId(), Money.of(requirePositiveValue(p))))
                .toList();
        Money sum = splits.stream().map(Split::amount).reduce(Money.ZERO, Money::plus);
        if (!sum.equals(total)) {
            throw new InvalidSplitException("Exact amounts add up to " + sum + ", expected " + total);
        }
        return splits;
    }
}
