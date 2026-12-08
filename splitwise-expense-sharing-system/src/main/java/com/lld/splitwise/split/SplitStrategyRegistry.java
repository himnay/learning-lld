package com.lld.splitwise.split;

import com.lld.splitwise.model.SplitType;

import java.util.EnumMap;
import java.util.Map;

/** Factory/registry: maps a split type to its strategy. New types register without editing callers. */
public final class SplitStrategyRegistry {

    private final Map<SplitType, SplitStrategy> strategies = new EnumMap<>(SplitType.class);

    public static SplitStrategyRegistry withDefaults() {
        return new SplitStrategyRegistry()
                .register(new EqualSplitStrategy())
                .register(new ExactSplitStrategy())
                .register(new PercentSplitStrategy())
                .register(new ShareSplitStrategy());
    }

    public SplitStrategyRegistry register(SplitStrategy strategy) {
        strategies.put(strategy.type(), strategy);
        return this;
    }

    public SplitStrategy get(SplitType type) {
        SplitStrategy strategy = strategies.get(type);
        if (strategy == null) {
            throw new IllegalArgumentException("No strategy for " + type);
        }
        return strategy;
    }
}
