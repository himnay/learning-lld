package com.lld.library;

import com.lld.library.model.Book;
import com.lld.library.model.Loan;
import com.lld.library.model.Member;
import com.lld.library.model.MembershipTier;
import com.lld.library.model.Reservation;
import com.lld.library.model.ReturnReceipt;
import com.lld.library.notification.LibraryEventListener;
import com.lld.library.policy.PerDayFinePolicy;
import com.lld.library.service.LibraryException;
import com.lld.library.service.LibraryService;

import java.math.BigDecimal;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.List;

public final class LibraryManagementDemo {

    private static final String CLEAN_CODE = "978-0132350884";
    private static final String EFFECTIVE_JAVA = "978-0134685991";

    public static void main(String[] args) {
        DemoClock clock = new DemoClock(Instant.parse("2026-03-02T10:00:00Z"));
        LibraryService library = new LibraryService(
                new PerDayFinePolicy(new BigDecimal("0.50"), 2, new BigDecimal("20.00")),
                clock, 3, new BigDecimal("5.00"));
        library.addListener(new LibraryEventListener() {
            @Override
            public void onHoldReady(Reservation r) {
                System.out.println("  [notify] " + r.memberId() + ": copy " + r.heldBarcode()
                        + " is on the hold shelf until " + r.holdExpiresOn());
            }

            @Override
            public void onHoldExpired(Reservation r) {
                System.out.println("  [notify] " + r.memberId() + ": your hold on " + r.isbn() + " expired");
            }

            @Override
            public void onOverdue(Loan loan, long daysLate) {
                System.out.println("  [notify] " + loan.memberId() + ": " + loan.barcode() + " is " + daysLate + " days overdue");
            }
        });

        library.addBook(Book.lendable(CLEAN_CODE, "Clean Code", "Robert C. Martin", "Software Engineering", 2008, "40.00"));
        library.addBook(Book.lendable(EFFECTIVE_JAVA, "Effective Java", "Joshua Bloch", "Programming", 2018, "45.00"));
        library.addCopy(CLEAN_CODE, "CC-1", "A1");
        library.addCopy(EFFECTIVE_JAVA, "EJ-1", "B2");

        LocalDate expiry = LocalDate.of(2027, 3, 1);
        Member asha = library.registerMember("Asha", MembershipTier.STANDARD, expiry);
        Member bilal = library.registerMember("Bilal", MembershipTier.STANDARD, expiry);
        Member chen = library.registerMember("Chen", MembershipTier.PREMIUM, expiry);

        System.out.println("Search 'rob mart'       -> " + titles(library.search("rob mart")));
        System.out.println("Search 'author:bloch'   -> " + titles(library.search("author:bloch")));

        Loan ashaLoan = library.checkout(asha.id(), "EJ-1");
        System.out.println(asha.name() + " borrowed EJ-1, due " + ashaLoan.dueOn());
        Reservation bilalHold = library.reserve(bilal.id(), EFFECTIVE_JAVA);
        Reservation chenHold = library.reserve(chen.id(), EFFECTIVE_JAVA);
        System.out.println("Queue: Bilal #" + library.queuePosition(bilalHold.id())
                + ", Chen #" + library.queuePosition(chenHold.id()));
        try {
            library.renew(asha.id(), ashaLoan.id());
        } catch (LibraryException e) {
            System.out.println("Renewal refused: " + e.getMessage());
        }

        clock.advanceDays(19);
        library.sendOverdueReminders();
        ReturnReceipt receipt = library.returnItem("EJ-1");
        System.out.println("Returned 5 days late: fine " + receipt.fine() + ", copy now held for "
                + receipt.heldFor().map(Reservation::memberId).orElse("nobody"));

        clock.advanceDays(4);
        System.out.println("Expired holds: " + library.processExpiredHolds());
        Loan chenLoan = library.checkout(chen.id(), "EJ-1");
        System.out.println(chen.name() + " collected EJ-1, due " + chenLoan.dueOn() + " (premium: 28 days)");

        System.out.println(chen.name() + " reports EJ-1 lost, charged " + library.reportLost("EJ-1"));
        System.out.println("EJ-1 found, refunded " + library.markFound("EJ-1")
                + "; " + chen.name() + "'s balance " + chen.fineBalance()
                + "; copies of Effective Java on the shelf: " + library.availableCopies(EFFECTIVE_JAVA));
    }

    private static List<String> titles(List<Book> books) {
        return books.stream().map(Book::title).toList();
    }

    /** Settable clock so the demo can jump forward in days. */
    private static final class DemoClock extends Clock {
        private Instant now;

        DemoClock(Instant start) {
            this.now = start;
        }

        void advanceDays(long days) {
            now = now.plus(Duration.ofDays(days));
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
}
