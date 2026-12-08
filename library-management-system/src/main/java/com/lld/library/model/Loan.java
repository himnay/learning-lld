package com.lld.library.model;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.Objects;

/** Mutated only under the ISBN lock of its book. */
public final class Loan {

    public enum Status { ACTIVE, RETURNED, LOST }

    private final String id;
    private final String barcode;
    private final String isbn;
    private final String memberId;
    private final LocalDate issuedOn;
    private volatile LocalDate dueOn;
    private volatile int renewals;
    private volatile Status status = Status.ACTIVE;
    private volatile LocalDate closedOn;
    private volatile BigDecimal charge = BigDecimal.ZERO;

    public Loan(String id, String barcode, String isbn, String memberId, LocalDate issuedOn, LocalDate dueOn) {
        this.id = Objects.requireNonNull(id, "id");
        this.barcode = Objects.requireNonNull(barcode, "barcode");
        this.isbn = Objects.requireNonNull(isbn, "isbn");
        this.memberId = Objects.requireNonNull(memberId, "memberId");
        this.issuedOn = Objects.requireNonNull(issuedOn, "issuedOn");
        this.dueOn = Objects.requireNonNull(dueOn, "dueOn");
    }

    public void renew(LocalDate newDueOn) {
        this.dueOn = newDueOn;
        this.renewals++;
    }

    public void close(Status outcome, LocalDate on, BigDecimal charged) {
        this.status = outcome;
        this.closedOn = on;
        this.charge = charged;
    }

    public boolean isOverdueOn(LocalDate date) {
        return status == Status.ACTIVE && date.isAfter(dueOn);
    }

    public String id() {
        return id;
    }

    public String barcode() {
        return barcode;
    }

    public String isbn() {
        return isbn;
    }

    public String memberId() {
        return memberId;
    }

    public LocalDate issuedOn() {
        return issuedOn;
    }

    public LocalDate dueOn() {
        return dueOn;
    }

    public int renewals() {
        return renewals;
    }

    public Status status() {
        return status;
    }

    public LocalDate closedOn() {
        return closedOn;
    }

    public BigDecimal charge() {
        return charge;
    }

    @Override
    public String toString() {
        return "Loan[" + id + ", " + barcode + " to " + memberId + ", due " + dueOn + ", " + status + "]";
    }
}
