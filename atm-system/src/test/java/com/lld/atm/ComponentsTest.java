package com.lld.atm;

import com.lld.atm.bank.PinHash;
import com.lld.atm.bank.PinHasher;
import com.lld.atm.bank.PinPolicy;
import com.lld.atm.hardware.CashDispenser;
import com.lld.atm.hardware.DepositModule;
import com.lld.atm.hardware.GreedyStrategy;
import com.lld.atm.hardware.MinCostStrategy;
import com.lld.atm.model.CardData;
import com.lld.atm.model.Luhn;
import com.lld.atm.model.Money;
import com.lld.atm.model.Note;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.time.LocalDate;
import java.time.YearMonth;
import java.util.List;
import java.util.Map;
import java.util.NavigableMap;
import java.util.Optional;
import java.util.Set;
import java.util.TreeMap;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class ComponentsTest {

    @Test
    @DisplayName("Greedy gives up when large notes run short, while dynamic programming finds a payout")
    void greedyGivesUpWhenLargeNotesRunShortWhileDynamicProgrammingFindsAPayout() {
        // Given
        NavigableMap<Integer, Integer> loaded = new TreeMap<>(Map.of(50, 1, 20, 3));

        // When
        Optional<Map<Integer, Integer>> greedy = new GreedyStrategy().plan(60, loaded, 40);
        Optional<Map<Integer, Integer>> dynamic = MinCostStrategy.fewestNotes().plan(60, loaded, 40);

        // Then
        assertThat(greedy).isEmpty();
        assertThat(dynamic).contains(Map.of(20, 3));
    }

    @Test
    @DisplayName("The fewest-notes plan uses the largest notes the cassettes can give")
    void theFewestNotesPlanUsesTheLargestNotesTheCassettesCanGive() {
        // Given
        NavigableMap<Integer, Integer> full = new TreeMap<>(Map.of(100, 10, 50, 10, 20, 10, 10, 10));
        NavigableMap<Integer, Integer> oneHundred = new TreeMap<>(Map.of(100, 1, 20, 50));

        // When / Then
        assertThat(MinCostStrategy.fewestNotes().plan(380, full, 40)).contains(Map.of(100, 3, 50, 1, 20, 1, 10, 1));
        assertThat(MinCostStrategy.fewestNotes().plan(380, oneHundred, 40)).contains(Map.of(100, 1, 20, 14));
        assertThat(MinCostStrategy.fewestNotes().plan(385, full, 40)).isEmpty();
    }

    @Test
    @DisplayName("The even-wear plan draws on fuller cassettes, unless that would overfill the presenter")
    void theEvenWearPlanDrawsOnFullerCassettesUnlessThatWouldOverfillThePresenter() {
        // Given
        NavigableMap<Integer, Integer> loaded = new TreeMap<>(Map.of(50, 2, 20, 100));

        // When / Then
        assertThat(MinCostStrategy.fewestNotes().plan(100, loaded, 40)).contains(Map.of(50, 2));
        assertThat(MinCostStrategy.evenWear().plan(100, loaded, 40)).contains(Map.of(20, 5));
        assertThat(MinCostStrategy.evenWear().plan(100, loaded, 3)).contains(Map.of(50, 2));
    }

    @Test
    @DisplayName("A payout never has more notes than the presenter holds")
    void aPayoutNeverHasMoreNotesThanThePresenterHolds() {
        // Given
        NavigableMap<Integer, Integer> onlyTwenties = new TreeMap<>(Map.of(20, 100));

        // When / Then
        assertThat(MinCostStrategy.fewestNotes().plan(100, onlyTwenties, 5)).contains(Map.of(20, 5));
        assertThat(MinCostStrategy.fewestNotes().plan(120, onlyTwenties, 5)).isEmpty();
        assertThat(new GreedyStrategy().plan(120, onlyTwenties, 5)).isEmpty();
    }

    @Test
    @DisplayName("The dispenser suggests the nearest amounts it can pay out")
    void theDispenserSuggestsTheNearestAmountsItCanPayOut() {
        // Given
        CashDispenser dispenser = new CashDispenser(MinCostStrategy.fewestNotes(), 40);
        dispenser.load(50, 10);
        dispenser.load(20, 10);

        // When / Then
        assertThat(dispenser.plan(30)).isEmpty();
        assertThat(dispenser.nearestPayable(30, 500)).containsExactly(20, 40);
        assertThat(dispenser.nearestPayable(10, 500)).containsExactly(20);
        assertThat(dispenser.nearestPayable(510, 500)).containsExactly(500);
    }

    @Test
    @DisplayName("A jam pays out only part of the notes and puts the dispenser out of order until cleared")
    void aJamPaysOutOnlyPartOfTheNotesAndPutsTheDispenserOutOfOrderUntilCleared() {
        // Given
        CashDispenser dispenser = new CashDispenser(MinCostStrategy.fewestNotes(), 40);
        dispenser.load(20, 10);
        dispenser.jamAfter(2);

        // When
        Map<Integer, Integer> out = dispenser.dispense(Map.of(20, 5));

        // Then
        assertThat(out).isEqualTo(Map.of(20, 2));
        assertThat(dispenser.isAvailable()).isFalse();
        assertThat(dispenser.fault()).contains("note jam");
        assertThat(dispenser.notesLeft()).isEqualTo(Map.of(20, 8));
        assertThatThrownBy(() -> dispenser.dispense(Map.of(20, 1))).hasMessage("The dispenser is out of order: note jam");

        // When
        dispenser.clearFault();

        // Then
        assertThat(dispenser.isAvailable()).isTrue();
    }

    @Test
    @DisplayName("Every note loaded is in a cassette, was taken by a customer, or sits in the purge bin")
    void everyNoteLoadedIsInACassetteWasTakenByACustomerOrSitsInThePurgeBin() {
        // Given
        CashDispenser dispenser = new CashDispenser(MinCostStrategy.fewestNotes(), 40);
        dispenser.load(50, 10);
        dispenser.load(20, 10);
        Map<Integer, Integer> taken = dispenser.dispense(dispenser.plan(120).orElseThrow());
        Map<Integer, Integer> leftInTray = dispenser.dispense(dispenser.plan(70).orElseThrow());

        // When
        dispenser.retract(leftInTray);

        // Then
        Money inCassettes = CashDispenser.valueOf(dispenser.notesLeft());
        Money purged = CashDispenser.valueOf(dispenser.notesRetracted());
        assertThat(inCassettes.plus(CashDispenser.valueOf(taken)).plus(purged))
                .isEqualTo(CashDispenser.valueOf(dispenser.notesLoaded()))
                .isEqualTo(Money.ofUnits(700));
        assertThat(dispenser.notesRetracted()).isEqualTo(Map.of(50, 1, 20, 1));
        assertThat(dispenser.notesPaidOut()).isEqualTo(Map.of(50, 3, 20, 2));
    }

    @Test
    @DisplayName("The deposit module keeps genuine notes it knows, hands back the rest and stops when full")
    void theDepositModuleKeepsGenuineNotesItKnowsHandsBackTheRestAndStopsWhenFull() {
        // Given
        DepositModule module = new DepositModule(Set.of(10, 20, 50, 100), 5);

        // When
        DepositModule.Count count = module.count(List.of(Note.of(50), Note.of(20), Note.counterfeit(50), Note.of(7),
                Note.of(20)));

        // Then
        assertThat(count.accepted()).isEqualTo(Map.of(50, 1, 20, 2));
        assertThat(count.total()).isEqualTo(Money.ofUnits(90));
        assertThat(count.rejected()).containsExactly(Note.counterfeit(50), Note.of(7));

        // When
        module.store(count.accepted());
        boolean roomForTwo = module.hasRoomFor(2);
        boolean roomForThree = module.hasRoomFor(3);
        module.store(Map.of(100, 2));

        // Then
        assertThat(roomForTwo).isTrue();
        assertThat(roomForThree).isFalse();
        assertThat(module.isAvailable()).isFalse();
        assertThatThrownBy(() -> module.store(Map.of(10, 1))).hasMessage("The deposit bin is full");

        // When
        Map<Integer, Integer> collected = module.collect();

        // Then
        assertThat(collected).isEqualTo(Map.of(100, 2, 50, 1, 20, 2));
        assertThat(module.isAvailable()).isTrue();
    }

    @Test
    @DisplayName("Card numbers carry a Luhn check digit that catches misreads")
    void cardNumbersCarryALuhnCheckDigitThatCatchesMisreads() {
        // When / Then
        assertThat(Luhn.isValid("79927398713")).isTrue();
        assertThat(Luhn.isValid("4111111111111111")).isTrue();
        assertThat(Luhn.isValid("4111111111111112")).isFalse();
        assertThat(Luhn.checkDigit("411111111111111")).isEqualTo('1');
    }

    @Test
    @DisplayName("Card data shows only the last four digits and knows when it has expired")
    void cardDataShowsOnlyTheLastFourDigitsAndKnowsWhenItHasExpired() {
        // Given
        CardData card = new CardData("4111111111111111", YearMonth.of(2028, 5));

        // When / Then
        assertThat(card.toString()).isEqualTo("Card[**** 1111, 2028-05]");
        assertThat(card.bin()).isEqualTo("411111");
        assertThat(card.isExpiredOn(LocalDate.of(2028, 5, 31))).isFalse();
        assertThat(card.isExpiredOn(LocalDate.of(2028, 6, 1))).isTrue();
    }

    @Test
    @DisplayName("PINs are stored as salted hashes that accept only the right PIN and never print it")
    void pinsAreStoredAsSaltedHashesThatAcceptOnlyTheRightPinAndNeverPrintIt() {
        // Given
        PinHasher hasher = new PinHasher(1_000);

        // When
        PinHash first = hasher.hash("4831");
        PinHash second = hasher.hash("4831");

        // Then
        assertThat(hasher.matches("4831", first)).isTrue();
        assertThat(hasher.matches("4831", second)).isTrue();
        assertThat(hasher.matches("4832", first)).isFalse();
        assertThat(hasher.matches(null, first)).isFalse();
        assertThat(first.toString()).isEqualTo("PinHash[redacted]");
    }

    @Test
    @DisplayName("PIN rules refuse wrong lengths and PINs that are easy to guess")
    void pinRulesRefuseWrongLengthsAndPinsThatAreEasyToGuess() {
        // When / Then
        assertThat(PinPolicy.isEasyToGuess("1111")).isTrue();
        assertThat(PinPolicy.isEasyToGuess("1234")).isTrue();
        assertThat(PinPolicy.isEasyToGuess("98765")).isTrue();
        assertThat(PinPolicy.isEasyToGuess("4831")).isFalse();
        assertThatThrownBy(() -> PinPolicy.requireValid("12a4")).hasMessage("A PIN has 4 to 6 digits");
        assertThatThrownBy(() -> PinPolicy.requireValid("123")).hasMessage("A PIN has 4 to 6 digits");
        assertThatThrownBy(() -> PinPolicy.requireValid("2222")).hasMessage("Choose a PIN that is harder to guess");
    }
}
