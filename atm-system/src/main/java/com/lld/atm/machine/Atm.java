package com.lld.atm.machine;

import com.lld.atm.AtmException;
import com.lld.atm.hardware.CashDispenser;
import com.lld.atm.hardware.DepositModule;
import com.lld.atm.hardware.ReceiptPrinter;
import com.lld.atm.host.DeclinedException;
import com.lld.atm.host.HostGateway;
import com.lld.atm.host.HostUnavailableException;
import com.lld.atm.host.RetainCardException;
import com.lld.atm.machine.AdviceQueue.Advice;
import com.lld.atm.machine.AdviceQueue.Reversal;
import com.lld.atm.model.CardData;
import com.lld.atm.model.Money;
import com.lld.atm.model.Note;

import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.EnumSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.locks.ReentrantLock;
import java.util.function.Function;
import java.util.function.Supplier;

/**
 * One cash machine: the context of the State pattern. Public methods are the buttons, slots and the timer;
 * each one hands the event to the current {@link AtmState} and stores the state it returns.
 *
 * <p>An ATM serves one customer at a time, so one lock guards the whole machine: customer actions, the timer
 * and the operator never interleave. Calls to the bank happen under that lock; they are bounded by the
 * network timeout, and a slow bank only ever delays this one machine.
 */
public final class Atm {

    private final String id;
    private final String ownerBin;
    private final Clock clock;
    private final HostGateway host;
    private final CashDispenser dispenser;
    private final DepositModule deposits;
    private final ReceiptPrinter printer;
    private final AtmSettings settings;
    private final Journal journal = new Journal();
    private final AdviceQueue advices = new AdviceQueue();
    private final List<CardData> retainedCards = new ArrayList<>();
    private final ReentrantLock lock = new ReentrantLock();
    private volatile AtmState state = new AtmState.Idle();
    private long sequence;

    /**
     * @param ownerBin cards with this BIN belong to the ATM's own bank and pay no fee
     */
    public Atm(String id, String ownerBin, Clock clock, HostGateway host, CashDispenser dispenser,
               DepositModule deposits, ReceiptPrinter printer, AtmSettings settings) {
        this.id = id;
        this.ownerBin = ownerBin;
        this.clock = clock;
        this.host = host;
        this.dispenser = dispenser;
        this.deposits = deposits;
        this.printer = printer;
        this.settings = settings;
    }

    public String id() {
        return id;
    }

    // ---- customer ------------------------------------------------------------------------------------------

    public Screen insertCard(CardData card) {
        return handle(state -> state.insertCard(this, card));
    }

    public Screen enterPin(String pin) {
        return handle(state -> state.enterPin(this, pin));
    }

    public Screen balance(String accountId) {
        return handle(state -> state.balance(this, accountId));
    }

    public Screen withdraw(String accountId, Money amount) {
        return withdraw(accountId, amount, Money.ZERO);
    }

    /** {@code acceptedFee} is the fee the customer saw and agreed to; a higher fee stops the withdrawal. */
    public Screen withdraw(String accountId, Money amount, Money acceptedFee) {
        return handle(state -> state.withdraw(this, accountId, amount, acceptedFee));
    }

    public Screen depositNotes(String accountId, List<Note> notes) {
        return handle(state -> state.depositNotes(this, accountId, notes));
    }

    public Screen confirmDeposit() {
        return handle(state -> state.confirmDeposit(this));
    }

    public Screen transfer(String fromAccountId, String toAccountId, Money amount) {
        return handle(state -> state.transfer(this, fromAccountId, toAccountId, amount));
    }

    public Screen statement(String accountId) {
        return handle(state -> state.statement(this, accountId));
    }

    public Screen changePin(String oldPin, String newPin) {
        return handle(state -> state.changePin(this, oldPin, newPin));
    }

    /** Cancels the current step, or ends the session and returns the card. */
    public Screen cancel() {
        return handle(state -> state.cancel(this));
    }

    public Screen takeCard() {
        return handle(state -> state.takeCard(this));
    }

    public Screen takeCash() {
        return handle(state -> state.takeCash(this));
    }

    /** Run every second by the machine's timer: resends queued advices and applies due timeouts. */
    public Optional<Screen> tick() {
        lock.lock();
        try {
            advices.flush(host, this::journal);
            Optional<Transition> due = state.timeout(this, now());
            due.ifPresent(transition -> state = transition.next());
            return due.map(Transition::screen);
        } finally {
            lock.unlock();
        }
    }

    // ---- operator ------------------------------------------------------------------------------------------

    public void enterMaintenance(String operator) {
        lock.lock();
        try {
            if (!(state instanceof AtmState.Idle)) {
                throw new AtmException("Wait until the customer has finished");
            }
            state = new AtmState.Maintenance(operator);
            journal("maintenance started by " + operator);
        } finally {
            lock.unlock();
        }
    }

    public void replenish(int denomination, int notes) {
        operate(() -> {
            dispenser.load(denomination, notes);
            journal("loaded " + notes + " x " + denomination);
        });
    }

    public Map<Integer, Integer> collectDeposits() {
        return operate(() -> {
            Map<Integer, Integer> collected = deposits.collect();
            journal("deposit bin emptied: " + CashDispenser.describe(collected));
            return collected;
        });
    }

    public List<CardData> collectRetainedCards() {
        return operate(() -> {
            List<CardData> cards = List.copyOf(retainedCards);
            retainedCards.clear();
            journal(cards.size() + " retained cards collected");
            return cards;
        });
    }

    public void loadPaper(int sheets) {
        operate(() -> printer.load(sheets));
    }

    public void clearDispenserFault() {
        operate(() -> {
            dispenser.clearFault();
            journal("dispenser fault cleared");
        });
    }

    public void exitMaintenance() {
        operate(() -> {
            state = new AtmState.Idle();
            journal("maintenance finished");
        });
    }

    // ---- read-only -----------------------------------------------------------------------------------------

    public AtmState state() {
        return state;
    }

    public Set<Service> availableServices() {
        Set<Service> services = EnumSet.of(Service.BALANCE, Service.TRANSFER, Service.STATEMENT, Service.CHANGE_PIN);
        lock.lock();
        try {
            if (dispenser.isAvailable()) {
                services.add(Service.WITHDRAW);
            }
            if (deposits.isAvailable()) {
                services.add(Service.DEPOSIT);
            }
            return services;
        } finally {
            lock.unlock();
        }
    }

    public List<JournalEntry> journal() {
        return journal.entries();
    }

    public int pendingAdvices() {
        lock.lock();
        try {
            return advices.size();
        } finally {
            lock.unlock();
        }
    }

    public int retainedCardCount() {
        lock.lock();
        try {
            return retainedCards.size();
        } finally {
            lock.unlock();
        }
    }

    // ---- context for the states (called under the lock) ---------------------------------------------------

    Instant now() {
        return clock.instant();
    }

    LocalDate today() {
        return LocalDate.ofInstant(clock.instant(), clock.getZone());
    }

    HostGateway host() {
        return host;
    }

    CashDispenser dispenser() {
        return dispenser;
    }

    DepositModule deposits() {
        return deposits;
    }

    AtmSettings settings() {
        return settings;
    }

    boolean isOwnCard(CardData card) {
        return card.bin().equals(ownerBin);
    }

    /** Unique per ATM, like a system trace audit number: the bank uses it to apply each message once. */
    String nextTxnId() {
        return id + "-" + "%06d".formatted(++sequence);
    }

    void journal(String text) {
        journal.record(now(), text);
    }

    /** Sends (or queues) an advice; true if the bank applied it now. */
    boolean advise(Advice advice) {
        return advices.submit(advice, host, this::journal);
    }

    void printReceipt(String text) {
        if (!printer.print(text)) {
            journal("no paper: receipt not printed");
        }
    }

    Screen menu(Session session, String message) {
        List<String> options = availableServices().stream()
                .filter(service -> service != Service.TRANSFER || session.accounts().size() > 1)
                .map(Service::label)
                .toList();
        return new Screen(message, options);
    }

    /** The first menu after the PIN; the only place a missing receipt roll is mentioned. */
    Screen welcome(Session session) {
        return menu(session, printer.hasPaper() ? "Choose a service" : "Choose a service (receipts are unavailable)");
    }

    Transition stay(Session session, String message) {
        return new Transition(new AtmState.Menu(session), menu(session, message));
    }

    Transition ejectCard(CardData card, String reason) {
        return new Transition(new AtmState.CardEjected(card, null, now()), Screen.of(reason + ". Please take your card"));
    }

    Transition retainCard(CardData card, String message) {
        retainedCards.add(card);
        journal("card retained " + card.masked());
        return new Transition(new AtmState.Idle(), Screen.of(message));
    }

    /**
     * Runs a request to the bank and maps the answers every request shares: no answer (reverse the
     * transaction if it might have changed money, since the ATM cannot know whether the bank applied it),
     * keep the card, or a decline shown on the menu.
     */
    Transition askBank(Session session, String reverseIfNoAnswer, Supplier<Transition> request, String noAnswer) {
        try {
            return request.get();
        } catch (HostUnavailableException e) {
            if (reverseIfNoAnswer != null) {
                journal(reverseIfNoAnswer + " no answer from the bank; reversing");
                advise(new Reversal(reverseIfNoAnswer, session.card()));
            }
            return stay(session, noAnswer);
        } catch (RetainCardException e) {
            return retainCard(session.card(), e.getMessage());
        } catch (DeclinedException e) {
            journal("declined: " + e.getMessage());
            return stay(session, e.getMessage());
        }
    }

    static String tries(int left) {
        return left + (left == 1 ? " try" : " tries");
    }

    private Screen handle(Function<AtmState, Transition> event) {
        lock.lock();
        try {
            Transition transition = event.apply(state);
            state = transition.next();
            return transition.screen();
        } finally {
            lock.unlock();
        }
    }

    private void operate(Runnable action) {
        operate(() -> {
            action.run();
            return null;
        });
    }

    private <T> T operate(Supplier<T> action) {
        lock.lock();
        try {
            if (!(state instanceof AtmState.Maintenance)) {
                throw new AtmException("Only possible in maintenance mode");
            }
            return action.get();
        } finally {
            lock.unlock();
        }
    }
}
