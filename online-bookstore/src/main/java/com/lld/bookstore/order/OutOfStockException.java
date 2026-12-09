package com.lld.bookstore.order;

import com.lld.bookstore.BookstoreException;

/** A printed edition cannot be sold now and the customer did not accept a backorder. */
public class OutOfStockException extends BookstoreException {

    public OutOfStockException(String message) {
        super(message);
    }
}
