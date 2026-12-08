package com.lld.atm;

import com.lld.atm.bank.Bank;
import com.lld.atm.bank.PinHasher;
import com.lld.atm.hardware.CashDispenser;
import com.lld.atm.hardware.DepositModule;
import com.lld.atm.hardware.GreedyStrategy;
import com.lld.atm.hardware.MinCostStrategy;
import com.lld.atm.hardware.ReceiptPrinter;
import com.lld.atm.host.BankNetwork;
import com.lld.atm.host.FaultyHostGateway;
import com.lld.atm.host.FaultyHostGateway.Fault;
import com.lld.atm.host.FaultyHostGateway.Operation;
import com.lld.atm.machine.Atm;
import com.lld.atm.machine.AtmSettings;
import com.lld.atm.machine.Screen;
import com.lld.atm.model.AccountType;
import com.lld.atm.model.CardData;
import com.lld.atm.model.Money;
import com.lld.atm.model.Note;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.YearMonth;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;

/** A morning at one cash machine of a fictional bank, including the things that go wrong. */
public final class AtmDemo {

    /** Clock the demo moves by hand. */
    private static final class DemoClock extends Clock {
        private volatile Instant now = Instant.parse("2026-06-05T08:00:00Z");

        void advance(Duration duration) {
            now = now.plus(duration);
        }

        @Override
        public ZoneId getZone() {
            return ZoneOffset.UTC;
        }

        @Override
        public Clock withZone(ZoneId zone) {
            return this;
        }

        @Override
        public Instant instant() {
            return now;
        }
    }

    public static void main(String[] args) {
        DemoClock clock = new DemoClock();
        ZoneId zone = ZoneId.of("Europe/London");
        Bank north = new Bank("North Bank", "400001", clock, zone, new PinHasher(10_000), Money.ofUnits(500));
        Bank south = new Bank("South Bank", "510002", clock, zone, new PinHasher(10_000), Money.ofUnits(500));
        BankNetwork network = new BankNetwork();
        network.connect(north.bin(), north);
        network.connect(south.bin(), south);
        FaultyHostGateway host = new FaultyHostGateway(network);

        CashDispenser dispenser = new CashDispenser(MinCostStrategy.fewestNotes(), 40);
        dispenser.load(50, 40);
        dispenser.load(20, 60);
        Atm atm = new Atm("ATM-1", north.bin(), clock, host, dispenser,
                new DepositModule(java.util.Set.of(10, 20, 50, 100), 500), new ReceiptPrinter(200), AtmSettings.defaults());

        String checking = north.openAccount(AccountType.CHECKING, Money.of("800.00")).id();
        String savings = north.openAccount(AccountType.SAVINGS, Money.of("1500.00")).id();
        CardData ana = north.issueCard("4831", YearMonth.of(2029, 4), checking, savings);
        String visitorAccount = south.openAccount(AccountType.CHECKING, Money.of("300.00")).id();
        CardData visitor = south.issueCard("2580", YearMonth.of(2028, 9), visitorAccount);

        section("1. Ana takes out 120.00: card first, then cash; the bank holds, then charges");
        show(atm.insertCard(ana));
        show(atm.enterPin("4831"));
        show(atm.withdraw(checking, Money.ofUnits(120)));
        System.out.println("   bank now: " + balance(north, checking) + " (held, not yet charged)");
        show(atm.takeCard());
        show(atm.takeCash());
        System.out.println("   bank now: " + balance(north, checking));

        section("2. Amounts the notes cannot make");
        atm.insertCard(ana);
        atm.enterPin("4831");
        show(atm.withdraw(checking, Money.ofUnits(30)));
        Map<Integer, Integer> lowCassettes = new TreeMap<>(Map.of(50, 1, 20, 3));
        System.out.println("   with one 50 and three 20s left, 60 is: greedy "
                + new GreedyStrategy().plan(60, new TreeMap<>(lowCassettes), 40).map(Object::toString).orElse("impossible")
                + ", dynamic programming " + MinCostStrategy.fewestNotes().plan(60, new TreeMap<>(lowCassettes), 40)
                .map(CashDispenser::describe).orElse("impossible"));

        section("3. The bank's reply gets lost: the ATM reverses instead of guessing");
        host.failNext(Operation.AUTHORIZE, Fault.LOSE_REPLY);
        show(atm.withdraw(checking, Money.ofUnits(200)));
        System.out.println("   bank: transaction ATM-1-000002 is " + north.transactionState("ATM-1-000002").orElseThrow()
                + ", available " + north.balanceOf(checking).available());

        section("4. The network drops while the cash is out: the completion waits in the queue");
        atm.withdraw(checking, Money.ofUnits(100));
        atm.takeCard();
        host.setDown(true);
        show(atm.takeCash());
        System.out.println("   queued advices: " + atm.pendingAdvices() + ", bank " + balance(north, checking));
        host.setDown(false);
        atm.tick();
        System.out.println("   network back, one tick later: queued " + atm.pendingAdvices() + ", bank " + balance(north, checking));

        section("5. A visitor's card from another bank: the fee is shown before anything happens");
        atm.insertCard(visitor);
        show(atm.enterPin("2580"));
        show(atm.withdraw(visitorAccount, Money.ofUnits(100)));
        show(atm.withdraw(visitorAccount, Money.ofUnits(100), Money.of("2.50")));
        atm.takeCard();
        show(atm.takeCash());
        System.out.println("   South Bank charged: " + Money.of("300.00").minus(south.balanceOf(visitorAccount).ledger()));

        section("6. Cash left in the tray is pulled back after 30 seconds");
        atm.insertCard(ana);
        atm.enterPin("4831");
        atm.withdraw(checking, Money.ofUnits(70));
        show(atm.takeCard());
        clock.advance(Duration.ofSeconds(30));
        atm.tick().ifPresent(AtmDemo::show);
        System.out.println("   bank: " + balance(north, checking));

        section("7. A deposit with a fake note, confirmed from escrow");
        atm.insertCard(ana);
        atm.enterPin("4831");
        show(atm.depositNotes(savings, List.of(Note.of(100), Note.of(50), Note.counterfeit(50))));
        show(atm.confirmDeposit());
        show(atm.cancel());
        atm.takeCard();

        section("8. Three wrong PINs and the card stays in the machine");
        atm.insertCard(ana);
        show(atm.enterPin("1111"));
        show(atm.enterPin("2222"));
        show(atm.enterPin("3333"));
        System.out.println("   cards kept by this ATM: " + atm.retainedCardCount());

        section("9. End of day: every note accounted for");
        Money loaded = CashDispenser.valueOf(dispenser.notesLoaded());
        Money left = CashDispenser.valueOf(dispenser.notesLeft());
        Money retracted = CashDispenser.valueOf(dispenser.notesRetracted());
        Money taken = CashDispenser.valueOf(dispenser.notesPaidOut()).minus(retracted);
        System.out.println("   loaded " + loaded + " = in cassettes " + left + " + taken " + taken + " + retracted " + retracted
                + " -> " + loaded.equals(left.plus(taken).plus(retracted)));
        System.out.println("   journal entries: " + atm.journal().size() + ", none containing a PIN or full card number: "
                + atm.journal().stream().noneMatch(e -> e.text().contains("4831") || e.text().contains(ana.number())));
    }

    private static String balance(Bank bank, String accountId) {
        com.lld.atm.model.Balance balance = bank.balanceOf(accountId);
        return "ledger " + balance.ledger() + ", available " + balance.available();
    }

    private static void show(Screen screen) {
        System.out.println("   > " + screen.message());
    }

    private static void section(String title) {
        System.out.println();
        System.out.println(title);
    }
}
