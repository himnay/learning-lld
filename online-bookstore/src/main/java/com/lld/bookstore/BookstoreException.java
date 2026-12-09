package com.lld.bookstore;

/** A request the store refuses, with a message written for the customer. */
public class BookstoreException extends RuntimeException {

    public BookstoreException(String message) {
        super(message);
    }
}
