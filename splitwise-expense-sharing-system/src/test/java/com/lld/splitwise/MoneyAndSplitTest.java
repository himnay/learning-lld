package com.lld.splitwise;

import com.lld.splitwise.model.Money;
import com.lld.splitwise.model.Split;
import com.lld.splitwise.model.SplitInput;
import com.lld.splitwise.split.InvalidSplitException;
import com.lld.splitwise.split.SplitStrategyRegistry;
import com.lld.splitwise.model.SplitType;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.List;
import java.util.Random;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class MoneyAndSplitTest {

    private final SplitStrategyRegistry splits = SplitStrategyRegistry.withDefaults();

    @Test
    @DisplayName("Equal split gives leftover cents to the first participants")
    void equalSplitGivesLeftoverCentsToTheFirstParticipants() {
        // When / Then
        assertThat(Money.of("100").allocateEqually(3))
                .containsExactly(Money.of("33.34"), Money.of("33.33"), Money.of("33.33"));
    }

    @Test
    @DisplayName("Leftover cent depends on user id, not on input order")
    void leftoverCentDependsOnUserIdNotOnInputOrder() {
        // When
        List<Split> result = splits.get(SplitType.EQUAL).split(Money.of("0.10"),
                List.of(SplitInput.of("U3"), SplitInput.of("U1"), SplitInput.of("U2")));

        // Then
        assertThat(result).containsExactly(
                new Split("U1", Money.of("0.04")), new Split("U2", Money.of("0.03")), new Split("U3", Money.of("0.03")));
    }

    @Test
    @DisplayName("Allocation always adds up to the total")
    void allocationAlwaysAddsUpToTheTotal() {
        // Given
        Random random = new Random(7);

        // When / Then
        for (int i = 0; i < 1_000; i++) {
            Money total = Money.ofCents(1 + random.nextInt(1_000_000));
            List<BigDecimal> weights = new ArrayList<>();
            int n = 1 + random.nextInt(12);
            for (int j = 0; j < n; j++) {
                weights.add(BigDecimal.valueOf(1 + random.nextInt(10_000), random.nextInt(3)));
            }
            Money sum = total.allocate(weights).stream().reduce(Money.ZERO, Money::plus);
            assertThat(sum).isEqualTo(total);
        }
    }

    @Test
    @DisplayName("Rejects amounts with more than two decimals")
    void rejectsAmountsWithMoreThanTwoDecimals() {
        // When / Then
        assertThatThrownBy(() -> Money.of("10.005")).isInstanceOf(IllegalArgumentException.class);
        assertThat(Money.of("10.50")).isEqualTo(Money.of("10.5"));
    }

    @Test
    @DisplayName("Percent split handles fractional percentages and must total 100")
    void percentSplitHandlesFractionalPercentagesAndMustTotalHundred() {
        // When
        List<Split> result = splits.get(SplitType.PERCENT).split(Money.of("100"),
                List.of(SplitInput.of("A", "33.33"), SplitInput.of("B", "33.33"), SplitInput.of("C", "33.34")));

        // Then
        assertThat(result).extracting(Split::amount)
                .containsExactly(Money.of("33.33"), Money.of("33.33"), Money.of("33.34"));

        assertThatThrownBy(() -> splits.get(SplitType.PERCENT).split(Money.of("100"),
                List.of(SplitInput.of("A", "50"), SplitInput.of("B", "40"))))
                .isInstanceOf(InvalidSplitException.class);
    }

    @Test
    @DisplayName("Exact split must add up to the total")
    void exactSplitMustAddUpToTheTotal() {
        // When / Then
        assertThatThrownBy(() -> splits.get(SplitType.EXACT).split(Money.of("100"),
                List.of(SplitInput.of("A", "60"), SplitInput.of("B", "30"))))
                .isInstanceOf(InvalidSplitException.class).hasMessageContaining("90.00");
    }

    @Test
    @DisplayName("Share split uses weights")
    void shareSplitUsesWeights() {
        // When
        List<Split> result = splits.get(SplitType.SHARE).split(Money.of("100"),
                List.of(SplitInput.of("A", "2"), SplitInput.of("B", "1"), SplitInput.of("C", "1")));

        // Then
        assertThat(result).extracting(Split::amount).containsExactly(Money.of("50"), Money.of("25"), Money.of("25"));
    }

    @Test
    @DisplayName("Rejects duplicate or non-positive participants")
    void rejectsDuplicateOrNonPositiveParticipants() {
        // When / Then
        assertThatThrownBy(() -> splits.get(SplitType.EQUAL).split(Money.of("10"),
                List.of(SplitInput.of("A"), SplitInput.of("A")))).isInstanceOf(InvalidSplitException.class);
        assertThatThrownBy(() -> splits.get(SplitType.SHARE).split(Money.of("10"),
                List.of(SplitInput.of("A", "0"), SplitInput.of("B", "1")))).isInstanceOf(InvalidSplitException.class);
        assertThatThrownBy(() -> splits.get(SplitType.EXACT).split(Money.of("10"),
                List.of(SplitInput.of("A", "-5"), SplitInput.of("B", "15")))).isInstanceOf(InvalidSplitException.class);
    }
}
