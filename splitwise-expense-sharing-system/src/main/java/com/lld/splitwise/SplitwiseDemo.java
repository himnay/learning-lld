package com.lld.splitwise;

import com.lld.splitwise.model.Expense;
import com.lld.splitwise.model.ExpenseRequest;
import com.lld.splitwise.model.Group;
import com.lld.splitwise.model.Money;
import com.lld.splitwise.model.SplitInput;
import com.lld.splitwise.model.SplitType;
import com.lld.splitwise.model.Transaction;
import com.lld.splitwise.service.SplitwiseService;
import com.lld.splitwise.simplify.GreedyDebtSimplifier;
import com.lld.splitwise.simplify.OptimalDebtSimplifier;
import com.lld.splitwise.split.SplitStrategyRegistry;

import java.time.Clock;
import java.util.List;

public final class SplitwiseDemo {

    public static void main(String[] args) {
        SplitwiseService service = new SplitwiseService(SplitStrategyRegistry.withDefaults(),
                new OptimalDebtSimplifier(16), Clock.systemUTC());
        service.addListener(entry -> System.out.println("  [notify] " + entry.kind() + " " + entry.description()
                + " " + entry.amount() + " paid by " + entry.paidBy()));

        String asha = service.registerUser("Asha", "asha@example.com").id();
        String bilal = service.registerUser("Bilal", "bilal@example.com").id();
        String chen = service.registerUser("Chen", "chen@example.com").id();
        String dee = service.registerUser("Dee", "dee@example.com").id();
        Group trip = service.createGroup("Goa trip", List.of(asha, bilal, chen, dee));

        service.addExpense(ExpenseRequest.equal("e1", trip.id(), "Villa", asha, Money.of("1000"),
                List.of(asha, bilal, chen)));
        service.addExpense(new ExpenseRequest("e2", trip.id(), "Scuba", bilal, Money.of("600"), SplitType.PERCENT,
                List.of(SplitInput.of(asha, "50"), SplitInput.of(chen, "25"), SplitInput.of(dee, "25"))));
        service.addExpense(new ExpenseRequest("e3", trip.id(), "Dinner", chen, Money.of("300"), SplitType.SHARE,
                List.of(SplitInput.of(chen, "1"), SplitInput.of(dee, "2"))));
        Expense taxi = service.addExpense(new ExpenseRequest("e4", trip.id(), "Taxi", dee, Money.of("90"),
                SplitType.EXACT, List.of(SplitInput.of(asha, "40"), SplitInput.of(bilal, "50"))));
        service.addExpense(new ExpenseRequest("e4", trip.id(), "Taxi", dee, Money.of("90"),
                SplitType.EXACT, List.of(SplitInput.of(asha, "40"), SplitInput.of(bilal, "50")))); // retry: no-op

        System.out.println("Pairwise debts: " + service.pairwiseDebts(trip.id()));
        System.out.println("Net balances:   " + service.netBalances(trip.id()));
        System.out.println("Greedy plan:    " + new GreedyDebtSimplifier().simplify(service.netBalances(trip.id())));
        System.out.println("Optimal plan:   " + service.suggestedSettlements(trip.id()));

        service.deleteExpense(trip.id(), taxi.id());
        System.out.println("After deleting the taxi (reversal entry): " + service.netBalances(trip.id()));

        for (Transaction payment : service.suggestedSettlements(trip.id())) {
            service.settleUp("pay-" + payment, trip.id(), payment.from(), payment.to(), payment.amount());
        }
        System.out.println("After paying the plan: " + service.netBalances(trip.id()));
        System.out.println("Ledger entries: " + service.ledger(trip.id()).size()
                + ", replay matches balances: " + service.verifyLedger(trip.id()));
    }
}
