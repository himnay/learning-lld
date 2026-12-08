package com.lld.library.service;

import com.lld.library.catalog.Catalog;
import com.lld.library.model.Book;
import com.lld.library.model.BookItem;
import com.lld.library.model.ItemStatus;
import com.lld.library.model.Loan;
import com.lld.library.model.Member;
import com.lld.library.model.MembershipTier;
import com.lld.library.model.Reservation;
import com.lld.library.model.ReturnReceipt;
import com.lld.library.notification.LibraryEventListener;
import com.lld.library.policy.FinePolicy;

import java.math.BigDecimal;
import java.time.Clock;
import java.time.LocalDate;
import java.time.temporal.ChronoUnit;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.Deque;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.locks.ReentrantLock;
import java.util.function.Consumer;
import java.util.function.Supplier;

/**
 * Facade for circulation.
 *
 * <p><b>Locking.</b> Everything that touches the copies, loans or reservation queue of one title
 * runs under that title's lock (one {@link ReentrantLock} per ISBN): different titles never
 * contend, and "return + hand the copy to the next member in line" is atomic. A member can borrow
 * different titles at the same moment, so the per-member limit is a CAS counter on the member.
 * Notifications are collected under the lock and sent after it is released.
 *
 * <p><b>Invariant (per title).</b> If a copy is AVAILABLE on the shelf, nobody eligible is WAITING.
 * Every path that frees a copy (return, cancel, hold expiry, lost-and-found, new copy) goes through
 * {@link #handToNextReservationOrShelve}, which keeps it true.
 */
public final class LibraryService {

    private static final System.Logger LOG = System.getLogger(LibraryService.class.getName());

    private final Catalog catalog = new Catalog();
    private final FinePolicy finePolicy;
    private final Clock clock;
    private final int holdDays;
    private final BigDecimal maxUnpaidFines;

    private final Map<String, BookItem> items = new ConcurrentHashMap<>();
    private final Map<String, List<BookItem>> itemsByIsbn = new ConcurrentHashMap<>();
    private final Map<String, Member> members = new ConcurrentHashMap<>();
    private final Map<String, Loan> loans = new ConcurrentHashMap<>();
    private final Map<String, Loan> activeLoanByBarcode = new ConcurrentHashMap<>();
    private final Map<String, Set<Loan>> activeLoansByMember = new ConcurrentHashMap<>();
    private final Map<String, Loan> lostLoanByBarcode = new ConcurrentHashMap<>();
    private final Map<String, Reservation> reservations = new ConcurrentHashMap<>();
    private final Map<String, Deque<Reservation>> queues = new ConcurrentHashMap<>(); // each deque guarded by its ISBN lock
    private final Map<String, Reservation> readyHoldByBarcode = new ConcurrentHashMap<>();
    private final Map<String, ReentrantLock> isbnLocks = new ConcurrentHashMap<>();
    private final List<LibraryEventListener> listeners = new CopyOnWriteArrayList<>();
    private final AtomicLong ids = new AtomicLong();

    public LibraryService(FinePolicy finePolicy, Clock clock, int holdDays, BigDecimal maxUnpaidFines) {
        this.finePolicy = Objects.requireNonNull(finePolicy, "finePolicy");
        this.clock = Objects.requireNonNull(clock, "clock");
        this.maxUnpaidFines = Objects.requireNonNull(maxUnpaidFines, "maxUnpaidFines");
        if (holdDays < 1) {
            throw new IllegalArgumentException("holdDays must be >= 1");
        }
        this.holdDays = holdDays;
    }

    // ---------- catalog and members ----------

    public void addBook(Book book) {
        catalog.add(book);
    }

    /** A new copy goes straight to the first member waiting for the title, if any. */
    public BookItem addCopy(String isbn, String barcode, String rack) {
        Book book = book(isbn);
        BookItem item = new BookItem(barcode, book.isbn(), rack);
        List<Runnable> events = new ArrayList<>();
        withIsbnLock(book.isbn(), () -> {
            if (items.putIfAbsent(barcode, item) != null) {
                throw new IllegalArgumentException("Barcode " + barcode + " already exists");
            }
            itemsByIsbn.computeIfAbsent(book.isbn(), k -> new CopyOnWriteArrayList<>()).add(item);
            handToNextReservationOrShelve(item, events);
            return item;
        });
        fire(events);
        return item;
    }

    public Member registerMember(String name, MembershipTier tier, LocalDate membershipExpiresOn) {
        Member member = new Member("M" + ids.incrementAndGet(), name, tier, membershipExpiresOn);
        members.put(member.id(), member);
        return member;
    }

    public void suspendMember(String memberId) {
        member(memberId).setStatus(Member.Status.SUSPENDED);
    }

    public void reinstateMember(String memberId) {
        member(memberId).setStatus(Member.Status.ACTIVE);
    }

    public List<Book> search(String query) {
        return catalog.search(query);
    }

    public long availableCopies(String isbn) {
        return itemsByIsbn.getOrDefault(book(isbn).isbn(), List.of()).stream()
                .filter(item -> item.status() == ItemStatus.AVAILABLE)
                .count();
    }

    /** The member's current loans, soonest due first. */
    public List<Loan> loansOf(String memberId) {
        member(memberId);
        return activeLoansByMember.getOrDefault(memberId, Set.of()).stream()
                .sorted(Comparator.comparing(Loan::dueOn).thenComparing(Loan::id))
                .toList();
    }

    // ---------- circulation ----------

    public Loan checkout(String memberId, String barcode) {
        Member member = member(memberId);
        BookItem item = item(barcode);
        Book book = book(item.isbn());
        if (book.referenceOnly()) {
            throw new LibraryException("'" + book.title() + "' is reference-only and cannot leave the library");
        }
        LocalDate today = today();
        requireInGoodStanding(member, today);
        List<Runnable> events = new ArrayList<>();
        Loan loan = withIsbnLock(item.isbn(), () -> {
            Reservation ownHold = readyHoldOf(memberId, item.isbn());
            switch (item.status()) {
                case AVAILABLE -> {
                    // Anyone may take it, including a member whose hold is on another copy (see below).
                }
                case ON_HOLD -> {
                    if (ownHold == null || !ownHold.heldBarcode().equals(barcode)) {
                        throw new LibraryException("Copy " + barcode + " is on the hold shelf for another member");
                    }
                }
                default -> throw new LibraryException("Copy " + barcode + " is " + item.status());
            }
            if (hasTitle(memberId, item.isbn())) {
                throw new LibraryException(member.name() + " already has a copy of '" + book.title() + "'");
            }
            if (!member.tryAcquireLoanSlot()) {
                throw new LibraryException(member.name() + " reached the " + member.tier() + " limit of "
                        + member.tier().maxLoans() + " books");
            }
            Loan created = new Loan("L" + ids.incrementAndGet(), barcode, item.isbn(), memberId, today,
                    dueDate(member, today));
            item.setStatus(ItemStatus.ON_LOAN);
            loans.put(created.id(), created);
            activeLoanByBarcode.put(barcode, created);
            activeLoansByMember.computeIfAbsent(memberId, k -> ConcurrentHashMap.newKeySet()).add(created);
            if (ownHold != null) {
                ownHold.setStatus(Reservation.Status.FULFILLED);
                readyHoldByBarcode.remove(ownHold.heldBarcode());
                if (!ownHold.heldBarcode().equals(barcode)) {
                    // They took a different copy from the shelf: the copy held for them moves on.
                    handToNextReservationOrShelve(item(ownHold.heldBarcode()), events);
                }
            }
            return created;
        });
        fire(events);
        return loan;
    }

    /** Anyone may drop the copy at the desk; the fine goes to the borrower. */
    public ReturnReceipt returnItem(String barcode) {
        BookItem item = item(barcode);
        LocalDate today = today();
        List<Runnable> events = new ArrayList<>();
        ReturnReceipt receipt = withIsbnLock(item.isbn(), () -> {
            Loan loan = activeLoanByBarcode.remove(barcode);
            if (loan == null) {
                throw new LibraryException("Copy " + barcode + " is not on loan");
            }
            BigDecimal fine = finePolicy.fineFor(loan.dueOn(), today);
            loan.close(Loan.Status.RETURNED, today, fine);
            Member borrower = member(loan.memberId());
            endLoan(loan, borrower);
            if (fine.signum() > 0) {
                borrower.addFine(fine);
            }
            Optional<Reservation> heldFor = handToNextReservationOrShelve(item, events);
            return new ReturnReceipt(loan, fine, heldFor);
        });
        fire(events);
        return receipt;
    }

    /** Extends from the current due date. Blocked if overdue, out of renewals, or someone is waiting. */
    public Loan renew(String memberId, String loanId) {
        Loan loan = loan(loanId);
        if (!loan.memberId().equals(memberId)) {
            throw new LibraryException("Loan " + loanId + " belongs to another member");
        }
        Member member = member(memberId);
        LocalDate today = today();
        return withIsbnLock(loan.isbn(), () -> {
            if (loan.status() != Loan.Status.ACTIVE) {
                throw new LibraryException("Loan " + loanId + " is " + loan.status());
            }
            requireInGoodStanding(member, today); // includes "no overdue loans", this one too
            if (loan.renewals() >= member.tier().maxRenewals()) {
                throw new LibraryException("Renewal limit of " + member.tier().maxRenewals() + " reached");
            }
            boolean othersWaiting = queue(loan.isbn()).stream()
                    .anyMatch(r -> canStillBorrow(member(r.memberId()), today));
            if (othersWaiting) {
                throw new LibraryException("Other members are waiting for this title");
            }
            LocalDate newDue = dueDate(member, loan.dueOn());
            if (!newDue.isAfter(loan.dueOn())) {
                throw new LibraryException("Membership ends on " + member.membershipExpiresOn()
                        + "; renew the membership first");
            }
            loan.renew(newDue);
            return loan;
        });
    }

    /** Joins the FIFO queue of a title. Only allowed when no copy is on the shelf. */
    public Reservation reserve(String memberId, String isbn) {
        Member member = member(memberId);
        Book book = book(isbn);
        if (book.referenceOnly()) {
            throw new LibraryException("Reference-only books cannot be reserved");
        }
        LocalDate today = today();
        requireInGoodStanding(member, today);
        return withIsbnLock(book.isbn(), () -> {
            if (availableCopies(book.isbn()) > 0) {
                throw new LibraryException("A copy is on the shelf; borrow it instead of reserving");
            }
            if (hasTitle(memberId, book.isbn())) {
                throw new LibraryException("You already have this book");
            }
            boolean alreadyReserved = queue(book.isbn()).stream().anyMatch(r -> r.memberId().equals(memberId))
                    || readyHoldOf(memberId, book.isbn()) != null;
            if (alreadyReserved) {
                throw new LibraryException("You already reserved this book");
            }
            Reservation reservation = new Reservation("R" + ids.incrementAndGet(), book.isbn(), memberId, today);
            queue(book.isbn()).addLast(reservation);
            reservations.put(reservation.id(), reservation);
            return reservation;
        });
    }

    /** 1-based place in the queue; 0 once the reservation is no longer waiting. */
    public int queuePosition(String reservationId) {
        Reservation reservation = reservation(reservationId);
        return withIsbnLock(reservation.isbn(), () -> {
            int position = 1;
            for (Reservation queued : queue(reservation.isbn())) {
                if (queued == reservation) {
                    return position;
                }
                position++;
            }
            return 0;
        });
    }

    /** Cancelling a READY hold passes the copy on to the next member in line. */
    public Reservation cancelReservation(String memberId, String reservationId) {
        Reservation reservation = reservation(reservationId);
        if (!reservation.memberId().equals(memberId)) {
            throw new LibraryException("Reservation " + reservationId + " belongs to another member");
        }
        List<Runnable> events = new ArrayList<>();
        withIsbnLock(reservation.isbn(), () -> {
            switch (reservation.status()) {
                case WAITING -> {
                    reservation.setStatus(Reservation.Status.CANCELLED);
                    queue(reservation.isbn()).remove(reservation);
                }
                case READY -> {
                    String barcode = reservation.heldBarcode();
                    reservation.setStatus(Reservation.Status.CANCELLED);
                    readyHoldByBarcode.remove(barcode);
                    handToNextReservationOrShelve(item(barcode), events);
                }
                default -> throw new LibraryException("Reservation " + reservationId + " is already "
                        + reservation.status());
            }
            return reservation;
        });
        fire(events);
        return reservation;
    }

    /** Daily job: holds not collected in time expire and the copy moves to the next member. */
    public int processExpiredHolds() {
        LocalDate today = today();
        int expired = 0;
        for (Reservation hold : List.copyOf(readyHoldByBarcode.values())) {
            List<Runnable> events = new ArrayList<>();
            boolean didExpire = withIsbnLock(hold.isbn(), () -> {
                if (hold.status() != Reservation.Status.READY || !today.isAfter(hold.holdExpiresOn())) {
                    return false; // collected or cancelled meanwhile, or still within the hold period
                }
                String barcode = hold.heldBarcode();
                hold.setStatus(Reservation.Status.EXPIRED);
                readyHoldByBarcode.remove(barcode);
                events.add(() -> notifyListeners(listener -> listener.onHoldExpired(hold)));
                handToNextReservationOrShelve(item(barcode), events);
                return true;
            });
            fire(events);
            if (didExpire) {
                expired++;
            }
        }
        return expired;
    }

    /**
     * Marks a copy lost. On loan: the borrower pays the replacement cost plus the overdue fine so far
     * and gets the slot back. On the hold shelf: the member keeps their place at the head of the queue.
     */
    public BigDecimal reportLost(String barcode) {
        BookItem item = item(barcode);
        Book book = book(item.isbn());
        LocalDate today = today();
        List<Runnable> events = new ArrayList<>();
        BigDecimal charge = withIsbnLock(item.isbn(), () -> switch (item.status()) {
            case LOST -> throw new LibraryException("Copy " + barcode + " is already marked lost");
            case AVAILABLE -> {
                item.setStatus(ItemStatus.LOST); // missing from the open shelf: nobody to charge
                yield BigDecimal.ZERO;
            }
            case ON_HOLD -> {
                item.setStatus(ItemStatus.LOST);
                Reservation hold = readyHoldByBarcode.remove(barcode);
                hold.backToWaiting();
                queue(item.isbn()).addFirst(hold);
                offerShelfCopy(item.isbn(), events);
                yield BigDecimal.ZERO;
            }
            case ON_LOAN -> {
                item.setStatus(ItemStatus.LOST);
                Loan loan = activeLoanByBarcode.remove(barcode);
                BigDecimal total = book.replacementCost().add(finePolicy.fineFor(loan.dueOn(), today));
                loan.close(Loan.Status.LOST, today, total);
                Member borrower = member(loan.memberId());
                endLoan(loan, borrower);
                borrower.addFine(total);
                lostLoanByBarcode.put(barcode, loan);
                yield total;
            }
        });
        fire(events);
        return charge;
    }

    /** A lost copy turned up: it goes back into circulation and the borrower gets the replacement cost back. */
    public BigDecimal markFound(String barcode) {
        BookItem item = item(barcode);
        Book book = book(item.isbn());
        List<Runnable> events = new ArrayList<>();
        BigDecimal refund = withIsbnLock(item.isbn(), () -> {
            if (item.status() != ItemStatus.LOST) {
                throw new LibraryException("Copy " + barcode + " is not marked lost");
            }
            Loan lostLoan = lostLoanByBarcode.remove(barcode);
            BigDecimal refunded = BigDecimal.ZERO;
            if (lostLoan != null) {
                refunded = book.replacementCost();
                member(lostLoan.memberId()).credit(refunded); // the overdue part of the charge stays
            }
            handToNextReservationOrShelve(item, events);
            return refunded;
        });
        fire(events);
        return refund;
    }

    /** Daily job: reminds borrowers whose books are due within {@code daysAhead} days. */
    public int sendDueSoonReminders(int daysAhead) {
        LocalDate today = today();
        LocalDate horizon = today.plusDays(daysAhead);
        int sent = 0;
        for (Loan loan : activeLoanByBarcode.values()) {
            if (!loan.dueOn().isBefore(today) && !loan.dueOn().isAfter(horizon)) {
                notifyListeners(listener -> listener.onDueSoon(loan));
                sent++;
            }
        }
        return sent;
    }

    /** Daily job: reminds every borrower whose book is overdue. */
    public int sendOverdueReminders() {
        LocalDate today = today();
        int sent = 0;
        for (Loan loan : activeLoanByBarcode.values()) {
            if (loan.isOverdueOn(today)) {
                long daysLate = ChronoUnit.DAYS.between(loan.dueOn(), today);
                notifyListeners(listener -> listener.onOverdue(loan, daysLate));
                sent++;
            }
        }
        return sent;
    }

    public void payFine(String memberId, BigDecimal amount) {
        member(memberId).payFine(amount);
    }

    public void addListener(LibraryEventListener listener) {
        listeners.add(Objects.requireNonNull(listener, "listener"));
    }

    public BookItem item(String barcode) {
        BookItem item = items.get(barcode);
        if (item == null) {
            throw new IllegalArgumentException("Unknown barcode " + barcode);
        }
        return item;
    }

    public Member member(String memberId) {
        Member member = members.get(memberId);
        if (member == null) {
            throw new IllegalArgumentException("Unknown member " + memberId);
        }
        return member;
    }

    // ---------- internals ----------

    /** Under the ISBN lock. Skips members who can no longer borrow (suspended, expired membership). */
    private Optional<Reservation> handToNextReservationOrShelve(BookItem item, List<Runnable> events) {
        Deque<Reservation> queue = queue(item.isbn());
        LocalDate today = today();
        Reservation next;
        while ((next = queue.pollFirst()) != null) {
            if (next.status() != Reservation.Status.WAITING) {
                continue;
            }
            if (!canStillBorrow(member(next.memberId()), today)) {
                next.setStatus(Reservation.Status.CANCELLED);
                continue;
            }
            next.markReady(item.barcode(), today.plusDays(holdDays));
            item.setStatus(ItemStatus.ON_HOLD);
            readyHoldByBarcode.put(item.barcode(), next);
            Reservation ready = next;
            events.add(() -> notifyListeners(listener -> listener.onHoldReady(ready)));
            return Optional.of(ready);
        }
        item.setStatus(ItemStatus.AVAILABLE);
        return Optional.empty();
    }

    /** Under the ISBN lock: after someone re-joins the queue, a copy on the shelf goes to them. */
    private void offerShelfCopy(String isbn, List<Runnable> events) {
        itemsByIsbn.getOrDefault(isbn, List.of()).stream()
                .filter(copy -> copy.status() == ItemStatus.AVAILABLE)
                .findFirst()
                .ifPresent(copy -> handToNextReservationOrShelve(copy, events));
    }

    private void endLoan(Loan loan, Member borrower) {
        Set<Loan> active = activeLoansByMember.get(loan.memberId());
        if (active != null) {
            active.remove(loan);
        }
        borrower.releaseLoanSlot();
    }

    private void requireInGoodStanding(Member member, LocalDate today) {
        if (member.status() != Member.Status.ACTIVE) {
            throw new LibraryException(member.name() + " is suspended");
        }
        if (!member.isMembershipValidOn(today)) {
            throw new LibraryException(member.name() + "'s membership has expired");
        }
        if (member.fineBalance().compareTo(maxUnpaidFines) > 0) {
            throw new LibraryException(member.name() + " has unpaid fines of " + member.fineBalance());
        }
        boolean hasOverdue = activeLoansByMember.getOrDefault(member.id(), Set.of()).stream()
                .anyMatch(loan -> loan.isOverdueOn(today));
        if (hasOverdue) {
            throw new LibraryException(member.name() + " has overdue books; return them first");
        }
    }

    private static boolean canStillBorrow(Member member, LocalDate today) {
        return member.status() == Member.Status.ACTIVE && member.isMembershipValidOn(today);
    }

    /** Never later than the end of the membership, so the borrower is still reachable. */
    private static LocalDate dueDate(Member member, LocalDate from) {
        LocalDate due = from.plusDays(member.tier().loanDays());
        return due.isAfter(member.membershipExpiresOn()) ? member.membershipExpiresOn() : due;
    }

    private boolean hasTitle(String memberId, String isbn) {
        return activeLoansByMember.getOrDefault(memberId, Set.of()).stream().anyMatch(loan -> loan.isbn().equals(isbn));
    }

    private Reservation readyHoldOf(String memberId, String isbn) {
        return readyHoldByBarcode.values().stream()
                .filter(r -> r.memberId().equals(memberId) && r.isbn().equals(isbn))
                .findFirst()
                .orElse(null);
    }

    private <T> T withIsbnLock(String isbn, Supplier<T> action) {
        ReentrantLock lock = isbnLocks.computeIfAbsent(isbn, k -> new ReentrantLock());
        lock.lock();
        try {
            return action.get();
        } finally {
            lock.unlock();
        }
    }

    private Deque<Reservation> queue(String isbn) {
        return queues.computeIfAbsent(isbn, k -> new ArrayDeque<>());
    }

    private Book book(String isbn) {
        return catalog.find(isbn).orElseThrow(() -> new IllegalArgumentException("Unknown ISBN " + isbn));
    }

    private Loan loan(String loanId) {
        Loan loan = loans.get(loanId);
        if (loan == null) {
            throw new IllegalArgumentException("Unknown loan " + loanId);
        }
        return loan;
    }

    private Reservation reservation(String reservationId) {
        Reservation reservation = reservations.get(reservationId);
        if (reservation == null) {
            throw new IllegalArgumentException("Unknown reservation " + reservationId);
        }
        return reservation;
    }

    private LocalDate today() {
        return LocalDate.now(clock);
    }

    private static void fire(List<Runnable> events) {
        events.forEach(Runnable::run);
    }

    private void notifyListeners(Consumer<LibraryEventListener> event) {
        for (LibraryEventListener listener : listeners) {
            try {
                event.accept(listener);
            } catch (RuntimeException e) {
                LOG.log(System.Logger.Level.WARNING, "Listener failed: " + e);
            }
        }
    }
}
