package com.lld.splitwise.split;

import com.lld.splitwise.model.Money;
import com.lld.splitwise.model.Split;
import com.lld.splitwise.model.SplitInput;
import com.lld.splitwise.model.SplitType;

import java.math.BigDecimal;
import java.util.List;

public final class PercentSplitStrategy extends AbstractSplitStrategy {

    private static final BigDecimal HUNDRED = BigDecimal.valueOf(100);

    @Override
    public SplitType type() {
        return SplitType.PERCENT;
    }

    @Override
    protected List<Split> doSplit(Money total, List<SplitInput> participants) {
        List<BigDecimal> percents = participants.stream().map(AbstractSplitStrategy::requirePositiveValue).toList();
        BigDecimal sum = percents.stream().reduce(BigDecimal.ZERO, BigDecimal::add);
        if (sum.compareTo(HUNDRED) != 0) {
            throw new InvalidSplitException("Percentages add up to " + sum + ", expected 100");
        }
        return zip(participants, total.allocate(percents));
    }
}
