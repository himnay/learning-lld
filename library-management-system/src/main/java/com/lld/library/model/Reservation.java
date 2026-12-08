package com.lld.library.model;

import java.time.LocalDate;
import java.util.Objects;

/** A place in the FIFO queue of one title. Mutated only under the ISBN lock. */
public final class Reservation {

    public enum Status { WAITING, READY, FULFILLED, CANCELLED, EXPIRED }

    private final String id;
    private final String isbn;
    private final String memberId;
    private final LocalDate createdOn;
    private volatile Status status = Status.WAITING;
    private volatile String heldBarcode;
    private volatile LocalDate holdExpiresOn;

    public Reservation(String id, String isbn, String memberId, LocalDate createdOn) {
        this.id = Objects.requireNonNull(id, "id");
        this.isbn = Objects.requireNonNull(isbn, "isbn");
        this.memberId = Objects.requireNonNull(memberId, "memberId");
        this.createdOn = Objects.requireNonNull(createdOn, "createdOn");
    }

    public void markReady(String barcode, LocalDate expiresOn) {
        this.heldBarcode = barcode;
        this.holdExpiresOn = expiresOn;
        this.status = Status.READY;
    }

    /** The copy on the hold shelf was lost: the member goes back to waiting (at the head of the queue). */
    public void backToWaiting() {
        this.heldBarcode = null;
        this.holdExpiresOn = null;
        this.status = Status.WAITING;
    }

    public void setStatus(Status status) {
        this.status = Objects.requireNonNull(status, "status");
    }

    public boolean isOpen() {
        return status == Status.WAITING || status == Status.READY;
    }

    public String id() {
        return id;
    }

    public String isbn() {
        return isbn;
    }

    public String memberId() {
        return memberId;
    }

    public LocalDate createdOn() {
        return createdOn;
    }

    public Status status() {
        return status;
    }

    public String heldBarcode() {
        return heldBarcode;
    }

    public LocalDate holdExpiresOn() {
        return holdExpiresOn;
    }

    @Override
    public String toString() {
        return "Reservation[" + id + ", " + isbn + " for " + memberId + ", " + status
                + (heldBarcode == null ? "" : ", copy " + heldBarcode + " until " + holdExpiresOn) + "]";
    }
}
