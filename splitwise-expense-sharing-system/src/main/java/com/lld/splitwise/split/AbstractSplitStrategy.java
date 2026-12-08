package com.lld.splitwise.split;

import com.lld.splitwise.model.Money;
import com.lld.splitwise.model.Split;
import com.lld.splitwise.model.SplitInput;

import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

/**
 * Template method: shared validation, then a type-specific {@link #doSplit}. Participants are
 * sorted by user id first, so who receives the leftover cent never depends on input order.
 */
public abstract class AbstractSplitStrategy implements SplitStrategy {

    @Override
    public final List<Split> split(Money total, List<SplitInput> participants) {
        if (total == null || !total.isPositive()) {
            throw new InvalidSplitException("Total must be positive");
        }
        if (participants == null || participants.isEmpty()) {
            throw new InvalidSplitException("At least one participant is required");
        }
        Set<String> seen = new HashSet<>();
        for (SplitInput input : participants) {
            if (!seen.add(input.userId())) {
                throw new InvalidSplitException("Duplicate participant " + input.userId());
            }
        }
        List<SplitInput> ordered = new ArrayList<>(participants);
        ordered.sort(Comparator.comparing(SplitInput::userId));
        List<Split> splits = doSplit(total, ordered);
        Money sum = splits.stream().map(Split::amount).reduce(Money.ZERO, Money::plus);
        if (!sum.equals(total)) {
            throw new IllegalStateException("Bug: splits sum to " + sum + " not " + total); // invariant
        }
        return splits;
    }

    protected abstract List<Split> doSplit(Money total, List<SplitInput> participants);

    protected static BigDecimal requirePositiveValue(SplitInput input) {
        if (input.value() == null || input.value().signum() <= 0) {
            throw new InvalidSplitException("Value for " + input.userId() + " must be positive");
        }
        return input.value();
    }

    protected static List<Split> zip(List<SplitInput> participants, List<Money> amounts) {
        List<Split> splits = new ArrayList<>(participants.size());
        for (int i = 0; i < participants.size(); i++) {
            splits.add(new Split(participants.get(i).userId(), amounts.get(i)));
        }
        return splits;
    }
}
