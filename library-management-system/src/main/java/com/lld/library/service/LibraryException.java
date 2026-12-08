package com.lld.library.service;

/** Business-rule violation (limit reached, not available, unpaid fines, ...). */
public final class LibraryException extends RuntimeException {

    public LibraryException(String message) {
        super(message);
    }
}
