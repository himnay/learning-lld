package com.lld.atm.bank;

import com.lld.atm.bank.Transaction.Type;
import com.lld.atm.host.DeclinedException;
import com.lld.atm.host.HostGateway;
import com.lld.atm.host.PinCheck;
import com.lld.atm.host.PinCheck.Outcome;
import com.lld.atm.host.RetainCardException;
import com.lld.atm.model.AccountSummary;
import com.lld.atm.model.AccountType;
import com.lld.atm.model.Balance;
import com.lld.atm.model.CardData;
import com.lld.atm.model.LedgerEntry;
import com.lld.atm.model.Luhn;
import com.lld.atm.model.Money;

import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.time.YearMonth;
import java.time.ZoneId;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicLong;
import java.util.stream.Collectors;

/**
 * The card issuer: accounts, cards, PIN checks and the money messages from ATMs.
 *
 * <p>Thread safety: each card has its own monitor and each account its own. A message locks its card first,
 * then the accounts it touches in id order, so simultaneous withdrawals from many ATMs on one card or one joint
 * account are serialised exactly where they conflict, and opposite transfers cannot deadlock. Every money
 * message is recorded by transaction id before it is applied, which makes repeats harmless and lets a reversal
 * that overtakes its request block that request.
 */
public final class Bank implements HostGateway {

    public static final int MAX_PIN_TRIES = 3;

    private final String name;
    private final String bin;
    private final String code;
    private final Clock clock;
    private final ZoneId zone;
    private final PinHasher pins;
    private final Money dailyWithdrawalLimit;
    private final Map<String, Account> accounts = new ConcurrentHashMap<>();
    private final Map<String, CardRecord> cards = new ConcurrentHashMap<>();
    private final Map<String, Transaction> transactions = new ConcurrentHashMap<>();
    private final AtomicLong accountNumbers = new AtomicLong(1000);
    private final AtomicLong cardNumbers = new AtomicLong();

    public Bank(String name, String bin, Clock clock, ZoneId zone, PinHasher pins, Money dailyWithdrawalLimit) {
        if (!bin.matches("\\d{6}")) {
            throw new IllegalArgumentException("A BIN has six digits");
        }
        this.name = name;
        this.bin = bin;
        this.clock = clock;
        this.zone = zone;
        this.pins = pins;
        this.dailyWithdrawalLimit = dailyWithdrawalLimit;
        this.code = Arrays.stream(name.trim().split("\\s+"))
                .map(word -> word.substring(0, 1).toUpperCase())
                .collect(Collectors.joining());
    }

    public String name() {
        return name;
    }

    public String bin() {
        return bin;
    }

    // ---- back office -----------------------------------------------------------------------------------

    public Account openAccount(AccountType type, Money openingBalance) {
        Account account = new Account(code + "-" + accountNumbers.incrementAndGet(), type);
        if (openingBalance.isPositive()) {
            account.post(clock.instant(), "Opening balance", openingBalance);
        }
        accounts.put(account.id(), account);
        return account;
    }

    /** Issues a card for the given accounts; the number is the BIN, a sequence and a Luhn check digit. */
    public CardData issueCard(String pin, YearMonth expiry, String... accountIds) {
        PinPolicy.requireValid(pin);
        if (accountIds.length == 0) {
            throw new IllegalArgumentException("A card needs at least one account");
        }
        Arrays.stream(accountIds).forEach(this::account);
        String body = bin + "%09d".formatted(cardNumbers.incrementAndGet());
        String number = body + Luhn.checkDigit(body);
        cards.put(number, new CardRecord(number, expiry, List.of(accountIds), pins.hash(pin)));
        return new CardData(number, expiry);
    }

    public void reportStolen(String cardNumber) {
        CardRecord record = record(cardNumber);
        synchronized (record) {
            record.status = CardStatus.BLOCKED;
        }
    }

    public CardStatus cardStatus(String cardNumber) {
        return record(cardNumber).status;
    }

    public Balance balanceOf(String accountId) {
        return account(accountId).balance();
    }

    public Optional<TransactionState> transactionState(String txnId) {
        return Optional.ofNullable(transactions.get(txnId)).map(txn -> txn.state);
    }

    // ---- messages from ATMs ----------------------------------------------------------------------------

    @Override
    public PinCheck verifyPin(CardData card, String pin) {
        CardRecord record = cards.get(card.number());
        if (record == null || !record.expiry.equals(card.expiry())) {
            return PinCheck.of(Outcome.UNKNOWN_CARD);
        }
        synchronized (record) {
            if (record.status == CardStatus.BLOCKED) {
                return PinCheck.of(Outcome.RETAIN_CARD);
            }
            if (card.isExpiredOn(today())) {
                return PinCheck.of(Outcome.EXPIRED);
            }
            if (pins.matches(pin, record.pin)) {
                record.failedPinAttempts = 0;
                return PinCheck.ok(summaries(record));
            }
            return countWrongPin(record) ? PinCheck.of(Outcome.RETAIN_CARD)
                    : PinCheck.wrongPin(MAX_PIN_TRIES - record.failedPinAttempts);
        }
    }

    @Override
    public Balance balance(CardData card, String accountId) {
        return linkedAccount(activeCard(card), accountId).balance();
    }

    @Override
    public List<LedgerEntry> statement(CardData card, String accountId, int count) {
        return linkedAccount(activeCard(card), accountId).newestFirst(count);
    }

    @Override
    public void authorizeWithdrawal(String txnId, CardData card, String accountId, Money amount, Money fee) {
        requirePositive(amount);
        if (fee.isNegative()) {
            throw new IllegalArgumentException("A fee cannot be negative");
        }
        CardRecord record = knownCard(card);
        synchronized (record) {
            Transaction txn = new Transaction(txnId, Type.WITHDRAWAL, card.number(), accountId, null, amount, fee,
                    today(), TransactionState.PENDING);
            if (!claim(txn)) {
                return;
            }
            try {
                requireActive(record);
                Account account = linkedAccount(record, accountId);
                Money leftToday = dailyWithdrawalLimit.minus(record.withdrawnOn(txn.day));
                if (amount.isGreaterThan(leftToday)) {
                    throw new DeclinedException(leftToday.isPositive()
                            ? "Daily withdrawal limit reached: you can take " + leftToday + " more today"
                            : "Daily withdrawal limit reached");
                }
                synchronized (account) {
                    if (account.available().isLessThan(amount.plus(fee))) {
                        throw new DeclinedException("Insufficient funds");
                    }
                    account.hold(amount.plus(fee));
                }
                record.addWithdrawn(txn.day, amount);
                txn.state = TransactionState.HELD;
            } catch (RuntimeException e) {
                txn.decline(e.getMessage());
                throw e;
            }
        }
    }

    @Override
    public void completeWithdrawal(String txnId, CardData card, Money dispensed) {
        Transaction txn = seen(txnId, card);
        CardRecord record = knownCard(card);
        synchronized (record) {
            if (txn.type != Type.WITHDRAWAL) {
                throw new IllegalStateException("Transaction " + txnId + " is not a withdrawal");
            }
            if (txn.state == TransactionState.COMPLETED && txn.settled.equals(dispensed)) {
                return; // a resent advice
            }
            if (txn.state != TransactionState.HELD) {
                throw new IllegalStateException("Transaction " + txnId + " is " + txn.state + " and cannot be completed");
            }
            if (dispensed.isNegative() || dispensed.isGreaterThan(txn.amount)) {
                throw new IllegalArgumentException("Paid out " + dispensed + " is not between 0 and " + txn.amount);
            }
            Account account = accounts.get(txn.accountId);
            Instant now = clock.instant();
            synchronized (account) {
                account.release(txn.amount.plus(txn.fee));
                if (dispensed.isPositive()) {
                    account.post(now, "ATM withdrawal " + txnId, dispensed.negate());
                    if (txn.fee.isPositive()) {
                        account.post(now, "ATM fee " + txnId, txn.fee.negate());
                    }
                }
            }
            record.addWithdrawn(txn.day, dispensed.minus(txn.amount)); // gives back what was not paid out
            txn.settled = dispensed;
            txn.state = TransactionState.COMPLETED;
        }
    }

    @Override
    public void reverse(String txnId, CardData card) {
        Transaction existing = transactions.putIfAbsent(txnId, Transaction.tombstone(txnId, card.number()));
        if (existing == null || existing.type == Type.UNKNOWN) {
            return; // the request never arrived (the tombstone will refuse it if it turns up late), or a repeat
        }
        if (!existing.cardNumber.equals(card.number())) {
            throw new IllegalStateException("Transaction " + txnId + " belongs to another card");
        }
        CardRecord record = knownCard(card);
        synchronized (record) {
            switch (existing.state) {
                case HELD -> {
                    accounts.get(existing.accountId).release(existing.amount.plus(existing.fee));
                    record.addWithdrawn(existing.day, existing.amount.negate());
                    existing.state = TransactionState.REVERSED;
                }
                case COMPLETED -> undo(existing, record);
                default -> { } // declined or already reversed: nothing to undo
            }
        }
    }

    @Override
    public void deposit(String txnId, CardData card, String accountId, Money amount) {
        requirePositive(amount);
        CardRecord record = knownCard(card);
        synchronized (record) {
            Transaction txn = new Transaction(txnId, Type.DEPOSIT, card.number(), accountId, null, amount, Money.ZERO,
                    today(), TransactionState.PENDING);
            if (!claim(txn)) {
                return;
            }
            try {
                // no status check: the notes are already in the machine, so they are credited even to a card
                // blocked after they went in
                linkedAccount(record, accountId).post(clock.instant(), "ATM deposit " + txnId, amount);
                txn.settled = amount;
                txn.state = TransactionState.COMPLETED;
            } catch (RuntimeException e) {
                txn.decline(e.getMessage());
                throw e;
            }
        }
    }

    @Override
    public void transfer(String txnId, CardData card, String fromAccountId, String toAccountId, Money amount) {
        requirePositive(amount);
        CardRecord record = knownCard(card);
        synchronized (record) {
            Transaction txn = new Transaction(txnId, Type.TRANSFER, card.number(), fromAccountId, toAccountId, amount,
                    Money.ZERO, today(), TransactionState.PENDING);
            if (!claim(txn)) {
                return;
            }
            try {
                requireActive(record);
                if (fromAccountId.equals(toAccountId)) {
                    throw new DeclinedException("Choose two different accounts");
                }
                Account from = linkedAccount(record, fromAccountId);
                Account to = linkedAccount(record, toAccountId);
                Instant now = clock.instant();
                inIdOrder(from, to, () -> {
                    if (from.available().isLessThan(amount)) {
                        throw new DeclinedException("Insufficient funds");
                    }
                    from.post(now, "Transfer to " + to.id(), amount.negate());
                    to.post(now, "Transfer from " + from.id(), amount);
                });
                txn.settled = amount;
                txn.state = TransactionState.COMPLETED;
            } catch (RuntimeException e) {
                txn.decline(e.getMessage());
                throw e;
            }
        }
    }

    @Override
    public void changePin(String txnId, CardData card, String oldPin, String newPin) {
        CardRecord record = knownCard(card);
        synchronized (record) {
            Transaction txn = new Transaction(txnId, Type.PIN_CHANGE, card.number(), null, null, Money.ZERO, Money.ZERO,
                    today(), TransactionState.PENDING);
            if (!claim(txn)) {
                return;
            }
            try {
                requireActive(record);
                if (!pins.matches(oldPin, record.pin)) {
                    if (countWrongPin(record)) {
                        throw new RetainCardException("Too many wrong PINs. Your card has been retained; please contact your bank");
                    }
                    throw new DeclinedException("Wrong PIN. " + tries(MAX_PIN_TRIES - record.failedPinAttempts) + " left");
                }
                record.failedPinAttempts = 0;
                PinPolicy.requireValid(newPin);
                if (pins.matches(newPin, record.pin)) {
                    throw new DeclinedException("Choose a PIN different from your current one");
                }
                txn.previousPin = record.pin;
                txn.newPin = pins.hash(newPin);
                record.pin = txn.newPin;
                txn.state = TransactionState.COMPLETED;
            } catch (RuntimeException e) {
                txn.decline(e.getMessage());
                throw e;
            }
        }
    }

    // ---- internals -------------------------------------------------------------------------------------

    /**
     * Records the request under its id. False if the same request was seen before and succeeded (the repeat
     * changes nothing); a repeat of a declined or cancelled request is refused again.
     */
    private boolean claim(Transaction request) {
        Transaction existing = transactions.putIfAbsent(request.id, request);
        if (existing == null) {
            return true;
        }
        if (existing.type == Type.UNKNOWN) {
            throw new DeclinedException("Transaction " + request.id + " was cancelled");
        }
        if (!existing.sameRequestAs(request)) {
            throw new IllegalStateException("Transaction id " + request.id + " was already used for another request");
        }
        return switch (existing.state) {
            case DECLINED -> throw new DeclinedException(existing.declineReason);
            case REVERSED -> throw new DeclinedException("Transaction " + request.id + " was cancelled");
            default -> false;
        };
    }

    /** Undoes a completed transfer or PIN change. Cash taken or notes deposited cannot be undone by a message. */
    private void undo(Transaction txn, CardRecord record) {
        switch (txn.type) {
            case TRANSFER -> {
                Account from = accounts.get(txn.accountId);
                Account to = accounts.get(txn.toAccountId);
                Instant now = clock.instant();
                inIdOrder(from, to, () -> {
                    to.post(now, "Reversal of " + txn.id, txn.amount.negate()); // a system correction may overdraw
                    from.post(now, "Reversal of " + txn.id, txn.amount);
                });
            }
            case PIN_CHANGE -> {
                if (record.pin == txn.newPin) { // a late reversal must not undo a newer PIN change
                    record.pin = txn.previousPin;
                }
            }
            default -> throw new IllegalStateException("A completed " + txn.type.name().toLowerCase() + " cannot be reversed");
        }
        txn.state = TransactionState.REVERSED;
    }

    /** Counts a wrong PIN; true when it was the last try and the card is now blocked. */
    private static boolean countWrongPin(CardRecord record) {
        record.failedPinAttempts++;
        if (record.failedPinAttempts >= MAX_PIN_TRIES) {
            record.status = CardStatus.BLOCKED;
            return true;
        }
        return false;
    }

    /** Locks two accounts in id order, so two transfers in opposite directions can never deadlock. */
    private static void inIdOrder(Account a, Account b, Runnable action) {
        Account first = a.id().compareTo(b.id()) <= 0 ? a : b;
        Account second = first == a ? b : a;
        synchronized (first) {
            synchronized (second) {
                action.run();
            }
        }
    }

    private Transaction seen(String txnId, CardData card) {
        Transaction txn = transactions.get(txnId);
        if (txn == null || !txn.cardNumber.equals(card.number())) {
            throw new IllegalStateException("Unknown transaction " + txnId);
        }
        return txn;
    }

    private CardRecord knownCard(CardData card) {
        CardRecord record = cards.get(card.number());
        if (record == null || !record.expiry.equals(card.expiry())) {
            throw new DeclinedException("This card is not recognised");
        }
        return record;
    }

    private CardRecord activeCard(CardData card) {
        CardRecord record = knownCard(card);
        requireActive(record);
        return record;
    }

    private static void requireActive(CardRecord record) {
        if (record.status == CardStatus.BLOCKED) {
            throw new RetainCardException("Your card has been retained. Please contact your bank");
        }
    }

    private Account linkedAccount(CardRecord record, String accountId) {
        if (!record.accountIds.contains(accountId)) {
            throw new DeclinedException("This account cannot be used with this card");
        }
        return account(accountId);
    }

    private Account account(String accountId) {
        Account account = accounts.get(accountId);
        if (account == null) {
            throw new IllegalArgumentException("Unknown account " + accountId);
        }
        return account;
    }

    private CardRecord record(String cardNumber) {
        CardRecord record = cards.get(cardNumber);
        if (record == null) {
            throw new IllegalArgumentException("Unknown card");
        }
        return record;
    }

    private List<AccountSummary> summaries(CardRecord record) {
        return record.accountIds.stream().map(id -> new AccountSummary(id, accounts.get(id).type())).toList();
    }

    private LocalDate today() {
        return LocalDate.ofInstant(clock.instant(), zone);
    }

    private static void requirePositive(Money amount) {
        if (!amount.isPositive()) {
            throw new IllegalArgumentException("Amount must be positive");
        }
    }

    private static String tries(int left) {
        return left + (left == 1 ? " try" : " tries");
    }
}
