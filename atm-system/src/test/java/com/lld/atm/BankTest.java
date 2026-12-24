package com.lld.atm;

import com.lld.atm.bank.Bank;
import com.lld.atm.bank.CardStatus;
import com.lld.atm.bank.PinHasher;
import com.lld.atm.bank.TransactionState;
import com.lld.atm.host.BankNetwork;
import com.lld.atm.host.DeclinedException;
import com.lld.atm.host.PinCheck;
import com.lld.atm.host.PinCheck.Outcome;
import com.lld.atm.host.RetainCardException;
import com.lld.atm.model.AccountSummary;
import com.lld.atm.model.AccountType;
import com.lld.atm.model.Balance;
import com.lld.atm.model.CardData;
import com.lld.atm.model.LedgerEntry;
import com.lld.atm.model.Money;
import com.lld.atm.support.MutableClock;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.time.Duration;
import java.time.Instant;
import java.time.YearMonth;
import java.time.ZoneId;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicInteger;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.junit.jupiter.api.Assertions.assertTimeoutPreemptively;

class BankTest {

    private static final ZoneId LONDON = ZoneId.of("Europe/London");
    private static final YearMonth EXPIRY = YearMonth.of(2028, 12);

    private final MutableClock clock = new MutableClock(Instant.parse("2026-06-05T09:00:00Z")); // 10:00 in London
    private final Bank north = new Bank("North Bank", "400001", clock, LONDON, new PinHasher(1_000), Money.ofUnits(500));
    private final Bank south = new Bank("South Bank", "510002", clock, LONDON, new PinHasher(1_000), Money.ofUnits(500));
    private final BankNetwork network = new BankNetwork();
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
    }

    @Test
    @DisplayName("The bank counts wrong PINs across ATMs, resets the count on success and blocks the card on the third")
    void theBankCountsWrongPinsAcrossAtmsResetsTheCountOnSuccessAndBlocksTheCardOnTheThird() {
        // When
        PinCheck first = network.verifyPin(card, "1111");
        PinCheck second = network.verifyPin(card, "2222");
        PinCheck right = network.verifyPin(card, "4831");
        PinCheck afterReset = network.verifyPin(card, "1111");
        network.verifyPin(card, "1111");
        PinCheck third = network.verifyPin(card, "1111");
        PinCheck rightButBlocked = network.verifyPin(card, "4831");

        // Then
        assertThat(first.attemptsLeft()).isEqualTo(2);
        assertThat(second.attemptsLeft()).isEqualTo(1);
        assertThat(right.outcome()).isEqualTo(Outcome.OK);
        assertThat(right.accounts()).extracting(AccountSummary::id).containsExactly(checking, savings);
        assertThat(afterReset.attemptsLeft()).isEqualTo(2);
        assertThat(third.outcome()).isEqualTo(Outcome.RETAIN_CARD);
        assertThat(rightButBlocked.outcome()).isEqualTo(Outcome.RETAIN_CARD);
        assertThat(north.cardStatus(card.number())).isEqualTo(CardStatus.BLOCKED);
    }

    @Test
    @DisplayName("A withdrawal holds the money first and charges only what was paid out, plus the fee")
    void aWithdrawalHoldsTheMoneyFirstAndChargesOnlyWhatWasPaidOutPlusTheFee() {
        // When
        network.authorizeWithdrawal("T1", card, checking, Money.ofUnits(100), Money.of("2.50"));
        Balance whileHeld = north.balanceOf(checking);
        network.completeWithdrawal("T1", card, Money.ofUnits(60));

        // Then
        assertThat(whileHeld).isEqualTo(new Balance(Money.of("1000.00"), Money.of("897.50")));
        assertThat(north.balanceOf(checking)).isEqualTo(new Balance(Money.of("937.50"), Money.of("937.50")));
        assertThat(north.transactionState("T1")).contains(TransactionState.COMPLETED);
        assertThat(network.statement(card, checking, 3)).extracting(LedgerEntry::description)
                .containsExactly("ATM fee T1", "ATM withdrawal T1", "Opening balance");
        assertThatThrownBy(() -> network.authorizeWithdrawal("T2", card, checking, Money.ofUnits(450), Money.ZERO))
                .hasMessage("Daily withdrawal limit reached: you can take 440.00 more today");
    }

    @Test
    @DisplayName("A reversal frees the hold, and a reversal that overtakes its request refuses the late request")
    void aReversalFreesTheHoldAndAReversalThatOvertakesItsRequestRefusesTheLateRequest() {
        // Given
        network.authorizeWithdrawal("T1", card, checking, Money.ofUnits(200), Money.ZERO);

        // When
        network.reverse("T1", card);
        network.reverse("T2", card); // T2 itself is still on its way

        // Then
        assertThat(north.balanceOf(checking).available()).isEqualTo(Money.of("1000.00"));
        assertThat(north.transactionState("T1")).contains(TransactionState.REVERSED);
        assertThatThrownBy(() -> network.authorizeWithdrawal("T2", card, checking, Money.ofUnits(50), Money.ZERO))
                .hasMessage("Transaction T2 was cancelled");
        assertThat(north.balanceOf(checking).available()).isEqualTo(Money.of("1000.00"));

        // When
        network.authorizeWithdrawal("T3", card, checking, Money.ofUnits(500), Money.ZERO); // the daily allowance is back

        // Then
        assertThat(north.balanceOf(checking).available()).isEqualTo(Money.of("500.00"));
    }

    @Test
    @DisplayName("Resent messages are applied exactly once, and a reused id for another request is refused")
    void resentMessagesAreAppliedExactlyOnceAndAReusedIdForAnotherRequestIsRefused() {
        // When
        network.authorizeWithdrawal("T1", card, checking, Money.ofUnits(100), Money.ZERO);
        network.authorizeWithdrawal("T1", card, checking, Money.ofUnits(100), Money.ZERO);
        network.completeWithdrawal("T1", card, Money.ofUnits(100));
        network.completeWithdrawal("T1", card, Money.ofUnits(100));
        network.deposit("T2", card, savings, Money.ofUnits(70));
        network.deposit("T2", card, savings, Money.ofUnits(70));
        network.reverse("T9", card);
        network.reverse("T9", card);

        // Then
        assertThat(north.balanceOf(checking)).isEqualTo(new Balance(Money.of("900.00"), Money.of("900.00")));
        assertThat(north.balanceOf(savings).ledger()).isEqualTo(Money.of("2070.00"));
        assertThatThrownBy(() -> network.authorizeWithdrawal("T1", card, savings, Money.ofUnits(5), Money.ZERO))
                .hasMessage("Transaction id T1 was already used for another request");
    }

    @Test
    @DisplayName("The daily limit holds even when one card is used at ten ATMs at the same moment")
    void theDailyLimitHoldsEvenWhenOneCardIsUsedAtTenAtmsAtTheSameMoment() {
        // Given
        AtomicInteger approved = new AtomicInteger();
        CountDownLatch start = new CountDownLatch(1);

        // When
        try (ExecutorService pool = Executors.newVirtualThreadPerTaskExecutor()) {
            for (int i = 0; i < 10; i++) {
                String txnId = "ATM-" + i + "-000001";
                pool.submit(() -> {
                    start.await();
                    try {
                        network.authorizeWithdrawal(txnId, card, checking, Money.ofUnits(150), Money.ZERO);
                        approved.incrementAndGet();
                    } catch (DeclinedException limitReached) {
                        // expected for all but three
                    }
                    return null;
                });
            }
            start.countDown();
        }

        // Then
        assertThat(approved).hasValue(3);
        assertThat(north.balanceOf(checking).available()).isEqualTo(Money.of("550.00"));

        // When
        clock.advance(Duration.ofHours(14)); // midnight in London
        network.authorizeWithdrawal("next-day", card, checking, Money.ofUnits(500), Money.ZERO);

        // Then
        assertThat(north.balanceOf(checking).available()).isEqualTo(Money.of("50.00"));
    }

    @Test
    @DisplayName("A joint account is never overdrawn by simultaneous withdrawals with two cards")
    void aJointAccountIsNeverOverdrawnBySimultaneousWithdrawalsWithTwoCards() {
        // Given
        String joint = north.openAccount(AccountType.CHECKING, Money.of("200.00")).id();
        CardData hers = north.issueCard("4831", EXPIRY, joint);
        CardData his = north.issueCard("5927", EXPIRY, joint);
        AtomicInteger approved = new AtomicInteger();
        CountDownLatch start = new CountDownLatch(1);

        // When
        try (ExecutorService pool = Executors.newVirtualThreadPerTaskExecutor()) {
            for (int i = 0; i < 20; i++) {
                CardData holder = i % 2 == 0 ? hers : his;
                String txnId = "J" + i;
                pool.submit(() -> {
                    start.await();
                    try {
                        network.authorizeWithdrawal(txnId, holder, joint, Money.ofUnits(20), Money.ZERO);
                        approved.incrementAndGet();
                    } catch (DeclinedException insufficientFunds) {
                        // expected once the 200.00 is held
                    }
                    return null;
                });
            }
            start.countDown();
        }

        // Then
        assertThat(approved).hasValue(10);
        assertThat(north.balanceOf(joint)).isEqualTo(new Balance(Money.of("200.00"), Money.ZERO));
    }

    @Test
    @DisplayName("Opposite transfers between the same two accounts never deadlock and keep the total")
    void oppositeTransfersBetweenTheSameTwoAccountsNeverDeadlockAndKeepTheTotal() {
        // Given
        CardData partnersCard = north.issueCard("5927", EXPIRY, checking, savings);
        CountDownLatch start = new CountDownLatch(1);

        // When
        assertTimeoutPreemptively(Duration.ofSeconds(10), () -> {
            try (ExecutorService pool = Executors.newVirtualThreadPerTaskExecutor()) {
                for (int i = 0; i < 200; i++) {
                    String n = String.valueOf(i);
                    pool.submit(() -> {
                        start.await();
                        network.transfer("A" + n, card, checking, savings, Money.ofUnits(1));
                        return null;
                    });
                    pool.submit(() -> {
                        start.await();
                        network.transfer("B" + n, partnersCard, savings, checking, Money.ofUnits(1));
                        return null;
                    });
                }
                start.countDown();
            }
        });

        // Then
        assertThat(north.balanceOf(checking).ledger()).isEqualTo(Money.of("1000.00"));
        assertThat(north.balanceOf(savings).ledger()).isEqualTo(Money.of("2000.00"));
    }

    @Test
    @DisplayName("Reversing a completed transfer moves the money back and reversing a PIN change restores the old PIN")
    void reversingACompletedTransferMovesTheMoneyBackAndReversingAPinChangeRestoresTheOldPin() {
        // Given
        network.transfer("T1", card, checking, savings, Money.ofUnits(300));
        network.changePin("T2", card, "4831", "5927");

        // When
        network.reverse("T1", card);
        network.reverse("T2", card);

        // Then
        assertThat(north.balanceOf(checking).ledger()).isEqualTo(Money.of("1000.00"));
        assertThat(north.balanceOf(savings).ledger()).isEqualTo(Money.of("2000.00"));
        assertThat(network.verifyPin(card, "4831").outcome()).isEqualTo(Outcome.OK);
        assertThat(network.verifyPin(card, "5927").outcome()).isEqualTo(Outcome.WRONG_PIN);
    }

    @Test
    @DisplayName("A late reversal of a PIN change does not undo a newer PIN change")
    void aLateReversalOfAPinChangeDoesNotUndoANewerOne() {
        // Given
        network.changePin("T1", card, "4831", "5927"); // the reply was lost, the reversal is still queued
        network.changePin("T2", card, "5927", "6038"); // changed again at another ATM

        // When
        network.reverse("T1", card);

        // Then
        assertThat(network.verifyPin(card, "6038").outcome()).isEqualTo(Outcome.OK);
    }

    @Test
    @DisplayName("Cash that was taken cannot be reversed by a message")
    void cashThatWasTakenCannotBeReversedByAMessage() {
        // Given
        network.authorizeWithdrawal("T1", card, checking, Money.ofUnits(100), Money.ZERO);
        network.completeWithdrawal("T1", card, Money.ofUnits(100));

        // When / Then
        assertThatThrownBy(() -> network.reverse("T1", card)).hasMessage("A completed withdrawal cannot be reversed");
        assertThat(north.balanceOf(checking).ledger()).isEqualTo(Money.of("900.00"));
    }

    @Test
    @DisplayName("The network sends each card to its own bank and refuses cards it does not know")
    void theNetworkSendsEachCardToItsOwnBankAndRefusesCardsItDoesNotKnow() {
        // Given
        String bobs = south.openAccount(AccountType.CHECKING, Money.of("300.00")).id();
        CardData bob = south.issueCard("2580", YearMonth.of(2027, 3), bobs);
        CardData stranger = new CardData("6011000990139424", YearMonth.of(2028, 1));

        // When / Then
        assertThat(network.verifyPin(bob, "2580").accounts()).extracting(AccountSummary::id).containsExactly(bobs);
        assertThat(network.balance(bob, bobs).ledger()).isEqualTo(Money.of("300.00"));
        assertThat(network.verifyPin(stranger, "1357").outcome()).isEqualTo(Outcome.UNKNOWN_CARD);
        assertThatThrownBy(() -> network.balance(stranger, bobs)).hasMessage("This card is not supported at this ATM");
        assertThatThrownBy(() -> network.balance(card, bobs)).hasMessage("This account cannot be used with this card");
    }

    @Test
    @DisplayName("Notes deposited before a card was blocked are still credited, but the card can do nothing else")
    void notesDepositedBeforeACardWasBlockedAreStillCreditedButTheCardCanDoNothingElse() {
        // Given
        north.reportStolen(card.number());

        // When
        network.deposit("T1", card, checking, Money.ofUnits(40));

        // Then
        assertThat(north.balanceOf(checking).ledger()).isEqualTo(Money.of("1040.00"));
        assertThat(network.verifyPin(card, "4831").outcome()).isEqualTo(Outcome.RETAIN_CARD);
        assertThatThrownBy(() -> network.authorizeWithdrawal("T2", card, checking, Money.ofUnits(20), Money.ZERO))
                .isInstanceOf(RetainCardException.class)
                .hasMessage("Your card has been retained. Please contact your bank");
    }

    @Test
    @DisplayName("Insufficient funds and bad PIN changes are declined without changing anything")
    void insufficientFundsAndBadPinChangesAreDeclinedWithoutChangingAnything() {
        // Given
        String small = north.openAccount(AccountType.CHECKING, Money.of("30.00")).id();
        CardData smallCard = north.issueCard("5927", EXPIRY, small);

        // When / Then
        assertThatThrownBy(() -> network.authorizeWithdrawal("T1", smallCard, small, Money.ofUnits(40), Money.ZERO))
                .hasMessage("Insufficient funds");
        assertThatThrownBy(() -> network.transfer("T2", card, checking, savings, Money.ofUnits(1500)))
                .hasMessage("Insufficient funds");
        assertThatThrownBy(() -> network.transfer("T3", card, checking, checking, Money.ofUnits(10)))
                .hasMessage("Choose two different accounts");
        assertThatThrownBy(() -> network.changePin("T4", card, "1111", "5927")).hasMessage("Wrong PIN. 2 tries left");
        assertThatThrownBy(() -> network.changePin("T5", card, "4831", "4444"))
                .hasMessage("Choose a PIN that is harder to guess");
        assertThatThrownBy(() -> network.changePin("T6", card, "4831", "4831"))
                .hasMessage("Choose a PIN different from your current one");
        assertThat(north.balanceOf(small).available()).isEqualTo(Money.of("30.00"));
        assertThat(north.balanceOf(checking).ledger()).isEqualTo(Money.of("1000.00"));
        assertThat(network.verifyPin(card, "4831").outcome()).isEqualTo(Outcome.OK);
    }
}
