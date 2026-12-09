package com.lld.bookstore.order;

import com.lld.bookstore.BookstoreException;

/** The card was declined; nothing was charged and nothing was kept. */
public class PaymentDeclinedException extends BookstoreException {

    public PaymentDeclinedException(String message) {
        super(message);
    }
}
