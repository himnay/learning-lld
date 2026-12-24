package com.lld.splitwise;

import com.lld.splitwise.model.Expense;
import com.lld.splitwise.model.ExpenseKind;
import com.lld.splitwise.model.ExpenseRequest;
import com.lld.splitwise.model.Group;
import com.lld.splitwise.model.Money;
import com.lld.splitwise.model.SplitInput;
import com.lld.splitwise.model.SplitType;
import com.lld.splitwise.model.Transaction;
import com.lld.splitwise.model.User;
import com.lld.splitwise.service.SplitwiseService;
import com.lld.splitwise.simplify.OptimalDebtSimplifier;
import com.lld.splitwise.split.SplitStrategyRegistry;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.Random;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.atomic.AtomicInteger;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class SplitwiseServiceTest {

    private SplitwiseService service;
    private String a;
    private String b;
    private String c;
    private Group trip;

    @BeforeEach
    void setUp() {
        service = new SplitwiseService(SplitStrategyRegistry.withDefaults(), new OptimalDebtSimplifier(16),
                Clock.fixed(Instant.parse("2026-02-01T00:00:00Z"), ZoneOffset.UTC));
        a = service.registerUser("Asha", "asha@example.com").id();
        b = service.registerUser("Bilal", "bilal@example.com").id();
        c = service.registerUser("Chen", "chen@example.com").id();
        trip = service.createGroup("Goa trip", List.of(a, b, c));
    }

    private Expense equal(String key, String payer, String amount, String... participants) {
        return service.addExpense(ExpenseRequest.equal(key, trip.id(), "dinner", payer, Money.of(amount), List.of(participants)));
    }

    @Test
    @DisplayName("Equal expense makes everyone else owe the payer")
    void equalExpenseMakesEveryoneElseOweThePayer() {
        // When
        equal("k1", a, "90", a, b, c);

        // Then
        assertThat(service.amountOwed(trip.id(), b, a)).isEqualTo(Money.of("30"));
        assertThat(service.amountOwed(trip.id(), c, a)).isEqualTo(Money.of("30"));
        Map<String, Money> net = service.netBalances(trip.id());
        assertThat(net).containsEntry(a, Money.of("60")).containsEntry(b, Money.of("-30"));
        assertThat(net.values().stream().reduce(Money.ZERO, Money::plus)).isEqualTo(Money.ZERO);
    }

    @Test
    @DisplayName("Payer does not have to be a participant")
    void payerDoesNotHaveToBeAParticipant() {
        // When
        equal("k1", a, "50", b, c);

        // Then
        assertThat(service.amountOwed(trip.id(), b, a)).isEqualTo(Money.of("25"));
        assertThat(service.netBalances(trip.id())).containsEntry(a, Money.of("50"));
    }

    @Test
    @DisplayName("Opposing debts between two people are netted")
    void opposingDebtsBetweenTwoPeopleAreNetted() {
        // Given
        equal("k1", a, "60", a, b);  // b owes a 30

        // When
        equal("k2", b, "100", a, b); // a owes b 50

        // Then
        assertThat(service.amountOwed(trip.id(), a, b)).isEqualTo(Money.of("20"));
        assertThat(service.amountOwed(trip.id(), b, a)).isEqualTo(Money.of("-20"));
        assertThat(service.pairwiseDebts(trip.id())).containsExactly(new Transaction(a, b, Money.of("20")));
    }

    @Test
    @DisplayName("Outsiders cannot pay or participate")
    void outsidersCannotPayOrParticipate() {
        // Given
        String outsider = service.registerUser("Dev", "dev@example.com").id();

        // When / Then
        assertThatThrownBy(() -> equal("k1", outsider, "10", a, b)).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> equal("k2", a, "10", a, outsider)).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> service.registerUser("Asha 2", " ASHA@example.com"))
                .isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    @DisplayName("Retried request does not create a second expense")
    void retriedRequestDoesNotCreateASecondExpense() {
        // Given
        Expense first = equal("save-click-1", a, "90", a, b, c);

        // When
        Expense retry = equal("save-click-1", a, "90", a, b, c);

        // Then
        assertThat(retry).isSameAs(first);
        assertThat(service.ledger(trip.id())).hasSize(1);
        assertThatThrownBy(() -> equal("save-click-1", a, "120", a, b, c))
                .isInstanceOf(IllegalStateException.class).hasMessageContaining("different request");
    }

    @Test
    @DisplayName("Delete appends a reversal and restores balances")
    void deleteAppendsAReversalAndRestoresBalances() {
        // Given
        Expense dinner = equal("k1", a, "90", a, b, c);

        // When
        Expense reversal = service.deleteExpense(trip.id(), dinner.id());

        // Then
        assertThat(reversal.kind()).isEqualTo(ExpenseKind.REVERSAL);
        assertThat(reversal.reversalOf()).isEqualTo(dinner.id());
        assertThat(service.netBalances(trip.id())).isEmpty();
        assertThat(service.ledger(trip.id())).hasSize(2);                 // history kept
        assertThat(service.deleteExpense(trip.id(), dinner.id())).isSameAs(reversal); // idempotent
        assertThatThrownBy(() -> service.deleteExpense(trip.id(), reversal.id())).isInstanceOf(IllegalArgumentException.class);
        assertThat(service.verifyLedger(trip.id())).isTrue();
    }

    @Test
    @DisplayName("Settle up reduces debt and rejects overpayment")
    void settleUpReducesDebtAndRejectsOverpayment() {
        // Given
        equal("k1", a, "90", a, b, c); // b owes a 30

        // When
        service.settleUp("pay-1", trip.id(), b, a, Money.of("10"));

        // Then
        assertThat(service.amountOwed(trip.id(), b, a)).isEqualTo(Money.of("20"));

        assertThatThrownBy(() -> service.settleUp("pay-2", trip.id(), b, a, Money.of("25")))
                .isInstanceOf(IllegalStateException.class).hasMessageContaining("only 20.00");
        assertThatThrownBy(() -> service.settleUp("pay-3", trip.id(), a, b, Money.of("1")))
                .isInstanceOf(IllegalStateException.class);

        // When
        service.settleUp("pay-4", trip.id(), b, a, Money.of("20"));

        // Then
        assertThat(service.amountOwed(trip.id(), b, a)).isEqualTo(Money.ZERO);
        assertThat(service.verifyLedger(trip.id())).isTrue();
    }

    @Test
    @DisplayName("Member with an open balance cannot leave")
    void memberWithAnOpenBalanceCannotLeave() {
        // Given
        equal("k1", a, "90", a, b, c);

        // When / Then
        assertThatThrownBy(() -> service.removeMember(trip.id(), b)).isInstanceOf(IllegalStateException.class);

        // When
        service.settleUp("pay", trip.id(), b, a, Money.of("30"));

        // Then
        assertThat(service.removeMember(trip.id(), b).memberIds()).doesNotContain(b);
    }

    @Test
    @DisplayName("Suggested settlements use the fewest payments")
    void suggestedSettlementsUseTheFewestPayments() {
        // Given
        String d = service.registerUser("Dee", "dee@example.com").id();
        String e = service.registerUser("Eli", "eli@example.com").id();
        service.addMember(trip.id(), d);
        service.addMember(trip.id(), e);
        service.addExpense(exact("k1", a, "10", e, "10"));   // E owes A 10
        service.addExpense(exact("k2", b, "9", d, "9"));     // D owes B 9
        service.addExpense(exact("k3", c, "8", d, "8"));     // D owes C 8

        // When
        List<Transaction> plan = service.suggestedSettlements(trip.id());

        // Then
        assertThat(plan).hasSize(3);
        DebtSimplifierTest.assertSettles(service.netBalances(trip.id()), plan);
    }

    @Test
    @DisplayName("Every suggested payment can be recorded, and then nobody owes anything")
    void theSuggestedPlanCanBePaid() {
        // Given: a owes b and b owes c, so the plan is a -> c, who share no expense
        equal("k1", b, "10", a);
        equal("k2", c, "10", b);
        assertThat(service.suggestedSettlements(trip.id())).containsExactly(new Transaction(a, c, Money.of("10")));

        // When
        service.settleUp("pay", trip.id(), a, c, Money.of("10"));

        // Then
        assertThat(service.netBalances(trip.id())).isEmpty();
        assertThat(service.pairwiseDebts(trip.id())).isEmpty();
        assertThat(service.verifyLedger(trip.id())).isTrue();
        assertThat(service.removeMember(trip.id(), b).memberIds()).doesNotContain(b);
    }

    @Test
    @DisplayName("Debts in a circle cancel out, so everyone is settled")
    void debtsInACircleCancelOut() {
        // When: a owes b, b owes c, c owes a
        equal("k1", b, "10", a);
        equal("k2", c, "10", b);
        equal("k3", a, "10", c);

        // Then
        assertThat(service.suggestedSettlements(trip.id())).isEmpty();
        assertThat(service.pairwiseDebts(trip.id())).isEmpty();
        assertThat(service.removeMember(trip.id(), a).memberIds()).doesNotContain(a);
    }

    @Test
    @DisplayName("Random groups can always pay their plan, in parts too, without losing a cent")
    void randomPlansCanBePaid() {
        Random random = new Random(7);
        for (int round = 0; round < 200; round++) {
            // Given
            List<String> people = new ArrayList<>(List.of(a, b, c));
            for (int i = 0; i < 4; i++) {
                people.add(service.registerUser("P", "p" + round + "-" + i + "@example.com").id());
            }
            String group = service.createGroup("G", people).id();
            for (int i = 0; i < 8; i++) {
                Collections.shuffle(people, random);
                service.addExpense(ExpenseRequest.equal("k" + i, group, "x", people.getFirst(),
                        Money.ofCents(1 + random.nextInt(9_999)), people.subList(0, 1 + random.nextInt(7))));
            }

            // When: each payment is made in two parts
            int key = 0;
            for (Transaction payment : service.suggestedSettlements(group)) {
                Money half = Money.ofCents((payment.amount().cents() + 1) / 2);
                service.settleUp("pay" + key++, group, payment.from(), payment.to(), half);
                Money rest = payment.amount().minus(half);
                if (rest.isPositive()) {
                    service.settleUp("pay" + key++, group, payment.from(), payment.to(), rest);
                }
                assertThat(service.netBalances(group).values().stream().reduce(Money.ZERO, Money::plus))
                        .isEqualTo(Money.ZERO);
            }

            // Then
            assertThat(service.pairwiseDebts(group)).isEmpty();
            assertThat(service.verifyLedger(group)).isTrue();
        }
    }

    @Test
    @DisplayName("Deleting an expense cannot give a person who left a new balance")
    void deleteNeedsEveryoneStillInTheGroup() {
        // Given
        Expense dinner = equal("k1", a, "90", a, b, c);
        service.settleUp("pay", trip.id(), b, a, Money.of("30"));
        service.removeMember(trip.id(), b);

        // When / Then
        assertThatThrownBy(() -> service.deleteExpense(trip.id(), dinner.id()))
                .isInstanceOf(IllegalArgumentException.class).hasMessageContaining("not a member");
        assertThat(service.netBalances(trip.id())).containsOnlyKeys(a, c);

        // When: b comes back
        service.addMember(trip.id(), b);
        service.deleteExpense(trip.id(), dinner.id());

        // Then: b paid 30 for a dinner that no longer counts
        assertThat(service.amountOwed(trip.id(), a, b)).isEqualTo(Money.of("30"));
    }

    @Test
    @DisplayName("A payment needs a key, or a double tap would pay twice")
    void settleUpNeedsAKey() {
        // Given
        equal("k1", a, "90", a, b, c);

        // When / Then
        assertThatThrownBy(() -> service.settleUp(null, trip.id(), b, a, Money.of("10")))
                .isInstanceOf(NullPointerException.class).hasMessageContaining("idempotencyKey");
        assertThat(service.amountOwed(trip.id(), b, a)).isEqualTo(Money.of("30"));
    }

    @Test
    @DisplayName("Many retries at the same moment create one expense")
    void simultaneousRetriesCreateOneExpense() throws Exception {
        // When
        List<Future<Expense>> results = new ArrayList<>();
        try (ExecutorService pool = Executors.newVirtualThreadPerTaskExecutor()) {
            for (int i = 0; i < 200; i++) {
                results.add(pool.submit(() -> equal("same", a, "90", a, b, c)));
            }
        }

        // Then
        Expense first = results.getFirst().get();
        for (Future<Expense> result : results) {
            assertThat(result.get()).isSameAs(first);
        }
        assertThat(service.ledger(trip.id())).containsExactly(first);
    }

    @Test
    @DisplayName("Concurrent expenses keep balances exact")
    void concurrentExpensesKeepBalancesExact() throws InterruptedException {
        // When
        try (ExecutorService pool = Executors.newVirtualThreadPerTaskExecutor()) {
            for (int i = 0; i < 1_000; i++) {
                String key = "k" + i;
                pool.submit(() -> equal(key, a, "3", a, b, c));
            }
        }

        // Then
        assertThat(service.ledger(trip.id())).hasSize(1_000);
        assertThat(service.amountOwed(trip.id(), b, a)).isEqualTo(Money.of("1000"));
        assertThat(service.amountOwed(trip.id(), c, a)).isEqualTo(Money.of("1000"));
        assertThat(service.verifyLedger(trip.id())).isTrue();
    }

    @Test
    @DisplayName("Listeners see each new entry exactly once")
    void listenersSeeEachNewEntryExactlyOnce() {
        // Given
        AtomicInteger events = new AtomicInteger();
        service.addListener(entry -> events.incrementAndGet());
        service.addListener(entry -> {
            throw new RuntimeException("broken listener must not break expenses");
        });

        equal("k1", a, "90", a, b, c);

        // When
        equal("k1", a, "90", a, b, c);

        // Then
        assertThat(events.get()).isEqualTo(1);
    }

    private ExpenseRequest exact(String key, String payer, String amount, String debtor, String share) {
        return new ExpenseRequest(key, trip.id(), "item", payer, Money.of(amount), SplitType.EXACT,
                List.of(SplitInput.of(debtor, share)));
    }

    @Test
    @DisplayName("Overall balance sums every group")
    void overallBalanceSumsEveryGroup() {
        // Given
        Group flat = service.createGroup("Flat", List.of(a, b));

        // When
        equal("k1", a, "90", a, b, c);                       // trip: a is owed 60
        service.addExpense(ExpenseRequest.equal("k2", flat.id(), "rent", b, Money.of("100"), List.of(a, b))); // flat: a owes 50

        // Then
        assertThat(service.overallBalance(a)).isEqualTo(Money.of("10"));
        assertThat(service.overallBalance(b)).isEqualTo(Money.of("20"));
    }

    @Test
    @DisplayName("Registered users have normalised emails")
    void registeredUsersHaveNormalisedEmails() {
        // When
        User user = service.registerUser("Zed", "  Zed@Example.COM ");

        // Then
        assertThat(user.email()).isEqualTo("zed@example.com");
    }

    @Test
    @DisplayName("A failed registration does not block the email")
    void aFailedRegistrationDoesNotBlockTheEmail() {
        // Given
        assertThatThrownBy(() -> service.registerUser(null, "zed@example.com")).isInstanceOf(NullPointerException.class);

        // When / Then
        assertThat(service.registerUser("Zed", "zed@example.com").name()).isEqualTo("Zed");
    }
}
