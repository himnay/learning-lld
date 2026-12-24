package com.lld.library;

import com.lld.library.model.Book;
import com.lld.library.model.ItemStatus;
import com.lld.library.model.Loan;
import com.lld.library.model.Member;
import com.lld.library.model.MembershipTier;
import com.lld.library.model.Reservation;
import com.lld.library.model.ReturnReceipt;
import com.lld.library.notification.LibraryEventListener;
import com.lld.library.policy.PerDayFinePolicy;
import com.lld.library.service.LibraryException;
import com.lld.library.service.LibraryService;
import com.lld.library.support.MutableClock;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.math.BigDecimal;
import java.time.Instant;
import java.time.LocalDate;
import java.util.List;
import java.util.Random;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.stream.IntStream;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class LibraryServiceTest {

    private static final String CLEAN_CODE = "9780132350884";   // copies CC-1, CC-2
    private static final String EFFECTIVE_JAVA = "9780134685991"; // copy EJ-1
    private static final String DDIA = "9781449373320";           // copy DD-1
    private static final String ENCYCLOPEDIA = "9780000000001";   // reference only
    private static final LocalDate EXPIRY = LocalDate.of(2027, 3, 1);

    private MutableClock clock;
    private LibraryService library;
    private final List<String> events = new CopyOnWriteArrayList<>();
    private Member asha;  // STANDARD: 3 books, 14 days, 1 renewal
    private Member bilal; // STANDARD
    private Member chen;  // PREMIUM: 10 books, 28 days, 3 renewals

    @BeforeEach
    void setUp() {
        clock = new MutableClock(Instant.parse("2026-03-02T10:00:00Z"));
        library = new LibraryService(new PerDayFinePolicy(new BigDecimal("0.50"), 2, new BigDecimal("20.00")),
                clock, 3, new BigDecimal("5.00"));
        library.addListener(new LibraryEventListener() {
            @Override
            public void onHoldReady(Reservation r) {
                events.add("ready:" + r.memberId() + ":" + r.heldBarcode());
            }

            @Override
            public void onHoldExpired(Reservation r) {
                events.add("expired:" + r.memberId());
            }

            @Override
            public void onDueSoon(Loan loan) {
                events.add("due-soon:" + loan.memberId());
            }

            @Override
            public void onOverdue(Loan loan, long daysLate) {
                events.add("overdue:" + loan.memberId() + ":" + daysLate);
            }
        });
        library.addBook(Book.lendable("978-0132350884", "Clean Code", "Robert C. Martin", "Software Engineering", 2008, "40.00"));
        library.addBook(Book.lendable("978-0134685991", "Effective Java", "Joshua Bloch", "Programming", 2018, "45.00"));
        library.addBook(Book.lendable("978-1449373320", "Designing Data-Intensive Applications", "Martin Kleppmann",
                "Distributed Systems", 2017, "50.00"));
        library.addBook(new Book(ENCYCLOPEDIA, "Encyclopedia of Computer Science", List.of("Editorial Board"), "Reference",
                2000, new BigDecimal("300.00"), true));
        library.addCopy(CLEAN_CODE, "CC-1", "A1");
        library.addCopy(CLEAN_CODE, "CC-2", "A1");
        library.addCopy(EFFECTIVE_JAVA, "EJ-1", "B2");
        library.addCopy(DDIA, "DD-1", "C3");
        library.addCopy(ENCYCLOPEDIA, "ENC-1", "REF");
        asha = library.registerMember("Asha", MembershipTier.STANDARD, EXPIRY);
        bilal = library.registerMember("Bilal", MembershipTier.STANDARD, EXPIRY);
        chen = library.registerMember("Chen", MembershipTier.PREMIUM, EXPIRY);
    }

    // ---------- borrowing ----------

    @Test
    @DisplayName("On time return has no fine")
    void onTimeReturnHasNoFine() {
        // When
        Loan loan = library.checkout(asha.id(), "CC-1");

        // Then
        assertThat(loan.dueOn()).isEqualTo(LocalDate.of(2026, 3, 16));
        assertThat(library.availableCopies(CLEAN_CODE)).isEqualTo(1);

        // When
        clock.advanceDays(14);
        ReturnReceipt receipt = library.returnItem("CC-1");

        // Then
        assertThat(receipt.fine()).isEqualByComparingTo("0");
        assertThat(receipt.heldFor()).isEmpty();
        assertThat(asha.activeLoans()).isZero();
        assertThat(library.item("CC-1").status()).isEqualTo(ItemStatus.AVAILABLE);
    }

    @Test
    @DisplayName("Late return is fined after the grace period")
    void lateReturnIsFinedAfterTheGracePeriod() {
        // Given
        library.checkout(asha.id(), "CC-1");
        clock.advanceDays(19); // 5 days late, 2 days grace

        // When
        ReturnReceipt receipt = library.returnItem("CC-1");

        // Then
        assertThat(receipt.fine()).isEqualByComparingTo("1.50");
        assertThat(asha.fineBalance()).isEqualByComparingTo("1.50");
    }

    @Test
    @DisplayName("Standard member can borrow at most three books")
    void standardMemberCanBorrowAtMostThreeBooks() {
        // Given
        library.addBook(Book.lendable("978-0135957059", "The Pragmatic Programmer", "David Thomas", "Software Engineering", 2019, "40.00"));
        library.addCopy("9780135957059", "PP-1", "A2");
        library.checkout(asha.id(), "CC-1");
        library.checkout(asha.id(), "EJ-1");
        library.checkout(asha.id(), "DD-1");

        // When / Then
        assertThatThrownBy(() -> library.checkout(asha.id(), "PP-1"))
                .isInstanceOf(LibraryException.class).hasMessageContaining("limit of 3");
        assertThat(library.item("PP-1").status()).isEqualTo(ItemStatus.AVAILABLE);
    }

    @Test
    @DisplayName("A member cannot borrow two copies of the same title")
    void aMemberCannotBorrowTwoCopiesOfTheSameTitle() {
        // Given
        library.checkout(asha.id(), "CC-1");

        // When / Then
        assertThatThrownBy(() -> library.checkout(asha.id(), "CC-2")).isInstanceOf(LibraryException.class);
        assertThat(asha.activeLoans()).isEqualTo(1);
    }

    @Test
    @DisplayName("Reference books stay in the library")
    void referenceBooksStayInTheLibrary() {
        // When / Then
        assertThatThrownBy(() -> library.checkout(asha.id(), "ENC-1")).hasMessageContaining("reference-only");
        assertThatThrownBy(() -> library.reserve(asha.id(), ENCYCLOPEDIA)).isInstanceOf(LibraryException.class);
    }

    @Test
    @DisplayName("Overdue books and unpaid fines block borrowing")
    void overdueBooksAndUnpaidFinesBlockBorrowing() {
        // Given
        library.checkout(asha.id(), "CC-1");

        // When
        clock.advanceDays(34); // 20 days late

        // Then
        assertThatThrownBy(() -> library.checkout(asha.id(), "EJ-1")).hasMessageContaining("overdue");

        assertThat(library.returnItem("CC-1").fine()).isEqualByComparingTo("9.00"); // (20 - 2) * 0.50
        assertThatThrownBy(() -> library.checkout(asha.id(), "EJ-1")).hasMessageContaining("unpaid fines");

        // When
        library.payFine(asha.id(), new BigDecimal("4.00")); // 5.00 left, which is the limit

        // Then
        assertThat(library.checkout(asha.id(), "EJ-1")).isNotNull();
    }

    @Test
    @DisplayName("Due date never passes the end of membership and expired members cannot borrow")
    void dueDateNeverPassesTheEndOfMembershipAndExpiredMembersCannotBorrow() {
        // Given
        Member dee = library.registerMember("Dee", MembershipTier.STANDARD, LocalDate.of(2026, 3, 10));

        // When / Then
        assertThat(library.checkout(dee.id(), "CC-1").dueOn()).isEqualTo(LocalDate.of(2026, 3, 10));

        // When
        clock.advanceDays(9);

        // Then
        assertThatThrownBy(() -> library.checkout(dee.id(), "EJ-1")).hasMessageContaining("membership has expired");
    }

    // ---------- renewals ----------

    @Test
    @DisplayName("Renewal extends from the due date up to the tier limit")
    void renewalExtendsFromTheDueDateUpToTheTierLimit() {
        // Given
        Loan loan = library.checkout(asha.id(), "CC-1");

        // When / Then
        assertThat(library.renew(asha.id(), loan.id()).dueOn()).isEqualTo(LocalDate.of(2026, 3, 30));
        assertThatThrownBy(() -> library.renew(asha.id(), loan.id())).hasMessageContaining("Renewal limit");
        assertThatThrownBy(() -> library.renew(bilal.id(), loan.id())).hasMessageContaining("another member");
    }

    @Test
    @DisplayName("Renewal is refused while someone is waiting or the loan is overdue")
    void renewalIsRefusedWhileSomeoneIsWaitingOrTheLoanIsOverdue() {
        // Given
        Loan chensLoan = library.checkout(chen.id(), "EJ-1");
        library.reserve(bilal.id(), EFFECTIVE_JAVA);

        // When / Then
        assertThatThrownBy(() -> library.renew(chen.id(), chensLoan.id())).hasMessageContaining("waiting");

        // When
        Loan ashasLoan = library.checkout(asha.id(), "DD-1");
        clock.advanceDays(15);

        // Then
        assertThatThrownBy(() -> library.renew(asha.id(), ashasLoan.id())).hasMessageContaining("overdue");
    }

    // ---------- reservations ----------

    @Test
    @DisplayName("Returned copy is held for the first member in line")
    void returnedCopyIsHeldForTheFirstMemberInLine() {
        // Given
        library.checkout(asha.id(), "EJ-1");
        Reservation bilals = library.reserve(bilal.id(), EFFECTIVE_JAVA);

        // When
        Reservation chens = library.reserve(chen.id(), EFFECTIVE_JAVA);

        // Then
        assertThat(library.queuePosition(chens.id())).isEqualTo(2);

        // When
        ReturnReceipt receipt = library.returnItem("EJ-1");

        // Then
        assertThat(receipt.heldFor()).contains(bilals);
        assertThat(library.item("EJ-1").status()).isEqualTo(ItemStatus.ON_HOLD);
        assertThat(events).contains("ready:" + bilal.id() + ":EJ-1");
        assertThatThrownBy(() -> library.checkout(chen.id(), "EJ-1")).hasMessageContaining("another member");

        // When
        library.checkout(bilal.id(), "EJ-1");

        // Then
        assertThat(bilals.status()).isEqualTo(Reservation.Status.FULFILLED);
        assertThat(library.queuePosition(chens.id())).isEqualTo(1);
    }

    @Test
    @DisplayName("Uncollected hold expires and passes to the next member")
    void uncollectedHoldExpiresAndPassesToTheNextMember() {
        // Given
        library.checkout(asha.id(), "EJ-1");
        Reservation bilals = library.reserve(bilal.id(), EFFECTIVE_JAVA);
        Reservation chens = library.reserve(chen.id(), EFFECTIVE_JAVA);
        library.returnItem("EJ-1"); // Bilal may collect until 2026-03-05

        // When
        clock.advanceDays(3);

        // Then
        assertThat(library.processExpiredHolds()).isZero();

        // When
        clock.advanceDays(1);

        // Then
        assertThat(library.processExpiredHolds()).isEqualTo(1);
        assertThat(bilals.status()).isEqualTo(Reservation.Status.EXPIRED);
        assertThat(chens.status()).isEqualTo(Reservation.Status.READY);
        assertThat(events).contains("expired:" + bilal.id(), "ready:" + chen.id() + ":EJ-1");
    }

    @Test
    @DisplayName("Cancelling a ready hold passes the copy on")
    void cancellingAReadyHoldPassesTheCopyOn() {
        // Given
        library.checkout(asha.id(), "EJ-1");
        Reservation bilals = library.reserve(bilal.id(), EFFECTIVE_JAVA);
        Reservation chens = library.reserve(chen.id(), EFFECTIVE_JAVA);
        library.returnItem("EJ-1");

        // When / Then
        assertThatThrownBy(() -> library.cancelReservation(chen.id(), bilals.id())).hasMessageContaining("another member");

        // When
        library.cancelReservation(bilal.id(), bilals.id());

        // Then
        assertThat(chens.status()).isEqualTo(Reservation.Status.READY);
        assertThat(chens.heldBarcode()).isEqualTo("EJ-1");
        assertThatThrownBy(() -> library.cancelReservation(bilal.id(), bilals.id())).hasMessageContaining("already");
    }

    @Test
    @DisplayName("Reserving is only for books that are not on the shelf")
    void reservingIsOnlyForBooksThatAreNotOnTheShelf() {
        // When / Then
        assertThatThrownBy(() -> library.reserve(asha.id(), CLEAN_CODE)).hasMessageContaining("on the shelf");

        // When
        library.checkout(asha.id(), "EJ-1");

        // Then
        assertThatThrownBy(() -> library.reserve(asha.id(), EFFECTIVE_JAVA)).hasMessageContaining("already have");

        // When
        library.reserve(bilal.id(), EFFECTIVE_JAVA);

        // Then
        assertThatThrownBy(() -> library.reserve(bilal.id(), EFFECTIVE_JAVA)).hasMessageContaining("already reserved");
    }

    @Test
    @DisplayName("New copy goes straight to the waiting member")
    void newCopyGoesStraightToTheWaitingMember() {
        // Given
        library.checkout(asha.id(), "EJ-1");
        Reservation bilals = library.reserve(bilal.id(), EFFECTIVE_JAVA);

        // When
        library.addCopy(EFFECTIVE_JAVA, "EJ-2", "B2");

        // Then
        assertThat(bilals.heldBarcode()).isEqualTo("EJ-2");
        assertThat(library.availableCopies(EFFECTIVE_JAVA)).isZero();
    }

    @Test
    @DisplayName("Suspended members are skipped in the queue")
    void suspendedMembersAreSkippedInTheQueue() {
        // Given
        library.checkout(asha.id(), "EJ-1");
        Reservation bilals = library.reserve(bilal.id(), EFFECTIVE_JAVA);
        Reservation chens = library.reserve(chen.id(), EFFECTIVE_JAVA);
        library.suspendMember(bilal.id());

        // When
        library.returnItem("EJ-1");

        // Then
        assertThat(bilals.status()).isEqualTo(Reservation.Status.CANCELLED);
        assertThat(chens.status()).isEqualTo(Reservation.Status.READY);
    }

    @Test
    @DisplayName("Holder may take another copy and the held one is released")
    void holderMayTakeAnotherCopyAndTheHeldOneIsReleased() {
        // Given
        library.checkout(asha.id(), "CC-1");
        library.checkout(chen.id(), "CC-2");
        Reservation bilals = library.reserve(bilal.id(), CLEAN_CODE);
        library.returnItem("CC-1"); // held for Bilal
        library.returnItem("CC-2"); // nobody else waiting: back on the shelf

        // When
        library.checkout(bilal.id(), "CC-2");

        // Then
        assertThat(bilals.status()).isEqualTo(Reservation.Status.FULFILLED);
        assertThat(library.item("CC-1").status()).isEqualTo(ItemStatus.AVAILABLE);
        assertThat(library.availableCopies(CLEAN_CODE)).isEqualTo(1);
    }

    // ---------- lost and found ----------

    @Test
    @DisplayName("Lost book costs replacement plus fine and is refunded if found")
    void lostBookCostsReplacementPlusFineAndIsRefundedIfFound() {
        // Given
        library.checkout(asha.id(), "DD-1");

        // When
        clock.advanceDays(18); // 4 days late: (4 - 2) * 0.50 = 1.00

        // Then
        assertThat(library.reportLost("DD-1")).isEqualByComparingTo("51.00");
        assertThat(asha.activeLoans()).isZero();
        assertThat(library.item("DD-1").status()).isEqualTo(ItemStatus.LOST);
        assertThatThrownBy(() -> library.reportLost("DD-1")).hasMessageContaining("already");

        assertThat(library.markFound("DD-1")).isEqualByComparingTo("50.00");
        assertThat(asha.fineBalance()).isEqualByComparingTo("1.00");
        assertThat(library.item("DD-1").status()).isEqualTo(ItemStatus.AVAILABLE);
    }

    @Test
    @DisplayName("Copy lost from the hold shelf keeps the member first in line")
    void copyLostFromTheHoldShelfKeepsTheMemberFirstInLine() {
        // Given
        library.checkout(asha.id(), "CC-1");
        library.checkout(chen.id(), "CC-2");
        Reservation bilals = library.reserve(bilal.id(), CLEAN_CODE);

        // When
        library.returnItem("CC-1");

        // Then
        assertThat(library.reportLost("CC-1")).isEqualByComparingTo("0");
        assertThat(bilals.status()).isEqualTo(Reservation.Status.WAITING);
        assertThat(library.queuePosition(bilals.id())).isEqualTo(1);

        // When
        library.returnItem("CC-2");

        // Then
        assertThat(bilals.heldBarcode()).isEqualTo("CC-2");
    }

    // ---------- reminders ----------

    @Test
    @DisplayName("Reminders before and after the due date")
    void remindersBeforeAndAfterTheDueDate() {
        // Given
        library.checkout(asha.id(), "CC-1"); // due 2026-03-16

        // When
        clock.advanceDays(13);

        // Then
        assertThat(library.sendDueSoonReminders(2)).isEqualTo(1);

        // When
        clock.advanceDays(4);

        // Then
        assertThat(library.sendOverdueReminders()).isEqualTo(1);
        assertThat(events).contains("due-soon:" + asha.id(), "overdue:" + asha.id() + ":3");
    }

    // ---------- concurrency ----------

    @Test
    @DisplayName("Only one member gets the last copy")
    void onlyOneMemberGetsTheLastCopy() throws Exception {
        // Given
        List<Member> crowd = IntStream.range(0, 50)
                .mapToObj(i -> library.registerMember("m" + i, MembershipTier.STANDARD, EXPIRY)).toList();
        CountDownLatch start = new CountDownLatch(1);
        AtomicInteger wins = new AtomicInteger();

        // When
        try (ExecutorService pool = Executors.newVirtualThreadPerTaskExecutor()) {
            for (Member member : crowd) {
                pool.submit(() -> {
                    start.await();
                    try {
                        library.checkout(member.id(), "DD-1");
                        wins.incrementAndGet();
                    } catch (LibraryException expected) {
                        // lost the race
                    }
                    return null;
                });
            }
            start.countDown();
        }

        // Then
        assertThat(wins).hasValue(1);
    }

    @Test
    @DisplayName("Borrowing limit holds when one member borrows many titles at once")
    void borrowingLimitHoldsWhenOneMemberBorrowsManyTitlesAtOnce() throws Exception {
        // Given
        for (int i = 0; i < 10; i++) {
            library.addBook(Book.lendable("10000000000" + i, "Title " + i, "Author", "Misc", 2020, "10.00"));
            library.addCopy("10000000000" + i, "T" + i, "Z");
        }
        CountDownLatch start = new CountDownLatch(1);
        AtomicInteger wins = new AtomicInteger();

        // When
        try (ExecutorService pool = Executors.newVirtualThreadPerTaskExecutor()) {
            for (int i = 0; i < 10; i++) {
                String barcode = "T" + i;
                pool.submit(() -> {
                    start.await();
                    try {
                        library.checkout(asha.id(), barcode);
                        wins.incrementAndGet();
                    } catch (LibraryException expected) {
                        // over the limit
                    }
                    return null;
                });
            }
            start.countDown();
        }

        // Then
        assertThat(wins).hasValue(3);
        assertThat(asha.activeLoans()).isEqualTo(3);
        assertThat(library.loansOf(asha.id())).hasSize(3);
    }

    @Test
    @DisplayName("However borrowing, returning, reserving, cancelling and expiring mix, no copy is lent twice and none stands on the shelf while someone waits")
    void copiesLoansAndQueuesAlwaysAgree() {
        // Given
        List<Member> crowd = IntStream.range(0, 20)
                .mapToObj(i -> library.registerMember("m" + i, MembershipTier.PREMIUM, EXPIRY)).toList();
        List<Reservation> reservations = new CopyOnWriteArrayList<>();
        CountDownLatch start = new CountDownLatch(1);

        // When
        try (ExecutorService pool = Executors.newVirtualThreadPerTaskExecutor()) {
            for (Member member : crowd) {
                pool.submit(() -> {
                    start.await();
                    Random random = new Random(member.id().hashCode());
                    for (int step = 0; step < 200; step++) {
                        String barcode = random.nextBoolean() ? "CC-1" : "CC-2";
                        try {
                            switch (random.nextInt(5)) {
                                case 0 -> library.checkout(member.id(), barcode);
                                case 1 -> library.returnItem(barcode);
                                case 2 -> reservations.add(library.reserve(member.id(), CLEAN_CODE));
                                case 3 -> {
                                    if (!reservations.isEmpty()) {
                                        Reservation any = reservations.get(random.nextInt(reservations.size()));
                                        library.cancelReservation(any.memberId(), any.id());
                                    }
                                }
                                default -> {
                                    if (random.nextInt(10) == 0) {
                                        clock.advanceDays(1);
                                    }
                                    library.processExpiredHolds();
                                }
                            }
                        } catch (LibraryException refused) {
                            // not on loan, not on the shelf, overdue: expected
                        }
                    }
                    return null;
                });
            }
            start.countDown();
        }

        // Then
        long waiting = reservations.stream().filter(r -> r.status() == Reservation.Status.WAITING).count();
        List<String> held = reservations.stream().filter(r -> r.status() == Reservation.Status.READY)
                .map(Reservation::heldBarcode).toList();
        List<String> lent = crowd.stream().flatMap(m -> library.loansOf(m.id()).stream()).map(Loan::barcode).toList();
        for (String barcode : List.of("CC-1", "CC-2")) {
            ItemStatus status = library.item(barcode).status();
            assertThat(lent.stream().filter(barcode::equals)).hasSize(status == ItemStatus.ON_LOAN ? 1 : 0);
            assertThat(held.stream().filter(barcode::equals)).hasSize(status == ItemStatus.ON_HOLD ? 1 : 0);
        }
        assertThat(waiting == 0 || library.availableCopies(CLEAN_CODE) == 0).isTrue();
        assertThat(crowd).allSatisfy(m -> assertThat(m.activeLoans()).isEqualTo(library.loansOf(m.id()).size()));
        assertThat(reservations).extracting(Reservation::status).contains(Reservation.Status.FULFILLED);
    }
}
