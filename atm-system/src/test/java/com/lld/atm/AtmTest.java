package com.lld.atm;

import com.lld.atm.bank.Bank;
import com.lld.atm.bank.CardStatus;
import com.lld.atm.bank.PinHasher;
import com.lld.atm.bank.TransactionState;
import com.lld.atm.hardware.CashDispenser;
import com.lld.atm.hardware.DepositModule;
import com.lld.atm.hardware.MinCostStrategy;
import com.lld.atm.hardware.ReceiptPrinter;
import com.lld.atm.host.BankNetwork;
import com.lld.atm.host.FaultyHostGateway;
import com.lld.atm.host.FaultyHostGateway.Fault;
import com.lld.atm.host.FaultyHostGateway.Operation;
import com.lld.atm.machine.Atm;
import com.lld.atm.machine.AtmSettings;
import com.lld.atm.machine.AtmState;
import com.lld.atm.machine.JournalEntry;
import com.lld.atm.machine.Screen;
import com.lld.atm.machine.Service;
import com.lld.atm.model.AccountType;
import com.lld.atm.model.Balance;
import com.lld.atm.model.CardData;
import com.lld.atm.model.Money;
import com.lld.atm.model.Note;
import com.lld.atm.support.MutableClock;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.time.Duration;
import java.time.Instant;
import java.time.YearMonth;
import java.time.ZoneId;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicInteger;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class AtmTest {

    private static final ZoneId LONDON = ZoneId.of("Europe/London");
    private static final YearMonth EXPIRY = YearMonth.of(2028, 12);

    private final MutableClock clock = new MutableClock(Instant.parse("2026-06-05T09:00:00Z"));
    private final Bank north = new Bank("North Bank", "400001", clock, LONDON, new PinHasher(1_000), Money.ofUnits(500));
    private final Bank south = new Bank("South Bank", "510002", clock, LONDON, new PinHasher(1_000), Money.ofUnits(500));
    private final BankNetwork network = new BankNetwork();
    private final FaultyHostGateway host = new FaultyHostGateway(network);
    private final CashDispenser dispenser = new CashDispenser(MinCostStrategy.fewestNotes(), 40);
    private final DepositModule deposits = new DepositModule(Set.of(10, 20, 50, 100), 200);
    private final ReceiptPrinter printer = new ReceiptPrinter(100);
    private Atm atm;
    private String checking;
    private String savings;
    private CardData card;

    @BeforeEach
    void setUp() {
        network.connect(north.bin(), north);
        network.connect(south.bin(), south);
        checking = north.openAccount(AccountType.CHECKING, Money.of("1000.00")).id();
        savings = north.openAccount(AccountType.SAVINGS, Money.of("2000.00")).id();
        card = north.issueCard("4831", EXPIRY, checking, savings);
        dispenser.load(50, 20);
        dispenser.load(20, 50);
        atm = new Atm("ATM-7", north.bin(), clock, host, dispenser, deposits, printer, AtmSettings.defaults());
    }

    @Test
    @DisplayName("A withdrawal returns the card before the cash and charges the account only once the cash is taken")
    void aWithdrawalReturnsTheCardBeforeTheCashAndChargesTheAccountOnlyOnceTheCashIsTaken() {
        // Given
        atm.insertCard(card);
        Screen menu = atm.enterPin("4831");

        // When
        Screen requested = atm.withdraw(checking, Money.ofUnits(100));
        Screen cardTaken = atm.takeCard();

        // Then
        assertThat(menu.lines()).containsExactly("Withdraw cash", "Deposit cash", "Balance",
                "Transfer between your accounts", "Mini statement", "Change PIN");
        assertThat(requested.message()).isEqualTo("Please take your card. Your cash will follow");
        assertThat(cardTaken.message()).isEqualTo("Please take your cash");
        assertThat(atm.state()).isInstanceOf(AtmState.CashPresented.class);
        assertThat(north.balanceOf(checking)).isEqualTo(new Balance(Money.of("1000.00"), Money.of("900.00")));

        // When
        Screen done = atm.takeCash();

        // Then
        assertThat(done.message()).isEqualTo("Thank you");
        assertThat(atm.state()).isInstanceOf(AtmState.Idle.class);
        assertThat(north.balanceOf(checking)).isEqualTo(new Balance(Money.of("900.00"), Money.of("900.00")));
        assertThat(dispenser.notesLeft()).isEqualTo(Map.of(50, 18, 20, 50));
        assertThat(printer.printed())
                .containsExactly("WITHDRAWAL 100.00 FROM " + checking + " CARD " + card.masked() + " TXN ATM-7-000001");
    }

    @Test
    @DisplayName("Three wrong PINs, even spread over two ATMs, make the ATM keep the card")
    void threeWrongPinsEvenSpreadOverTwoAtmsMakeTheAtmKeepTheCard() {
        // Given
        Atm other = new Atm("ATM-8", north.bin(), clock, host, new CashDispenser(MinCostStrategy.fewestNotes(), 40),
                new DepositModule(Set.of(20), 10), new ReceiptPrinter(10), AtmSettings.defaults());
        atm.insertCard(card);
        Screen first = atm.enterPin("1111");
        Screen second = atm.enterPin("2222");
        atm.cancel();
        atm.takeCard();

        // When
        other.insertCard(card);
        Screen third = other.enterPin("3333");

        // Then
        assertThat(first.message()).isEqualTo("Wrong PIN. 2 tries left. Enter your PIN");
        assertThat(second.message()).isEqualTo("Wrong PIN. 1 try left. Enter your PIN");
        assertThat(third.message()).isEqualTo("Your card has been retained. Please contact your bank");
        assertThat(other.retainedCardCount()).isEqualTo(1);
        assertThat(other.state()).isInstanceOf(AtmState.Idle.class);
        assertThat(north.cardStatus(card.number())).isEqualTo(CardStatus.BLOCKED);
    }

    @Test
    @DisplayName("Amounts the machine cannot pay are refused with the nearest amounts it can")
    void amountsTheMachineCannotPayAreRefusedWithTheNearestAmountsItCan() {
        // Given
        signIn();

        // When / Then
        assertThat(atm.withdraw(checking, Money.ofUnits(30)).message())
                .isEqualTo("This ATM cannot pay out 30.00. Try 20.00 or 40.00");
        assertThat(atm.withdraw(checking, Money.of("25.50")).message()).isEqualTo("Enter an amount in whole notes");
        assertThat(atm.withdraw(checking, Money.ofUnits(600)).message())
                .isEqualTo("The most you can withdraw at once is 500.00");
        assertThat(atm.state()).isInstanceOf(AtmState.Menu.class);
        assertThat(north.balanceOf(checking).available()).isEqualTo(Money.of("1000.00"));
    }

    @Test
    @DisplayName("Declines from the bank are shown and the customer stays signed in")
    void declinesFromTheBankAreShownAndTheCustomerStaysSignedIn() {
        // Given
        String small = north.openAccount(AccountType.CHECKING, Money.of("30.00")).id();
        CardData smallCard = north.issueCard("5927", EXPIRY, small);
        atm.insertCard(smallCard);
        atm.enterPin("5927");

        // When
        Screen insufficient = atm.withdraw(small, Money.ofUnits(40));

        // Then
        assertThat(insufficient.message()).isEqualTo("Insufficient funds");
        assertThat(atm.state()).isInstanceOf(AtmState.Menu.class);

        // When
        atm.cancel();
        atm.takeCard();
        signIn();
        atm.withdraw(checking, Money.ofUnits(500));
        atm.takeCard();
        atm.takeCash();
        signIn();
        Screen limit = atm.withdraw(checking, Money.ofUnits(20));

        // Then
        assertThat(limit.message()).isEqualTo("Daily withdrawal limit reached");
        assertThat(atm.state()).isInstanceOf(AtmState.Menu.class);
    }

    @Test
    @DisplayName("A card from another bank is shown the fee first and pays it only after confirming")
    void aCardFromAnotherBankIsShownTheFeeFirstAndPaysItOnlyAfterConfirming() {
        // Given
        String bobs = south.openAccount(AccountType.CHECKING, Money.of("300.00")).id();
        CardData bob = south.issueCard("2580", YearMonth.of(2027, 3), bobs);
        atm.insertCard(bob);
        Screen menu = atm.enterPin("2580");

        // When
        Screen disclosure = atm.withdraw(bobs, Money.ofUnits(100));
        Screen approved = atm.withdraw(bobs, Money.ofUnits(100), Money.of("2.50"));
        atm.takeCard();
        atm.takeCash();

        // Then
        assertThat(menu.lines()).doesNotContain("Transfer between your accounts");
        assertThat(disclosure.message())
                .isEqualTo("This ATM charges 2.50 for cards from other banks. Confirm the fee to continue");
        assertThat(approved.message()).isEqualTo("Please take your card. Your cash will follow");
        assertThat(south.balanceOf(bobs).ledger()).isEqualTo(Money.of("197.50"));
        assertThat(printer.printed().getLast()).contains("WITHDRAWAL 100.00 FEE 2.50");
    }

    @Test
    @DisplayName("A request whose reply is lost is reversed, so nobody pays for cash they did not get")
    void aRequestWhoseReplyIsLostIsReversedSoNobodyPaysForCashTheyDidNotGet() {
        // Given
        signIn();
        host.failNext(Operation.AUTHORIZE, Fault.LOSE_REPLY);

        // When
        Screen screen = atm.withdraw(checking, Money.ofUnits(100));

        // Then
        assertThat(screen.message()).isEqualTo("We could not complete your withdrawal. You have not been charged");
        assertThat(atm.state()).isInstanceOf(AtmState.Menu.class);
        assertThat(north.transactionState("ATM-7-000001")).contains(TransactionState.REVERSED);
        assertThat(north.balanceOf(checking).available()).isEqualTo(Money.of("1000.00"));
        assertThat(dispenser.notesPaidOut()).isEmpty();

        // When
        host.failNext(Operation.AUTHORIZE, Fault.LOSE_REQUEST);
        atm.withdraw(checking, Money.ofUnits(100)); // the reversal reaches the bank before the request

        // Then
        assertThatThrownBy(() -> network.authorizeWithdrawal("ATM-7-000002", card, checking, Money.ofUnits(100), Money.ZERO))
                .hasMessage("Transaction ATM-7-000002 was cancelled");
        assertThat(north.balanceOf(checking).available()).isEqualTo(Money.of("1000.00"));
    }

    @Test
    @DisplayName("Advices wait while the bank is down and are applied exactly once when it is back")
    void advicesWaitWhileTheBankIsDownAndAreAppliedExactlyOnceWhenItIsBack() {
        // Given
        signIn();
        atm.withdraw(checking, Money.ofUnits(100));
        atm.takeCard();
        host.setDown(true);

        // When
        atm.takeCash();

        // Then
        assertThat(atm.pendingAdvices()).isEqualTo(1);
        assertThat(north.balanceOf(checking)).isEqualTo(new Balance(Money.of("1000.00"), Money.of("900.00")));

        // When
        host.setDown(false);
        host.failNext(Operation.COMPLETE, Fault.LOSE_REPLY);
        atm.tick(); // applied by the bank, but the answer is lost: still queued
        atm.tick(); // resent: the bank recognises the transaction id

        // Then
        assertThat(atm.pendingAdvices()).isZero();
        assertThat(north.balanceOf(checking)).isEqualTo(new Balance(Money.of("900.00"), Money.of("900.00")));
    }

    @Test
    @DisplayName("A jam pays out part of the cash, charges only that, and stops withdrawals until it is cleared")
    void aJamPaysOutPartOfTheCashChargesOnlyThatAndStopsWithdrawalsUntilItIsCleared() {
        // Given
        signIn();
        atm.withdraw(checking, Money.ofUnits(80)); // 4 x 20
        dispenser.jamAfter(2);

        // When
        Screen partial = atm.takeCard();
        atm.takeCash();

        // Then
        assertThat(partial.message()).isEqualTo(
                "We could only pay out 40.00 of 80.00. You will only be charged for what you receive. Please take your cash");
        assertThat(north.balanceOf(checking)).isEqualTo(new Balance(Money.of("960.00"), Money.of("960.00")));
        assertThat(atm.availableServices()).doesNotContain(Service.WITHDRAW);

        // When
        signIn();
        Screen refused = atm.withdraw(checking, Money.ofUnits(20));
        atm.cancel();
        atm.takeCard();
        atm.enterMaintenance("engineer-1");
        atm.clearDispenserFault();
        atm.exitMaintenance();

        // Then
        assertThat(refused.message()).isEqualTo("Cash withdrawal is not available at this ATM right now");
        assertThat(atm.availableServices()).contains(Service.WITHDRAW);
    }

    @Test
    @DisplayName("A jam before the first note reverses the withdrawal")
    void aJamBeforeTheFirstNoteReversesTheWithdrawal() {
        // Given
        signIn();
        atm.withdraw(checking, Money.ofUnits(100));
        dispenser.jamAfter(0);

        // When
        Screen screen = atm.takeCard();

        // Then
        assertThat(screen.message()).isEqualTo("Sorry, we could not pay out your cash. You have not been charged");
        assertThat(atm.state()).isInstanceOf(AtmState.Idle.class);
        assertThat(north.transactionState("ATM-7-000001")).contains(TransactionState.REVERSED);
        assertThat(north.balanceOf(checking).available()).isEqualTo(Money.of("1000.00"));
    }

    @Test
    @DisplayName("Cash left in the tray is retracted after 30 seconds and the withdrawal reversed")
    void cashLeftInTheTrayIsRetractedAfter30SecondsAndTheWithdrawalReversed() {
        // Given
        signIn();
        atm.withdraw(checking, Money.ofUnits(70)); // 50 + 20
        atm.takeCard();

        // When
        clock.advance(Duration.ofSeconds(29));
        Optional<Screen> early = atm.tick();
        clock.advance(Duration.ofSeconds(1));
        Optional<Screen> due = atm.tick();

        // Then
        assertThat(early).isEmpty();
        assertThat(due).map(Screen::message)
                .contains("Your cash was not taken and has been retracted. You have not been charged");
        assertThat(dispenser.notesRetracted()).isEqualTo(Map.of(50, 1, 20, 1));
        assertThat(north.balanceOf(checking)).isEqualTo(new Balance(Money.of("1000.00"), Money.of("1000.00")));
        assertThatThrownBy(atm::takeCash).hasMessage("There is no cash to take");
    }

    @Test
    @DisplayName("A card left in the slot is kept, and its approved withdrawal is never paid out")
    void aCardLeftInTheSlotIsKeptAndItsApprovedWithdrawalIsNeverPaidOut() {
        // Given
        signIn();
        atm.withdraw(checking, Money.ofUnits(100));

        // When
        clock.advance(Duration.ofSeconds(30));
        Optional<Screen> screen = atm.tick();

        // Then
        assertThat(screen).map(Screen::message).contains("Your card was not taken and has been kept for your security");
        assertThat(atm.retainedCardCount()).isEqualTo(1);
        assertThat(dispenser.notesPaidOut()).isEmpty();
        assertThat(north.balanceOf(checking).available()).isEqualTo(Money.of("1000.00"));
    }

    @Test
    @DisplayName("An idle session times out and returns the card, and every key press restarts the timer")
    void anIdleSessionTimesOutAndReturnsTheCardAndEveryKeyPressRestartsTheTimer() {
        // Given
        signIn();

        // When
        clock.advance(Duration.ofSeconds(59));
        Optional<Screen> stillActive = atm.tick();
        atm.balance(checking);
        clock.advance(Duration.ofSeconds(59));
        Optional<Screen> afterKeyPress = atm.tick();
        clock.advance(Duration.ofSeconds(1));
        Optional<Screen> timedOut = atm.tick();

        // Then
        assertThat(stillActive).isEmpty();
        assertThat(afterKeyPress).isEmpty();
        assertThat(timedOut).map(Screen::message).contains("Your session timed out. Please take your card");
        assertThat(atm.state()).isInstanceOf(AtmState.CardEjected.class);
    }

    @Test
    @DisplayName("Taking the cash at the very moment it times out has exactly one outcome")
    void takingTheCashAtTheVeryMomentItTimesOutHasExactlyOneOutcome() {
        // Given
        int trials = 20;
        AtomicInteger taken = new AtomicInteger();

        // When
        for (int i = 0; i < trials; i++) {
            signIn();
            atm.withdraw(checking, Money.ofUnits(20));
            atm.takeCard();
            clock.advance(Duration.ofSeconds(30));
            CountDownLatch start = new CountDownLatch(1);
            try (ExecutorService pool = Executors.newVirtualThreadPerTaskExecutor()) {
                pool.submit(() -> {
                    start.await();
                    try {
                        atm.takeCash();
                        taken.incrementAndGet();
                    } catch (AtmException tooLate) {
                        // the timer retracted the cash first
                    }
                    return null;
                });
                pool.submit(() -> {
                    start.await();
                    atm.tick();
                    return null;
                });
                start.countDown();
            }
        }

        // Then
        Money charged = Money.ofUnits(20L * taken.get());
        Money afterCharges = Money.of("1000.00").minus(charged);
        assertThat(north.balanceOf(checking)).isEqualTo(new Balance(afterCharges, afterCharges));
        assertThat(dispenser.notesRetracted().getOrDefault(20, 0)).isEqualTo(trials - taken.get());
        assertThat(atm.state()).isInstanceOf(AtmState.Idle.class);
    }

    @Test
    @DisplayName("Deposited notes are counted into escrow, bad ones handed back, and credited only after confirming")
    void depositedNotesAreCountedIntoEscrowBadOnesHandedBackAndCreditedOnlyAfterConfirming() {
        // Given
        signIn();

        // When
        Screen counted = atm.depositNotes(savings, List.of(Note.of(50), Note.of(50), Note.of(20), Note.counterfeit(100)));

        // Then
        assertThat(counted.message())
                .isEqualTo("1 note was not accepted; please take it. You put in 120.00 (2 x 50, 1 x 20). Confirm to deposit");
        assertThat(north.balanceOf(savings).ledger()).isEqualTo(Money.of("2000.00"));

        // When
        Screen confirmed = atm.confirmDeposit();

        // Then
        assertThat(confirmed.message()).isEqualTo("120.00 has been added to your account");
        assertThat(north.balanceOf(savings).ledger()).isEqualTo(Money.of("2120.00"));
        assertThat(deposits.notesStored()).isEqualTo(3);

        // When
        atm.depositNotes(savings, List.of(Note.of(20)));
        Screen cancelled = atm.cancel();

        // Then
        assertThat(cancelled.message()).isEqualTo("Deposit cancelled. Please take your notes");
        assertThat(deposits.notesStored()).isEqualTo(3);
        assertThat(north.balanceOf(savings).ledger()).isEqualTo(Money.of("2120.00"));

        // When
        atm.depositNotes(savings, List.of(Note.of(50)));
        clock.advance(Duration.ofSeconds(60));
        Optional<Screen> timedOut = atm.tick();

        // Then
        assertThat(timedOut).map(Screen::message)
                .contains("Your session timed out and your notes were returned. Please take your card");
        assertThat(deposits.notesStored()).isEqualTo(3);
        assertThat(north.balanceOf(savings).ledger()).isEqualTo(Money.of("2120.00"));
    }

    @Test
    @DisplayName("A card reported stolen while it is in the machine is kept at the next request")
    void aCardReportedStolenWhileItIsInTheMachineIsKeptAtTheNextRequest() {
        // Given
        signIn();
        north.reportStolen(card.number());

        // When
        Screen screen = atm.balance(checking);

        // Then
        assertThat(screen.message()).isEqualTo("Your card has been retained. Please contact your bank");
        assertThat(atm.state()).isInstanceOf(AtmState.Idle.class);
        assertThat(atm.retainedCardCount()).isEqualTo(1);
    }

    @Test
    @DisplayName("A deposit made while the bank is down is credited later, exactly once")
    void aDepositMadeWhileTheBankIsDownIsCreditedLaterExactlyOnce() {
        // Given
        signIn();
        atm.depositNotes(checking, List.of(Note.of(100)));
        host.setDown(true);

        // When
        Screen screen = atm.confirmDeposit();

        // Then
        assertThat(screen.message()).isEqualTo("Your deposit of 100.00 will be added to your account shortly");
        assertThat(north.balanceOf(checking).ledger()).isEqualTo(Money.of("1000.00"));

        // When
        host.setDown(false);
        atm.tick();
        atm.tick();

        // Then
        assertThat(north.balanceOf(checking).ledger()).isEqualTo(Money.of("1100.00"));
        assertThat(atm.pendingAdvices()).isZero();
    }

    @Test
    @DisplayName("Transfers move money between the customer's accounts, and one whose reply is lost is reversed")
    void transfersMoveMoneyBetweenTheCustomersAccountsAndOneWhoseReplyIsLostIsReversed() {
        // Given
        signIn();

        // When
        Screen done = atm.transfer(checking, savings, Money.ofUnits(250));
        host.failNext(Operation.TRANSFER, Fault.LOSE_REPLY);
        Screen unsure = atm.transfer(checking, savings, Money.ofUnits(100));

        // Then
        assertThat(done.message()).isEqualTo("Transferred 250.00");
        assertThat(unsure.message()).isEqualTo("We could not complete your transfer. No money was moved");
        assertThat(north.balanceOf(checking).ledger()).isEqualTo(Money.of("750.00"));
        assertThat(north.balanceOf(savings).ledger()).isEqualTo(Money.of("2250.00"));
        assertThat(north.transactionState("ATM-7-000002")).contains(TransactionState.REVERSED);
    }

    @Test
    @DisplayName("Changing the PIN needs the old one, refuses easy PINs, and the new PIN works next time")
    void changingThePinNeedsTheOldOneRefusesEasyPinsAndTheNewPinWorksNextTime() {
        // Given
        signIn();

        // When
        Screen wrongOld = atm.changePin("1111", "5927");
        Screen easy = atm.changePin("4831", "1234");
        Screen changed = atm.changePin("4831", "5927");
        atm.cancel();
        atm.takeCard();
        atm.insertCard(card);
        Screen oldPin = atm.enterPin("4831");
        Screen newPin = atm.enterPin("5927");

        // Then
        assertThat(wrongOld.message()).isEqualTo("Wrong PIN. 2 tries left");
        assertThat(easy.message()).isEqualTo("Choose a PIN that is harder to guess");
        assertThat(changed.message()).isEqualTo("Your PIN has been changed");
        assertThat(oldPin.message()).isEqualTo("Wrong PIN. 2 tries left. Enter your PIN");
        assertThat(newPin.message()).isEqualTo("Choose a service");
    }

    @Test
    @DisplayName("Balance and mini statement show the latest postings")
    void balanceAndMiniStatementShowTheLatestPostings() {
        // Given
        signIn();
        atm.withdraw(checking, Money.ofUnits(40));
        atm.takeCard();
        atm.takeCash();
        signIn();

        // When
        Screen balance = atm.balance(checking);
        Screen statement = atm.statement(checking);

        // Then
        assertThat(balance.message()).isEqualTo("Balance 960.00, available 960.00");
        assertThat(statement.message()).isEqualTo("Last 2 transactions");
        assertThat(statement.lines()).containsExactly("ATM withdrawal ATM-7-000001 -40.00", "Opening balance 1000.00");
    }

    @Test
    @DisplayName("Actions that do not fit the current step are refused")
    void actionsThatDoNotFitTheCurrentStepAreRefused() {
        // When / Then
        assertThatThrownBy(() -> atm.withdraw(checking, Money.ofUnits(20))).hasMessage("You cannot withdraw cash right now");
        assertThatThrownBy(atm::takeCard).hasMessage("There is no card to take");

        // When
        atm.insertCard(card);

        // Then
        assertThatThrownBy(() -> atm.insertCard(card)).hasMessage("You cannot insert a card right now");
        assertThatThrownBy(() -> atm.balance(checking)).hasMessage("You cannot check a balance right now");
        assertThatThrownBy(() -> atm.enterMaintenance("engineer-1")).hasMessage("Wait until the customer has finished");

        // When
        atm.enterPin("4831");

        // Then
        assertThatThrownBy(() -> atm.balance("SB-1001")).hasMessage("Choose one of your accounts");
        assertThatThrownBy(atm::confirmDeposit).hasMessage("You cannot confirm a deposit right now");
        assertThatThrownBy(atm::takeCash).hasMessage("There is no cash to take");
        assertThatThrownBy(() -> atm.replenish(20, 10)).hasMessage("Only possible in maintenance mode");
    }

    @Test
    @DisplayName("Unreadable and expired cards come straight back")
    void unreadableAndExpiredCardsComeStraightBack() {
        // Given
        String number = card.number();
        CardData misread = new CardData(number.substring(0, 15) + (char) ('0' + (number.charAt(15) - '0' + 1) % 10), EXPIRY);
        CardData expired = north.issueCard("4831", YearMonth.of(2026, 5), checking);

        // When
        Screen unreadable = atm.insertCard(misread);
        atm.takeCard();
        Screen tooOld = atm.insertCard(expired);

        // Then
        assertThat(unreadable.message()).isEqualTo("We could not read this card. Please take your card");
        assertThat(tooOld.message()).isEqualTo("This card has expired. Please take your card");
        assertThat(atm.state()).isInstanceOf(AtmState.CardEjected.class);
    }

    @Test
    @DisplayName("Maintenance happens between customers: refill, empty the deposit bin and collect kept cards")
    void maintenanceHappensBetweenCustomersRefillEmptyTheDepositBinAndCollectKeptCards() {
        // Given
        signIn();
        atm.depositNotes(checking, List.of(Note.of(100)));
        atm.confirmDeposit();
        atm.cancel();
        atm.takeCard();
        atm.insertCard(card);
        atm.enterPin("1111");
        atm.enterPin("1111");
        atm.enterPin("1111");

        // When
        atm.enterMaintenance("crew-3");
        atm.replenish(20, 100);
        Map<Integer, Integer> collected = atm.collectDeposits();
        List<CardData> cards = atm.collectRetainedCards();
        atm.exitMaintenance();

        // Then
        assertThat(dispenser.notesLeft()).containsEntry(20, 150);
        assertThat(collected).isEqualTo(Map.of(100, 1));
        assertThat(cards).containsExactly(card);
        assertThat(atm.retainedCardCount()).isZero();
        assertThat(atm.state()).isInstanceOf(AtmState.Idle.class);
        assertThat(atm.journal()).extracting(JournalEntry::text)
                .contains("maintenance started by crew-3", "loaded 100 x 20", "maintenance finished");
    }

    @Test
    @DisplayName("Every note is accounted for and what customers took matches what the bank charged")
    void everyNoteIsAccountedForAndWhatCustomersTookMatchesWhatTheBankCharged() {
        // Given
        signIn();
        atm.withdraw(checking, Money.ofUnits(100)); // taken: 2 x 50
        atm.takeCard();
        atm.takeCash();
        signIn();
        atm.withdraw(checking, Money.ofUnits(50)); // left in the tray: 1 x 50
        atm.takeCard();
        clock.advance(Duration.ofSeconds(30));
        atm.tick();
        signIn();
        atm.withdraw(checking, Money.ofUnits(80)); // jams after 2 x 20
        dispenser.jamAfter(2);
        atm.takeCard();
        atm.takeCash();

        // When
        Money loaded = CashDispenser.valueOf(dispenser.notesLoaded());
        Money inCassettes = CashDispenser.valueOf(dispenser.notesLeft());
        Money retracted = CashDispenser.valueOf(dispenser.notesRetracted());
        Money taken = CashDispenser.valueOf(dispenser.notesPaidOut()).minus(retracted);

        // Then
        assertThat(inCassettes.plus(taken).plus(retracted)).isEqualTo(loaded);
        assertThat(taken).isEqualTo(Money.ofUnits(140));
        assertThat(Money.of("1000.00").minus(north.balanceOf(checking).ledger())).isEqualTo(taken);
        assertThat(north.balanceOf(checking).available()).isEqualTo(north.balanceOf(checking).ledger());
    }

    @Test
    @DisplayName("The menu offers only what the hardware can serve, and no paper only means no receipts")
    void theMenuOffersOnlyWhatTheHardwareCanServeAndNoPaperOnlyMeansNoReceipts() {
        // Given
        Atm bare = new Atm("ATM-9", north.bin(), clock, host, new CashDispenser(MinCostStrategy.fewestNotes(), 40),
                new DepositModule(Set.of(20), 0), new ReceiptPrinter(0), AtmSettings.defaults());
        bare.insertCard(card);

        // When
        Screen menu = bare.enterPin("4831");
        Screen withdrawal = bare.withdraw(checking, Money.ofUnits(20));
        Screen deposit = bare.depositNotes(checking, List.of(Note.of(20)));

        // Then
        assertThat(menu.message()).isEqualTo("Choose a service (receipts are unavailable)");
        assertThat(menu.lines()).containsExactly("Balance", "Transfer between your accounts", "Mini statement", "Change PIN");
        assertThat(withdrawal.message()).isEqualTo("Cash withdrawal is not available at this ATM right now");
        assertThat(deposit.message()).isEqualTo("Cash deposit is not available at this ATM right now");
    }

    @Test
    @DisplayName("The journal records every step but never a PIN or a full card number")
    void theJournalRecordsEveryStepButNeverAPinOrAFullCardNumber() {
        // Given
        signIn();
        atm.withdraw(checking, Money.ofUnits(100));
        atm.takeCard();
        atm.takeCash();

        // When
        List<String> lines = atm.journal().stream().map(JournalEntry::text).toList();

        // Then
        assertThat(lines).containsSubsequence("card inserted " + card.masked(), "PIN accepted",
                "ATM-7-000001 withdrawal of 100.00 from " + checking, "ATM-7-000001 approved", "card taken",
                "ATM-7-000001 presented 2 x 50 = 100.00", "ATM-7-000001 cash taken",
                "advice sent: ATM-7-000001 completion 100.00");
        assertThat(lines).noneMatch(line -> line.contains("4831") || line.contains(card.number()));
        assertThat(printer.printed()).noneMatch(receipt -> receipt.contains(card.number()));
    }

    private void signIn() {
        atm.insertCard(card);
        atm.enterPin("4831");
    }
}
