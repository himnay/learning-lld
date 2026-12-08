package com.lld.library.model;

import java.util.Objects;

/**
 * One physical copy, identified by its barcode. Status is mutated only while holding the lock of
 * its ISBN (see LibraryService), so a plain volatile field is enough.
 */
public final class BookItem {

    private final String barcode;
    private final String isbn;
    private final String rack;
    private volatile ItemStatus status = ItemStatus.AVAILABLE;

    public BookItem(String barcode, String isbn, String rack) {
        this.barcode = Objects.requireNonNull(barcode, "barcode");
        this.isbn = Objects.requireNonNull(isbn, "isbn");
        this.rack = Objects.requireNonNull(rack, "rack");
    }

    public void setStatus(ItemStatus status) {
        this.status = Objects.requireNonNull(status, "status");
    }

    public String barcode() {
        return barcode;
    }

    public String isbn() {
        return isbn;
    }

    public String rack() {
        return rack;
    }

    public ItemStatus status() {
        return status;
    }

    @Override
    public String toString() {
        return barcode + "(" + status + ")";
    }
}
