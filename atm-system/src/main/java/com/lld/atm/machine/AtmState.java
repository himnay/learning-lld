package com.lld.atm.machine;

import com.lld.atm.AtmException;
import com.lld.atm.hardware.CashDispenser;
import com.lld.atm.hardware.DepositModule;
import com.lld.atm.host.DeclinedException;
import com.lld.atm.host.HostUnavailableException;
import com.lld.atm.host.PinCheck;
import com.lld.atm.machine.AdviceQueue.Completion;
import com.lld.atm.machine.AdviceQueue.DepositCredit;
import com.lld.atm.machine.AdviceQueue.Reversal;
import com.lld.atm.model.Balance;
import com.lld.atm.model.CardData;
import com.lld.atm.model.Luhn;
import com.lld.atm.model.Money;
import com.lld.atm.model.Note;

import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.stream.Collectors;

/**
 * The ATM's states (State pattern). Each state implements only the actions that make sense in it and returns
 * the next state plus what to show; every other action is refused by the defaults below, so "withdraw before
 * the PIN" cannot happen by construction. States are immutable records: a change of state is one assignment
 * in {@link Atm}, made under the ATM's lock.
 *
 * <pre>
 * Idle -> AwaitingPin -> Menu -> (DepositEscrow -> Menu) -> CardEjected -> [CashPresented] -> Idle
 * </pre>
 */
public sealed interface AtmState {

    default Transition insertCard(Atm atm, CardData card) {
        throw notNow("insert a card");
    }

    default Transition enterPin(Atm atm, String pin) {
        throw notNow("enter a PIN");
    }

    default Transition balance(Atm atm, String accountId) {
        throw notNow("check a balance");
    }

    default Transition withdraw(Atm atm, String accountId, Money amount, Money acceptedFee) {
        throw notNow("withdraw cash");
    }

    default Transition depositNotes(Atm atm, String accountId, List<Note> notes) {
        throw notNow("deposit cash");
    }

    default Transition confirmDeposit(Atm atm) {
        throw notNow("confirm a deposit");
    }

    default Transition transfer(Atm atm, String fromAccountId, String toAccountId, Money amount) {
        throw notNow("transfer money");
    }

    default Transition statement(Atm atm, String accountId) {
        throw notNow("get a statement");
    }

    default Transition changePin(Atm atm, String oldPin, String newPin) {
        throw notNow("change your PIN");
    }

    default Transition cancel(Atm atm) {
        throw notNow("cancel");
    }

    default Transition takeCard(Atm atm) {
        throw new AtmException("There is no card to take");
    }

    default Transition takeCash(Atm atm) {
        throw new AtmException("There is no cash to take");
    }

    /** Called by the ATM's timer; empty when nothing is due in this state. */
    default Optional<Transition> timeout(Atm atm, Instant now) {
        return Optional.empty();
    }

    private static AtmException notNow(String action) {
        return new AtmException("You cannot " + action + " right now");
    }

    /** Welcome screen. */
    record Idle() implements AtmState {

        @Override
        public Transition insertCard(Atm atm, CardData card) {
            atm.journal("card inserted " + card.masked());
            if (!Luhn.isValid(card.number())) {
                return atm.ejectCard(card, "We could not read this card");
            }
            if (card.isExpiredOn(atm.today())) {
                return atm.ejectCard(card, "This card has expired");
            }
            Session session = new Session(card, List.of(), !atm.isOwnCard(card), atm.now());
            return new Transition(new AwaitingPin(session), Screen.of("Enter your PIN"));
        }
    }

    /** Card inside, PIN not yet accepted. Wrong tries are counted by the bank, across all ATMs. */
    record AwaitingPin(Session session) implements AtmState {

        @Override
        public Transition enterPin(Atm atm, String pin) {
            if (pin == null || !pin.matches("\\d{4,6}")) {
                return new Transition(new AwaitingPin(session.touch(atm.now())), Screen.of("A PIN has 4 to 6 digits. Enter your PIN"));
            }
            PinCheck check;
            try {
                check = atm.host().verifyPin(session.card(), pin);
            } catch (HostUnavailableException e) {
                atm.journal("PIN check failed: no answer from the bank");
                return atm.ejectCard(session.card(), "Service is temporarily unavailable");
            } catch (DeclinedException e) {
                return atm.ejectCard(session.card(), e.getMessage());
            }
            return switch (check.outcome()) {
                case OK -> {
                    atm.journal("PIN accepted");
                    Session signedIn = session.signedIn(check.accounts(), atm.now());
                    yield new Transition(new Menu(signedIn), atm.welcome(signedIn));
                }
                case WRONG_PIN -> {
                    atm.journal("wrong PIN");
                    yield new Transition(new AwaitingPin(session.touch(atm.now())),
                            Screen.of("Wrong PIN. " + Atm.tries(check.attemptsLeft()) + " left. Enter your PIN"));
                }
                case RETAIN_CARD -> atm.retainCard(session.card(), "Your card has been retained. Please contact your bank");
                case EXPIRED -> atm.ejectCard(session.card(), "This card has expired");
                case UNKNOWN_CARD -> atm.ejectCard(session.card(), "This card is not supported at this ATM");
            };
        }

        @Override
        public Transition cancel(Atm atm) {
            return atm.ejectCard(session.card(), "Cancelled");
        }

        @Override
        public Optional<Transition> timeout(Atm atm, Instant now) {
            return session.idleFor(atm.settings().sessionTimeout(), now)
                    ? Optional.of(atm.ejectCard(session.card(), "Your session timed out")) : Optional.empty();
        }
    }

    /** Signed in. Every action restarts the inactivity timer. */
    record Menu(Session session) implements AtmState {

        @Override
        public Transition balance(Atm atm, String accountId) {
            Session s = session.touch(atm.now());
            s.requireAccount(accountId);
            return atm.askBank(s, null, () -> {
                Balance balance = atm.host().balance(s.card(), accountId);
                return atm.stay(s, "Balance " + balance.ledger() + ", available " + balance.available());
            }, "Service is temporarily unavailable");
        }

        /**
         * Checks what the machine can pay, discloses any fee, asks the bank for a hold, and returns the card
         * before the cash (people forget their card once they have their money).
         */
        @Override
        public Transition withdraw(Atm atm, String accountId, Money amount, Money acceptedFee) {
            Session s = session.touch(atm.now());
            s.requireAccount(accountId);
            CashDispenser dispenser = atm.dispenser();
            if (!dispenser.isAvailable()) {
                return atm.stay(s, "Cash withdrawal is not available at this ATM right now");
            }
            if (!amount.isPositive() || !amount.isWholeUnits()) {
                return atm.stay(s, "Enter an amount in whole notes");
            }
            Money max = atm.settings().maxWithdrawal();
            if (amount.isGreaterThan(max)) {
                return atm.stay(s, "The most you can withdraw at once is " + max);
            }
            int units = (int) amount.units();
            Optional<Map<Integer, Integer>> plan = dispenser.plan(units);
            if (plan.isEmpty()) {
                List<Integer> nearby = dispenser.nearestPayable(units, (int) max.units());
                return atm.stay(s, "This ATM cannot pay out " + amount + (nearby.isEmpty() ? " right now" : ". Try "
                        + nearby.stream().map(u -> Money.ofUnits(u).toString()).collect(Collectors.joining(" or "))));
            }
            Money fee = s.otherBankCard() ? atm.settings().otherBankFee() : Money.ZERO;
            if (fee.isGreaterThan(acceptedFee)) {
                return atm.stay(s, "This ATM charges " + fee + " for cards from other banks. Confirm the fee to continue");
            }
            String txnId = atm.nextTxnId();
            atm.journal(txnId + " withdrawal of " + amount + (fee.isPositive() ? " plus fee " + fee : "") + " from " + accountId);
            return atm.askBank(s, txnId, () -> {
                atm.host().authorizeWithdrawal(txnId, s.card(), accountId, amount, fee);
                atm.journal(txnId + " approved");
                PendingWithdrawal pending = new PendingWithdrawal(txnId, s.card(), accountId, amount, fee, plan.get());
                return new Transition(new CardEjected(s.card(), pending, atm.now()),
                        Screen.of("Please take your card. Your cash will follow"));
            }, "We could not complete your withdrawal. You have not been charged");
        }

        /** Counts the notes into escrow; nothing is stored or credited until the customer confirms the count. */
        @Override
        public Transition depositNotes(Atm atm, String accountId, List<Note> notes) {
            Session s = session.touch(atm.now());
            s.requireAccount(accountId);
            DepositModule deposits = atm.deposits();
            if (!deposits.isAvailable()) {
                return atm.stay(s, "Cash deposit is not available at this ATM right now");
            }
            DepositModule.Count count = deposits.count(notes);
            int bad = count.rejected().size();
            String handBack = bad == 0 ? "" : bad == 1 ? "1 note was not accepted; please take it. "
                    : bad + " notes were not accepted; please take them. ";
            if (count.notes() == 0) {
                return atm.stay(s, handBack + "No notes were accepted");
            }
            if (!deposits.hasRoomFor(count.notes())) {
                return atm.stay(s, "This ATM cannot take that many notes; please take your notes");
            }
            atm.journal("deposit counted " + CashDispenser.describe(count.accepted()) + " = " + count.total()
                    + (bad > 0 ? ", " + bad + " rejected" : ""));
            return new Transition(new DepositEscrow(s, accountId, count.accepted()), new Screen(handBack + "You put in "
                    + count.total() + " (" + CashDispenser.describe(count.accepted()) + "). Confirm to deposit",
                    List.of("Confirm", "Cancel")));
        }

        @Override
        public Transition transfer(Atm atm, String fromAccountId, String toAccountId, Money amount) {
            Session s = session.touch(atm.now());
            s.requireAccount(fromAccountId);
            s.requireAccount(toAccountId);
            if (!amount.isPositive()) {
                return atm.stay(s, "Enter an amount to transfer");
            }
            String txnId = atm.nextTxnId();
            atm.journal(txnId + " transfer of " + amount + " from " + fromAccountId + " to " + toAccountId);
            return atm.askBank(s, txnId, () -> {
                atm.host().transfer(txnId, s.card(), fromAccountId, toAccountId, amount);
                return atm.stay(s, "Transferred " + amount);
            }, "We could not complete your transfer. No money was moved");
        }

        @Override
        public Transition statement(Atm atm, String accountId) {
            Session s = session.touch(atm.now());
            s.requireAccount(accountId);
            return atm.askBank(s, null, () -> {
                List<String> lines = atm.host().statement(s.card(), accountId, atm.settings().statementLines()).stream()
                        .map(entry -> entry.description() + " " + entry.amount())
                        .toList();
                return new Transition(new Menu(s), new Screen("Last " + lines.size() + " transactions", lines));
            }, "Service is temporarily unavailable");
        }

        @Override
        public Transition changePin(Atm atm, String oldPin, String newPin) {
            Session s = session.touch(atm.now());
            if (newPin == null || !newPin.matches("\\d{4,6}")) {
                return atm.stay(s, "Your new PIN must have 4 to 6 digits");
            }
            String txnId = atm.nextTxnId();
            atm.journal(txnId + " PIN change");
            return atm.askBank(s, txnId, () -> {
                atm.host().changePin(txnId, s.card(), oldPin, newPin);
                return atm.stay(s, "Your PIN has been changed");
            }, "We could not change your PIN. Your PIN is unchanged");
        }

        @Override
        public Transition cancel(Atm atm) {
            return atm.ejectCard(session.card(), "Thank you");
        }

        @Override
        public Optional<Transition> timeout(Atm atm, Instant now) {
            return session.idleFor(atm.settings().sessionTimeout(), now)
                    ? Optional.of(atm.ejectCard(session.card(), "Your session timed out")) : Optional.empty();
        }
    }

    /** Counted notes held in escrow, waiting for the customer to confirm. */
    record DepositEscrow(Session session, String accountId, Map<Integer, Integer> notes) implements AtmState {

        public DepositEscrow {
            notes = Map.copyOf(notes);
        }

        /** Notes go into the bin first; the credit is an advice, so it reaches the bank even if it is down now. */
        @Override
        public Transition confirmDeposit(Atm atm) {
            Session s = session.touch(atm.now());
            Money total = CashDispenser.valueOf(notes);
            atm.deposits().store(notes);
            String txnId = atm.nextTxnId();
            atm.journal(txnId + " deposit of " + total + " (" + CashDispenser.describe(notes) + ") to " + accountId);
            boolean credited = atm.advise(new DepositCredit(txnId, s.card(), accountId, total));
            atm.printReceipt("DEPOSIT " + total + " TO " + accountId + " CARD " + s.card().masked() + " TXN " + txnId);
            return atm.stay(s, credited ? total + " has been added to your account"
                    : "Your deposit of " + total + " will be added to your account shortly");
        }

        @Override
        public Transition cancel(Atm atm) {
            atm.journal("deposit cancelled; notes returned");
            return atm.stay(session.touch(atm.now()), "Deposit cancelled. Please take your notes");
        }

        @Override
        public Optional<Transition> timeout(Atm atm, Instant now) {
            if (!session.idleFor(atm.settings().sessionTimeout(), now)) {
                return Optional.empty();
            }
            atm.journal("deposit not confirmed in time; notes returned");
            return Optional.of(atm.ejectCard(session.card(), "Your session timed out and your notes were returned"));
        }
    }

    /** The card is in the slot, waiting to be taken; an approved withdrawal pays out only after that. */
    record CardEjected(CardData card, PendingWithdrawal pending, Instant since) implements AtmState {

        @Override
        public Transition takeCard(Atm atm) {
            atm.journal("card taken");
            if (pending == null) {
                return new Transition(new Idle(), Screen.of("Thank you"));
            }
            Map<Integer, Integer> out = atm.dispenser().dispense(pending.plan());
            Money paid = CashDispenser.valueOf(out);
            if (paid.isZero()) {
                atm.journal(pending.txnId() + " dispenser fault, nothing paid out");
                atm.advise(new Reversal(pending.txnId(), pending.card()));
                return new Transition(new Idle(), Screen.of("Sorry, we could not pay out your cash. You have not been charged"));
            }
            atm.journal(pending.txnId() + " presented " + CashDispenser.describe(out) + " = " + paid);
            String message = paid.equals(pending.amount()) ? "Please take your cash"
                    : "We could only pay out " + paid + " of " + pending.amount()
                    + ". You will only be charged for what you receive. Please take your cash";
            return new Transition(new CashPresented(pending, out, atm.now()), Screen.of(message));
        }

        @Override
        public Optional<Transition> timeout(Atm atm, Instant now) {
            if (now.isBefore(since.plus(atm.settings().cardTakeTimeout()))) {
                return Optional.empty();
            }
            if (pending != null) {
                atm.journal(pending.txnId() + " card not taken; no cash paid out");
                atm.advise(new Reversal(pending.txnId(), pending.card()));
            }
            return Optional.of(atm.retainCard(card, "Your card was not taken and has been kept for your security"));
        }
    }

    /** Notes in the tray. Taking them completes the withdrawal; leaving them gets them retracted. */
    record CashPresented(PendingWithdrawal pending, Map<Integer, Integer> notes, Instant since) implements AtmState {

        public CashPresented {
            notes = Map.copyOf(notes);
        }

        @Override
        public Transition takeCash(Atm atm) {
            Money paid = CashDispenser.valueOf(notes);
            atm.journal(pending.txnId() + " cash taken");
            atm.advise(new Completion(pending.txnId(), pending.card(), paid));
            atm.printReceipt("WITHDRAWAL " + paid + (pending.fee().isPositive() ? " FEE " + pending.fee() : "")
                    + " FROM " + pending.accountId() + " CARD " + pending.card().masked() + " TXN " + pending.txnId());
            return new Transition(new Idle(), Screen.of("Thank you"));
        }

        @Override
        public Optional<Transition> timeout(Atm atm, Instant now) {
            if (now.isBefore(since.plus(atm.settings().cashTakeTimeout()))) {
                return Optional.empty();
            }
            atm.dispenser().retract(notes);
            atm.journal(pending.txnId() + " cash not taken; " + CashDispenser.valueOf(notes) + " retracted");
            atm.advise(new Reversal(pending.txnId(), pending.card()));
            return Optional.of(new Transition(new Idle(),
                    Screen.of("Your cash was not taken and has been retracted. You have not been charged")));
        }
    }

    /** An operator is refilling or servicing the machine; customers cannot start. */
    record Maintenance(String operator) implements AtmState { }
}
